package com.meshcore.voice

import com.meshcore.voice.frame.Direction
import com.meshcore.voice.frame.FrameCodec
import com.meshcore.voice.frame.FrameDecoder
import com.meshcore.voice.mesh.CompanionClient
import com.meshcore.voice.mesh.Resp
import com.meshcore.voice.mesh.Transport
import com.meshcore.voice.mesh.TransportListener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A radio simulated behind a [Transport]. Like a real serial port, everything the "radio" says is
 * delivered from ONE reader thread, one chunk at a time.
 */
private class FakeRadio : Transport {
    private val toHost = LinkedBlockingQueue<ByteArray>()
    private val decoder = FrameDecoder(Direction.TO_RADIO)
    private var reader: Thread? = null
    val received = mutableListOf<ByteArray>()

    /** What the radio answers to a command byte. */
    var replyFor: (cmd: Int) -> ByteArray? = { null }

    override fun open(listener: TransportListener) {
        reader = thread(isDaemon = true, name = "fake-serial-reader") {
            try {
                while (true) listener.onBytes(toHost.take())
            } catch (_: InterruptedException) {
            }
        }
    }

    override fun write(bytes: ByteArray) {
        for (frame in decoder.feed(bytes)) {
            received += frame
            replyFor(frame[0].toInt() and 0xFF)?.let { say(it) }
        }
    }

    /** The radio speaks unprompted (a push). */
    fun say(payload: ByteArray) {
        toHost.put(FrameCodec.encode(payload, Direction.FROM_RADIO))
    }

    override fun close() {
        reader?.interrupt()
    }
}

class CompanionClientTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun channelMsg(text: String) = b(0x08, 1, 0, 0, 0x01, 0x00, 0x00, 0x00) + text.toByteArray()

    @Test fun `a push handler may send commands without deadlocking the reader`() {
        val radio = FakeRadio()
        val queue = ArrayDeque(listOf(channelMsg("Alice: hello")))
        radio.replyFor = { cmd ->
            if (cmd == 0x0A) queue.removeFirstOrNull() ?: b(Resp.NO_MORE_MSGS) else null
        }
        val client = CompanionClient(radio, commandTimeoutMs = 2_000)
        val got = LinkedBlockingQueue<String>()
        val failure = LinkedBlockingQueue<Throwable>()
        client.onPush = { type, _ ->
            if (type == Resp.PUSH_MSG_WAITING) {
                try {
                    client.drainMessages { got.put(it.text) }
                } catch (e: Throwable) {
                    failure.put(e)
                }
            }
        }
        client.open()

        radio.say(b(Resp.PUSH_MSG_WAITING))

        assertEquals("Alice: hello", got.poll(5, TimeUnit.SECONDS), "message was never drained: ${failure.peek()}")
        assertTrue(failure.isEmpty(), "drain failed: ${failure.peek()}")
        client.close()
    }

    @Test fun `pushes are delivered in order`() {
        val radio = FakeRadio()
        val client = CompanionClient(radio)
        val seen = LinkedBlockingQueue<Int>()
        val done = CountDownLatch(3)
        client.onPush = { type, _ -> seen.put(type); done.countDown() }
        client.open()
        radio.say(b(0x83))
        radio.say(b(0x88, 1))
        radio.say(b(0x80))
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(0x83, 0x88, 0x80), seen.toList())
        client.close()
    }

    @Test fun `replies are matched to the command and pushes in between are not mistaken for them`() {
        val radio = FakeRadio()
        radio.replyFor = { cmd ->
            if (cmd == 0x1F) {
                radio.say(b(0x88, 9)) // a log push lands before the reply
                b(0x12, 1) + "ops".toByteArray().copyOf(32) + ByteArray(16) { 7 }
            } else {
                null
            }
        }
        val client = CompanionClient(radio, commandTimeoutMs = 2_000)
        client.open()
        val info = client.getChannel(1)
        assertEquals("ops", info.name)
        client.close()
    }

    @Test fun `a client can be reopened after close and still deliver pushes`() {
        val radio = FakeRadio()
        val client = CompanionClient(radio)
        val seen = LinkedBlockingQueue<Int>()
        client.onPush = { type, _ -> seen.put(type) }
        client.open()
        client.close()
        client.open()
        radio.say(b(0x83))
        assertEquals(0x83, seen.poll(5, TimeUnit.SECONDS))
        client.close()
    }
}
