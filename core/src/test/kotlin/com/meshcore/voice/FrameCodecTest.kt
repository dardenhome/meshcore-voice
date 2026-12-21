package com.meshcore.voice

import com.meshcore.voice.frame.Direction
import com.meshcore.voice.frame.FrameCodec
import com.meshcore.voice.frame.FrameDecoder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FrameCodecTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun `outbound frame is less-than, little-endian length, payload`() {
        val out = FrameCodec.encode(b(0x16, 0x03), Direction.TO_RADIO)
        assertContentEquals(b(0x3C, 0x02, 0x00, 0x16, 0x03), out)
    }

    @Test fun `inbound frame is greater-than, little-endian length, payload`() {
        val out = FrameCodec.encode(b(0x05, 0x01), Direction.FROM_RADIO)
        assertContentEquals(b(0x3E, 0x02, 0x00, 0x05, 0x01), out)
    }

    @Test fun `length above 255 uses both length bytes`() {
        val payload = ByteArray(300) { 7 }
        val out = FrameCodec.encode(payload)
        assertEquals(0x3C.toByte(), out[0])
        assertEquals(0x2C.toByte(), out[1]) // 300 = 0x012C
        assertEquals(0x01.toByte(), out[2])
        assertEquals(303, out.size)
    }

    @Test fun `decoder round trips both directions`() {
        for (d in Direction.entries) {
            val payload = b(1, 2, 3, 4, 5)
            val frames = FrameDecoder(d).feed(FrameCodec.encode(payload, d))
            assertEquals(1, frames.size)
            assertContentEquals(payload, frames[0])
        }
    }

    @Test fun `decoder ignores frames marked for the other direction`() {
        val toRadio = FrameCodec.encode(b(9, 9), Direction.TO_RADIO)
        assertTrue(FrameDecoder(Direction.FROM_RADIO).feed(toRadio).isEmpty())
    }

    @Test fun `truncated frame waits for the rest`() {
        val d = FrameDecoder(Direction.FROM_RADIO)
        val whole = FrameCodec.encode(b(0x08, 1, 2, 3, 4, 5, 6), Direction.FROM_RADIO)
        assertTrue(d.feed(whole.copyOfRange(0, 2)).isEmpty())
        assertTrue(d.feed(whole.copyOfRange(2, 6)).isEmpty())
        assertEquals(6, d.pendingBytes)
        val frames = d.feed(whole.copyOfRange(6, whole.size))
        assertEquals(1, frames.size)
        assertContentEquals(b(0x08, 1, 2, 3, 4, 5, 6), frames[0])
        assertEquals(0, d.pendingBytes)
    }

    @Test fun `one byte at a time still yields every frame`() {
        val d = FrameDecoder(Direction.FROM_RADIO)
        val stream = FrameCodec.encode(b(1, 2), Direction.FROM_RADIO) + FrameCodec.encode(b(3), Direction.FROM_RADIO)
        val got = stream.flatMap { d.feed(byteArrayOf(it)) }
        assertEquals(2, got.size)
        assertContentEquals(b(1, 2), got[0])
        assertContentEquals(b(3), got[1])
    }

    @Test fun `two frames in one read both come out`() {
        val stream = FrameCodec.encode(b(1), Direction.FROM_RADIO) + FrameCodec.encode(b(2, 2), Direction.FROM_RADIO)
        assertEquals(2, FrameDecoder(Direction.FROM_RADIO).feed(stream).size)
    }

    @Test fun `noise before a frame is skipped`() {
        val noise = "boot text\r\n".toByteArray()
        val frames = FrameDecoder(Direction.FROM_RADIO).feed(noise + FrameCodec.encode(b(0x0A), Direction.FROM_RADIO))
        assertEquals(1, frames.size)
        assertContentEquals(b(0x0A), frames[0])
    }

    @Test fun `absurd length is treated as noise and scanning resumes`() {
        val bad = b(0x3E, 0xFF, 0xFF) // claims 65535 bytes
        val good = FrameCodec.encode(b(0x00), Direction.FROM_RADIO)
        val frames = FrameDecoder(Direction.FROM_RADIO).feed(bad + good)
        assertEquals(1, frames.size)
        assertContentEquals(b(0x00), frames[0])
    }

    @Test fun `empty payload frame decodes`() {
        val frames = FrameDecoder(Direction.FROM_RADIO).feed(FrameCodec.encode(ByteArray(0), Direction.FROM_RADIO))
        assertEquals(1, frames.size)
        assertEquals(0, frames[0].size)
    }
}
