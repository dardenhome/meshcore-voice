package com.meshcore.voice.harness

import com.meshcore.voice.bridge.Bridge
import com.meshcore.voice.bridge.ChannelDeduper
import com.meshcore.voice.bridge.Contact
import com.meshcore.voice.bridge.ContactTable
import com.meshcore.voice.bridge.Inbox
import com.meshcore.voice.bridge.MeshPosterHolder
import com.meshcore.voice.bridge.ProcessedIds
import com.meshcore.voice.bridge.RateLimiter
import com.meshcore.voice.bridge.SystemClock
import com.meshcore.voice.gmail.ReplyAddress
import com.meshcore.voice.mesh.ChannelConfig
import com.meshcore.voice.mesh.RadioLink
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Runs the real bridge rules and the real radio link on the Mac against a real radio, with a fake
 * Gmail. This is what the phone will run, minus Android. Used to test with FieldSim.
 */
object BridgeRunner {
    private val fmt = DateTimeFormatter.ofPattern("HH:mm:ss")
    private fun log(s: String) = println("MCV ${LocalTime.now().format(fmt)} $s")

    fun run(portPath: String?, seconds: Int, gmailMode: String) {
        val port = portPath ?: JvmSerialTransport.candidates().singleOrNull() ?: error("pass --port")
        val cfg = HarnessConfig.load()
        val holder = MeshPosterHolder()
        val gmail = FakeGmailClient(gmailMode)
        val fakeAddr = ReplyAddress.parse("15550001111.15552223333.FakeToken01@txt.voice.google.com")!!
        val bridge = Bridge(
            SystemClock, gmail, holder,
            ContactTable(listOf(Contact("mom", "15552223333", fakeAddr))),
            Inbox(), ProcessedIds(), ChannelDeduper(), RateLimiter(), log = ::log,
        )
        val link = RadioLink(
            openTransport = { JvmSerialTransport(port) },
            bridge = bridge,
            channel = { ChannelConfig(cfg.channelName, cfg.channelSecret) },
            clock = SystemClock,
            log = ::log,
        )
        holder.target = link
        bridge.statusSource = { link.statusInfo(gmailSignedIn = true, lastPollMs = System.currentTimeMillis()) }
        link.onStateChange = { log("link ${it.phase} ${it.detail ?: ""}") }
        link.start()
        log("bridge running on $port for ${seconds}s, gmail=$gmailMode")
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            bridge.tick()
            Thread.sleep(1000)
        }
        link.stop()
        log("bridge stopped")
    }
}
