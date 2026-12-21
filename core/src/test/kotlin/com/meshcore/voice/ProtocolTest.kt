package com.meshcore.voice

import com.meshcore.voice.mesh.Protocol
import com.meshcore.voice.mesh.ProtocolException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProtocolTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun `commands match the documented bytes`() {
        assertContentEquals(b(0x16, 0x03), Protocol.deviceQuery())
        assertContentEquals(b(0x1F, 0x01), Protocol.getChannel(1))
        assertContentEquals(b(0x0A), Protocol.syncNextMessage())
        val start = Protocol.appStart("mccli")
        assertContentEquals(b(0x01, 0, 0, 0, 0, 0, 0, 0, 0x6d, 0x63, 0x63, 0x6c, 0x69), start)
    }

    @Test fun `send channel text matches the documented example`() {
        // "Hello" to channel 1 at 1234567890
        assertContentEquals(
            b(0x03, 0x00, 0x01, 0xD2, 0x02, 0x96, 0x49, 0x48, 0x65, 0x6C, 0x6C, 0x6F),
            Protocol.sendChannelText(1, 1234567890, "Hello"),
        )
    }

    @Test fun `set channel pads the name to 32 bytes and appends the secret`() {
        val secret = ByteArray(16) { it.toByte() }
        val p = Protocol.setChannel(3, "ops", secret)
        assertEquals(50, p.size)
        assertEquals(0x20, p[0].toInt())
        assertEquals(3, p[1].toInt())
        assertEquals("ops", String(p, 2, 3))
        assertEquals(0, p[5].toInt())
        assertContentEquals(secret, p.copyOfRange(34, 50))
    }

    @Test fun `set channel rejects a bad secret or long name`() {
        assertFailsWith<IllegalArgumentException> { Protocol.setChannel(1, "x", ByteArray(32)) }
        assertFailsWith<IllegalArgumentException> { Protocol.setChannel(1, "x".repeat(33), ByteArray(16)) }
    }

    @Test fun `set device time is little-endian`() {
        assertContentEquals(b(0x06, 0xD2, 0x02, 0x96, 0x49), Protocol.setDeviceTime(1234567890))
    }

    @Test fun `parses self info including radio parameters and name`() {
        val p = ByteArray(58)
        p[0] = 0x05
        p[2] = 22 // tx power
        fun put32(off: Int, v: Long) { for (i in 0..3) p[off + i] = ((v shr (8 * i)) and 0xFF).toByte() }
        put32(48, 910_525)
        put32(52, 62_500)
        p[56] = 7
        p[57] = 5
        val info = Protocol.parseSelfInfo(p + "Bridge Radio".toByteArray())
        assertEquals("Bridge Radio", info.name)
        assertEquals(910.525, info.frequencyMhz, 1e-9)
        assertEquals(62.5, info.bandwidthKhz, 1e-9)
        assertEquals(7, info.spreadingFactor)
        assertEquals(5, info.codingRate)
        assertEquals(22, info.txPower)
    }

    @Test fun `short self info is rejected`() {
        assertFailsWith<ProtocolException> { Protocol.parseSelfInfo(b(0x05, 0, 0)) }
    }

    @Test fun `parses device info`() {
        val p = ByteArray(82)
        p[0] = 0x0D
        p[1] = 10
        p[3] = 8
        fun str(off: Int, s: String) = s.toByteArray().copyInto(p, off)
        str(8, "21 Mar 2026")
        str(20, "Heltec V3")
        str(60, "v1.12.0")
        val d = Protocol.parseDeviceInfo(p)
        assertEquals(10, d.firmwareVersionCode)
        assertEquals(8, d.maxChannels)
        assertEquals("Heltec V3", d.model)
        assertEquals("v1.12.0", d.version)
    }

    @Test fun `parses a standard channel message`() {
        val text = "Alice: hello"
        val frame = b(0x08, 2, 1, 0, 0xD2, 0x02, 0x96, 0x49) + text.toByteArray()
        val m = Protocol.parseChannelMessage(frame)
        assertEquals(2, m.channelIndex)
        assertEquals(1234567890L, m.timestampSec)
        assertEquals(text, m.text)
    }

    @Test fun `parses a V3 channel message with SNR`() {
        val text = "Bob: hi"
        val frame = b(0x11, 20, 0, 0, 1, 3, 0, 0xD2, 0x02, 0x96, 0x49) + text.toByteArray()
        val m = Protocol.parseChannelMessage(frame)
        assertEquals(1, m.channelIndex)
        assertEquals(3, m.pathLen)
        assertEquals(1234567890L, m.timestampSec)
        assertEquals(text, m.text)
    }

    @Test fun `timestamp above 2^31 stays positive`() {
        val frame = b(0x08, 0, 0, 0, 0xFF, 0xFF, 0xFF, 0xFF) + "A: x".toByteArray()
        assertEquals(4294967295L, Protocol.parseChannelMessage(frame).timestampSec)
    }

    @Test fun `parses channel info`() {
        val secret = ByteArray(16) { (it + 1).toByte() }
        val name = "ops".toByteArray().copyOf(32)
        val info = Protocol.parseChannelInfo(b(0x12, 4) + name + secret)
        assertEquals(4, info.index)
        assertEquals("ops", info.name)
        assertContentEquals(secret, info.secret)
    }

    @Test fun `non-channel frame is rejected by the channel parser`() {
        assertFailsWith<ProtocolException> { Protocol.parseChannelMessage(b(0x07, 0, 0, 0, 0, 0, 0, 0)) }
    }
}
