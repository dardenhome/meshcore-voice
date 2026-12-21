package com.meshcore.voice

import com.meshcore.voice.frame.Direction
import com.meshcore.voice.frame.FrameCodec
import com.meshcore.voice.frame.FrameDecoder
import com.meshcore.voice.mesh.Transport
import com.meshcore.voice.mesh.TransportListener
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** A companion radio behind a [Transport], good enough to run the link and bridge against. */
class SimRadio(
    var name: String = "bridge",
    var freqMhz: Double = 910.525,
    var bwKhz: Double = 62.5,
    var sf: Int = 7,
    var cr: Int = 5,
    private val maxChannels: Int = 8,
) : Transport {
    private val toHost = LinkedBlockingQueue<ByteArray>()
    private val decoder = FrameDecoder(Direction.TO_RADIO)
    private var reader: Thread? = null
    @Volatile private var listener: TransportListener? = null
    @Volatile private var unplugged = false

    val channels = HashMap<Int, Pair<String, ByteArray>>().apply { put(0, "Public" to ByteArray(16) { 0x11 }) }
    val sent = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, String>>())
    val sentTimestamps = java.util.Collections.synchronizedList(mutableListOf<Long>())
    val commands = java.util.Collections.synchronizedList(mutableListOf<Int>())
    @Volatile var setChannelCalls = 0
    @Volatile var timeSet: Long? = null
    private val queue = ArrayDeque<ByteArray>()

    override fun open(listener: TransportListener) {
        if (unplugged) throw IOException("device gone")
        this.listener = listener
        reader = thread(isDaemon = true, name = "sim-radio-reader") {
            try {
                while (true) listener.onBytes(toHost.take())
            } catch (_: InterruptedException) {
            }
        }
    }

    override fun write(bytes: ByteArray) {
        if (unplugged) throw IOException("device gone")
        for (f in decoder.feed(bytes)) handle(f)
    }

    override fun close() {
        reader?.interrupt()
    }

    fun unplug() {
        unplugged = true
        reader?.interrupt()
        listener?.onClosed(IOException("USB device detached"))
    }

    /** A message arrives over the air. */
    fun hear(channel: Int, text: String, tsSec: Long, notify: Boolean = true) {
        val frame = byteArrayOf(0x08, channel.toByte(), 0, 0) + u32(tsSec) + text.toByteArray()
        synchronized(queue) { queue.addLast(frame) }
        if (notify) say(byteArrayOf(0x83.toByte()))
    }

    fun textsSent(): List<String> = synchronized(sent) { sent.map { it.second } }

    private fun say(payload: ByteArray) = toHost.put(FrameCodec.encode(payload, Direction.FROM_RADIO))

    private fun handle(f: ByteArray) {
        val cmd = f[0].toInt() and 0xFF
        commands += cmd
        when (cmd) {
            0x16 -> say(ByteArray(82).also {
                it[0] = 0x0D; it[1] = 10; it[3] = maxChannels.toByte()
                "v1.19.0-sim".toByteArray().copyInto(it, 60)
            })
            0x01 -> say(ByteArray(58).also {
                it[0] = 0x05; it[2] = 22
                u32(Math.round(freqMhz * 1000)).copyInto(it, 48)
                u32(Math.round(bwKhz * 1000)).copyInto(it, 52)
                it[56] = sf.toByte(); it[57] = cr.toByte()
            } + name.toByteArray())
            0x1F -> {
                val i = f[1].toInt() and 0xFF
                val (n, sec) = channels[i] ?: ("" to ByteArray(16))
                say(byteArrayOf(0x12, i.toByte()) + n.toByteArray().copyOf(32) + sec)
            }
            0x20 -> {
                setChannelCalls++
                val i = f[1].toInt() and 0xFF
                val n = String(f, 2, 32).trimEnd('\u0000')
                channels[i] = n to f.copyOfRange(34, 50)
                say(byteArrayOf(0x00))
            }
            0x06 -> {
                timeSet = (f[1].toLong() and 0xFF) or ((f[2].toLong() and 0xFF) shl 8) or
                    ((f[3].toLong() and 0xFF) shl 16) or ((f[4].toLong() and 0xFF) shl 24)
                say(byteArrayOf(0x00))
            }
            0x03 -> {
                sentTimestamps += (f[3].toLong() and 0xFF) or ((f[4].toLong() and 0xFF) shl 8) or ((f[5].toLong() and 0xFF) shl 16) or ((f[6].toLong() and 0xFF) shl 24)
                sent += (f[2].toInt() and 0xFF) to String(f, 7, f.size - 7)
                say(byteArrayOf(0x06, 0, 0, 0, 0, 0, 0, 0, 0, 0))
            }
            0x0A -> say(synchronized(queue) { queue.removeFirstOrNull() } ?: byteArrayOf(0x0A))
            else -> say(byteArrayOf(0x01, 1)) // unsupported
        }
    }

    private fun u32(v: Long) = ByteArray(4) { ((v shr (8 * it)) and 0xFF).toByte() }
}
