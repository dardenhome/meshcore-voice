package com.meshcore.voice.mesh

import com.meshcore.voice.frame.Direction
import com.meshcore.voice.frame.FrameCodec
import com.meshcore.voice.frame.FrameDecoder
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class RadioException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Synchronous companion-protocol client over a [Transport]. One command is in flight at a time.
 *
 * Frames with a type of 0x80 or above are pushes. They go to [onPush]. Everything else is a reply
 * to the command in flight. Call [open] and then [connect] before anything else.
 */
class CompanionClient(
    private val transport: Transport,
    private val log: (String) -> Unit = {},
    var commandTimeoutMs: Long = 5_000,
) : TransportListener {
    private val decoder = FrameDecoder(Direction.FROM_RADIO)
    private val replies = LinkedBlockingQueue<ByteArray>()
    private val commandLock = Any()
    private val closed = AtomicBoolean(false)
    @Volatile private var pushWorker = newPushWorker()

    private fun newPushWorker() = Executors.newSingleThreadExecutor { r -> Thread(r, "companion-push").apply { isDaemon = true } }

    /**
     * Called on a dedicated worker thread, in the order pushes arrived, never on the transport's
     * reader thread. So a handler may send commands and wait for replies.
     */
    @Volatile var onPush: (type: Int, payload: ByteArray) -> Unit = { _, _ -> }

    @Volatile var onClosed: (Throwable?) -> Unit = {}

    @Volatile var selfInfo: SelfInfo? = null; private set
    @Volatile var deviceInfo: DeviceInfo? = null; private set

    fun open() {
        closed.set(false)
        pushWorker = newPushWorker()
        decoder.reset()
        replies.clear()
        transport.open(this)
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            transport.close()
            pushWorker.shutdownNow()
        }
    }

    override fun onBytes(bytes: ByteArray) {
        for (frame in decoder.feed(bytes)) {
            if (frame.isEmpty()) continue
            val type = frame[0].toInt() and 0xFF
            if (Resp.isPush(type)) {
                try {
                    pushWorker.execute {
                        try {
                            onPush(type, frame)
                        } catch (e: Exception) {
                            log("push handler failed: ${e.message}")
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    // closing
                }
            } else {
                replies.put(frame)
            }
        }
    }

    override fun onClosed(cause: Throwable?) {
        if (closed.compareAndSet(false, true)) {
            pushWorker.shutdownNow()
            onClosed.invoke(cause)
        }
    }

    /** Device query, then app start. Fills [deviceInfo] and [selfInfo]. */
    fun connect() {
        deviceInfo = Protocol.parseDeviceInfo(request(Protocol.deviceQuery(), Resp.DEVICE_INFO))
        selfInfo = Protocol.parseSelfInfo(request(Protocol.appStart(), Resp.SELF_INFO))
    }

    fun setDeviceTime(epochSec: Long) {
        request(Protocol.setDeviceTime(epochSec), Resp.OK)
    }

    fun getChannel(index: Int): ChannelInfo =
        Protocol.parseChannelInfo(request(Protocol.getChannel(index), Resp.CHANNEL_INFO))

    fun setChannel(index: Int, name: String, secret: ByteArray) {
        request(Protocol.setChannel(index, name, secret), Resp.OK, timeoutMs = maxOf(commandTimeoutMs, 10_000))
    }

    fun sendChannelText(index: Int, epochSec: Long, text: String) {
        request(Protocol.sendChannelText(index, epochSec, text), Resp.MSG_SENT, Resp.OK)
    }

    /** Pulls queued messages until the radio reports none. Non-channel frames are skipped. */
    fun drainMessages(handler: (ChannelMessage) -> Unit) {
        while (true) {
            val frame = request(
                Protocol.syncNextMessage(),
                Resp.CHANNEL_MSG, Resp.CHANNEL_MSG_V3, Resp.CONTACT_MSG, Resp.CONTACT_MSG_V3,
                Resp.CHANNEL_DATA, Resp.NO_MORE_MSGS,
            )
            when (frame[0].toInt() and 0xFF) {
                Resp.NO_MORE_MSGS -> return
                Resp.CHANNEL_MSG, Resp.CHANNEL_MSG_V3 -> handler(Protocol.parseChannelMessage(frame))
                else -> log("skipping non-channel message type 0x${(frame[0].toInt() and 0xFF).toString(16)}")
            }
        }
    }

    /**
     * Sends [command] and waits for a reply whose type is one of [expected]. An ERROR reply throws.
     * A reply of any other type is logged and skipped.
     */
    fun request(command: ByteArray, vararg expected: Int, timeoutMs: Long = commandTimeoutMs): ByteArray =
        synchronized(commandLock) { requestLocked(command, expected, timeoutMs) }

    private fun requestLocked(command: ByteArray, expected: IntArray, timeoutMs: Long): ByteArray {
            if (closed.get()) throw RadioException("radio connection is closed")
            replies.clear()
            try {
                transport.write(FrameCodec.encode(command, Direction.TO_RADIO))
            } catch (e: Exception) {
                throw RadioException("write failed: ${e.message}", e)
            }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            val cmdHex = "0x" + (command[0].toInt() and 0xFF).toString(16)
            while (true) {
                val left = deadline - System.nanoTime()
                val frame = (if (left > 0) replies.poll(left, TimeUnit.NANOSECONDS) else null)
                    ?: throw RadioException("timeout waiting for reply to $cmdHex")
                val type = frame[0].toInt() and 0xFF
                when {
                    type in expected -> return frame
                    type == Resp.ERROR -> throw RadioException("radio error code ${Protocol.errorCode(frame)}")
                    else -> log("ignoring unexpected reply type 0x${type.toString(16)}")
                }
            }
    }
}
