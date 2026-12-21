package com.meshcore.voice.mesh

import com.meshcore.voice.bridge.Bridge
import com.meshcore.voice.bridge.Clock
import com.meshcore.voice.bridge.MeshPoster
import com.meshcore.voice.bridge.StatusInfo
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The private channel as the operator entered it. The secret is 16 bytes and never logged. */
class ChannelConfig(val name: String, val secret: ByteArray) {
    init {
        require(secret.size == 16) { "channel secret must be 16 bytes" }
        require(name.toByteArray().size in 1..32) { "channel name must be 1..32 bytes" }
    }
}

enum class LinkPhase { STOPPED, NO_RADIO, CHANNEL_NOT_CONFIGURED, CONNECTING, PRESET_MISMATCH, NO_CHANNEL_SLOT, ERROR, READY }

data class LinkState(
    val phase: LinkPhase,
    val detail: String? = null,
    val radioName: String? = null,
    val firmware: String? = null,
    val slot: Int? = null,
) {
    val usbConnected: Boolean
        get() = phase == LinkPhase.READY || phase == LinkPhase.PRESET_MISMATCH || phase == LinkPhase.NO_CHANNEL_SLOT || phase == LinkPhase.CONNECTING
    val ready: Boolean get() = phase == LinkPhase.READY
}

/**
 * Owns the connection to the companion radio: handshake, preset check, channel write, clock,
 * pulling messages, and reconnecting after the USB cable comes out. It is a [MeshPoster], so the
 * [Bridge] posts its replies through it.
 *
 * It never changes radio parameters. If the preset is wrong, it stops and says what is wrong.
 */
class RadioLink(
    private val openTransport: () -> Transport?,
    private val bridge: Bridge,
    private val channel: () -> ChannelConfig?,
    private val clock: Clock,
    private val log: (String) -> Unit = {},
    private val retryDelaysMs: List<Long> = listOf(1_000, 2_000, 5_000, 10_000),
    private val settleMs: Long = 1_000,
    private val commandTimeoutMs: Long = 5_000,
) : MeshPoster {
    @Volatile var state: LinkState = LinkState(LinkPhase.STOPPED); private set
    @Volatile var onStateChange: (LinkState) -> Unit = {}

    @Volatile private var client: CompanionClient? = null
    @Volatile private var slot: Int = -1
    private var lastPostTs = 0L
    @Volatile private var running = false
    private var supervisor: Thread? = null
    private val lostSignal = LinkedBlockingQueue<Unit>()

    fun statusInfo(gmailSignedIn: Boolean, lastPollMs: Long?) = StatusInfo(
        usbConnected = state.usbConnected,
        channelConfigured = state.ready,
        gmailSignedIn = gmailSignedIn,
        lastPollMs = lastPollMs,
        firmware = state.firmware,
    )

    @Synchronized
    fun start() {
        if (running) return
        running = true
        supervisor = thread(name = "radio-link", isDaemon = true) { superviseLoop() }
    }

    @Synchronized
    fun stop() {
        running = false
        lostSignal.offer(Unit)
        supervisor?.interrupt()
        supervisor = null
        teardown()
        setState(LinkState(LinkPhase.STOPPED))
    }

    private fun superviseLoop() {
        var failures = 0
        while (running) {
            val connected = try {
                connectOnce()
            } catch (e: InterruptedException) {
                return
            }
            if (connected) {
                failures = 0
                lostSignal.clear()
                try {
                    lostSignal.take() // until the link drops or we are stopped
                } catch (e: InterruptedException) {
                    return
                }
                if (!running) return
            } else {
                val delay = retryDelaysMs[failures.coerceAtMost(retryDelaysMs.size - 1)]
                failures++
                try {
                    Thread.sleep(delay)
                } catch (e: InterruptedException) {
                    return
                }
            }
        }
    }

    /** One connection attempt. Returns true if the bridge is now ready. */
    fun connectOnce(): Boolean {
        val cfg = channel()
        if (cfg == null) {
            setState(LinkState(LinkPhase.CHANNEL_NOT_CONFIGURED, "enter the channel name and secret"))
            return false
        }
        val transport = openTransport()
        if (transport == null) {
            setState(LinkState(LinkPhase.NO_RADIO, "no radio attached"))
            return false
        }
        setState(LinkState(LinkPhase.CONNECTING))
        val c = CompanionClient(transport, log, commandTimeoutMs)
        try {
            c.open()
            if (settleMs > 0) Thread.sleep(settleMs) // some boards reset when the port opens
            c.connect()
            val self = c.selfInfo!!
            val dev = c.deviceInfo!!
            val firmware = dev.version.ifEmpty { "fw${dev.firmwareVersionCode}" }

            val bad = Preset.mismatches(self)
            if (bad.isNotEmpty()) {
                log("preset mismatch: ${bad.joinToString("; ")}")
                c.close()
                setState(LinkState(LinkPhase.PRESET_MISMATCH, bad.joinToString("; "), self.name, firmware))
                return false
            }

            val chosen = chooseSlot(c, dev, cfg)
            if (chosen == null) {
                c.close()
                setState(LinkState(LinkPhase.NO_CHANNEL_SLOT, "no free channel slot", self.name, firmware))
                return false
            }
            if (chosen.needsWrite) c.setChannel(chosen.index, cfg.name, cfg.secret)
            c.setDeviceTime(clock.nowMs() / 1000)

            client = c
            slot = chosen.index
            bridge.ownNodeName = self.name
            c.onPush = { type, _ -> if (type == Resp.PUSH_MSG_WAITING) pull(c) }
            c.onClosed = { cause -> onLost(c, cause) }

            setState(LinkState(LinkPhase.READY, null, self.name, firmware, chosen.index))
            log("channel written slot=${chosen.index} node=${self.name}")
            bridge.onChannelReady()
            pull(c)
            return true
        } catch (e: InterruptedException) {
            c.close()
            throw e
        } catch (e: Exception) {
            log("connect failed: ${e.message}")
            c.close()
            client = null
            setState(LinkState(LinkPhase.ERROR, e.message ?: e.javaClass.simpleName))
            return false
        }
    }

    private class Slot(val index: Int, val needsWrite: Boolean)

    /**
     * Reuses the slot already holding our channel name and secret, then the slot that holds our name
     * with a different secret, then the first empty slot. Never slot 0 (the Public channel).
     */
    private fun chooseSlot(c: CompanionClient, dev: DeviceInfo, cfg: ChannelConfig): Slot? {
        var firstEmpty = -1
        var sameName = -1
        for (i in 1 until dev.maxChannels) {
            val info = c.getChannel(i)
            if (info.name == cfg.name) {
                if (info.secret.contentEquals(cfg.secret)) return Slot(i, needsWrite = false)
                if (sameName < 0) sameName = i
            } else if (info.name.isEmpty() && firstEmpty < 0) {
                firstEmpty = i
            }
        }
        return when {
            sameName >= 0 -> Slot(sameName, needsWrite = true)
            firstEmpty >= 0 -> Slot(firstEmpty, needsWrite = true)
            else -> null
        }
    }

    private fun pull(c: CompanionClient) {
        try {
            c.drainMessages { m ->
                if (m.channelIndex == slot) bridge.onChannelText(m.text, m.timestampSec)
            }
        } catch (e: Exception) {
            log("pull failed: ${e.message}")
        }
    }

    private fun onLost(c: CompanionClient, cause: Throwable?) {
        if (client !== c) return
        log("usb lost: ${cause?.message ?: "closed"}")
        client = null
        bridge.onMeshDown()
        setState(LinkState(LinkPhase.NO_RADIO, "USB unplugged"))
        lostSignal.offer(Unit)
    }

    private fun teardown() {
        val c = client
        client = null
        bridge.onMeshDown()
        c?.close()
    }

    private fun setState(s: LinkState) {
        state = s
        onStateChange(s)
    }

    /** Posts one line on the private channel. Throws if the radio is not connected or refuses it. */
    override fun post(line: String) {
        val c = client ?: throw RadioException("radio not connected")
        c.sendChannelText(slot, nextPostTimestamp(), line)
    }

    /**
     * Each post gets a timestamp one second past the previous one at least. Radios drop a packet
     * identical to one they just saw, and two identical replies sent in the same second (`sent mom`
     * twice) are identical packets. A few seconds of drift under a burst is harmless.
     */
    @Synchronized
    private fun nextPostTimestamp(): Long {
        val ts = maxOf(clock.nowMs() / 1000, lastPostTs + 1)
        lastPostTs = ts
        return ts
    }

    /** Waits until the link is ready or [timeoutMs] passes. For tests and for the harness. */
    fun awaitReady(timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (state.ready) return true
            Thread.sleep(10)
        }
        return state.ready
    }
}
