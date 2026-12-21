package com.meshcore.voice.debug

import com.meshcore.voice.frame.Direction
import com.meshcore.voice.frame.FrameCodec
import com.meshcore.voice.frame.FrameDecoder
import com.meshcore.voice.mesh.Transport
import com.meshcore.voice.mesh.TransportListener
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** A simulated companion radio for the demo app. Speaks just enough of the protocol to look real. */
class DemoRadio : Transport {
    private val toHost = LinkedBlockingQueue<ByteArray>()
    private val decoder = FrameDecoder(Direction.TO_RADIO)
    private var reader: Thread? = null
    private val queue = ArrayDeque<ByteArray>()
    private val channels = HashMap<Int, Pair<String, ByteArray>>().apply { put(0, "Public" to ByteArray(16) { 0x11 }) }

    init {
        current = this
    }

    override fun open(listener: TransportListener) {
        reader = thread(isDaemon = true, name = "demo-radio") {
            try {
                while (true) listener.onBytes(toHost.take())
            } catch (_: InterruptedException) {
            }
        }
    }

    override fun write(bytes: ByteArray) {
        for (f in decoder.feed(bytes)) handle(f)
    }

    override fun close() {
        reader?.interrupt()
        if (current === this) current = null
    }

    /** A message arrives over the air on [channel]. */
    fun hear(channel: Int, text: String, tsSec: Long) {
        synchronized(queue) { queue.addLast(byteArrayOf(0x08, channel.toByte(), 0, 0) + u32(tsSec) + text.toByteArray()) }
        say(byteArrayOf(0x83.toByte()))
    }

    private fun say(payload: ByteArray) = toHost.put(FrameCodec.encode(payload, Direction.FROM_RADIO))

    private fun handle(f: ByteArray) {
        when (f[0].toInt() and 0xFF) {
            0x16 -> say(ByteArray(82).also {
                it[0] = 0x0D; it[1] = 10; it[3] = 8
                "v1.19.0".toByteArray().copyInto(it, 60)
            })
            0x01 -> say(ByteArray(58).also {
                it[0] = 0x05; it[2] = 22
                u32(910_525).copyInto(it, 48)
                u32(62_500).copyInto(it, 52)
                it[56] = 7; it[57] = 5
            } + "bridge".toByteArray())
            0x1F -> {
                val i = f[1].toInt() and 0xFF
                val (n, sec) = channels[i] ?: ("" to ByteArray(16))
                say(byteArrayOf(0x12, i.toByte()) + n.toByteArray().copyOf(32) + sec)
            }
            0x20 -> {
                channels[f[1].toInt() and 0xFF] = String(f, 2, 32).trimEnd('\u0000') to f.copyOfRange(34, 50)
                say(byteArrayOf(0x00))
            }
            0x06 -> say(byteArrayOf(0x00))
            0x03 -> say(byteArrayOf(0x06, 0, 0, 0, 0, 0, 0, 0, 0, 0))
            0x0A -> say(synchronized(queue) { queue.removeFirstOrNull() } ?: byteArrayOf(0x0A))
            else -> say(byteArrayOf(0x01, 1))
        }
    }

    private fun u32(v: Long) = ByteArray(4) { ((v shr (8 * it)) and 0xFF).toByte() }

    companion object {
        @Volatile var current: DemoRadio? = null
    }
}
