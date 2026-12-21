package com.meshcore.voice.frame

/**
 * USB serial framing for the MeshCore companion protocol.
 *
 * To the radio:   '<' (0x3C), uint16 little-endian length, payload.
 * From the radio: '>' (0x3E), uint16 little-endian length, payload.
 */
enum class Direction(val marker: Byte) {
    TO_RADIO('<'.code.toByte()),
    FROM_RADIO('>'.code.toByte()),
}

object FrameCodec {
    const val HEADER_SIZE = 3

    /** Companion frames are small. Anything larger than this is treated as line noise. */
    const val MAX_PAYLOAD = 512

    fun encode(payload: ByteArray, direction: Direction = Direction.TO_RADIO): ByteArray {
        require(payload.size <= 0xFFFF) { "payload too large: ${payload.size}" }
        val out = ByteArray(HEADER_SIZE + payload.size)
        out[0] = direction.marker
        out[1] = (payload.size and 0xFF).toByte()
        out[2] = ((payload.size shr 8) and 0xFF).toByte()
        payload.copyInto(out, HEADER_SIZE)
        return out
    }
}

/**
 * Incremental decoder. Feed it whatever bytes arrive, in any chunking, and it returns each
 * complete payload. A truncated frame is held until the rest arrives.
 *
 * Bytes that are not a frame start (boot text, debug output) are skipped. A length above
 * [FrameCodec.MAX_PAYLOAD] is treated as noise: the start byte is dropped and scanning resumes.
 */
class FrameDecoder(private val direction: Direction = Direction.FROM_RADIO) {
    private var buf = ByteArray(0)

    fun feed(bytes: ByteArray, length: Int = bytes.size): List<ByteArray> {
        buf += bytes.copyOf(length)
        val frames = mutableListOf<ByteArray>()
        while (true) {
            val start = buf.indexOf(direction.marker)
            if (start < 0) {
                buf = ByteArray(0)
                break
            }
            if (start > 0) buf = buf.copyOfRange(start, buf.size)
            if (buf.size < FrameCodec.HEADER_SIZE) break
            val len = (buf[1].toInt() and 0xFF) or ((buf[2].toInt() and 0xFF) shl 8)
            if (len > FrameCodec.MAX_PAYLOAD) {
                buf = buf.copyOfRange(1, buf.size)
                continue
            }
            val total = FrameCodec.HEADER_SIZE + len
            if (buf.size < total) break
            frames += buf.copyOfRange(FrameCodec.HEADER_SIZE, total)
            buf = buf.copyOfRange(total, buf.size)
        }
        return frames
    }

    /** Bytes held while waiting for the rest of a frame. */
    val pendingBytes: Int get() = buf.size

    fun reset() {
        buf = ByteArray(0)
    }
}
