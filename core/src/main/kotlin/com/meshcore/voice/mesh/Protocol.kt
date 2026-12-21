package com.meshcore.voice.mesh

/**
 * MeshCore companion protocol messages, payload level (no USB framing).
 * Source: docs/companion_protocol.md in the MeshCore repo, firmware v1.12.0+.
 * CMD_SET_DEVICE_TIME (0x06) is not in that document and is confirmed by Probe against real firmware.
 */
object Cmd {
    const val APP_START = 0x01
    const val SEND_CHANNEL_TXT = 0x03
    const val SET_DEVICE_TIME = 0x06
    const val SYNC_NEXT_MESSAGE = 0x0A
    const val DEVICE_QUERY = 0x16
    const val GET_CHANNEL = 0x1F
    const val SET_CHANNEL = 0x20
}

object Resp {
    const val OK = 0x00
    const val ERROR = 0x01
    const val SELF_INFO = 0x05
    const val MSG_SENT = 0x06
    const val CONTACT_MSG = 0x07
    const val CHANNEL_MSG = 0x08
    const val NO_MORE_MSGS = 0x0A
    const val DEVICE_INFO = 0x0D
    const val CONTACT_MSG_V3 = 0x10
    const val CHANNEL_MSG_V3 = 0x11
    const val CHANNEL_INFO = 0x12
    const val CHANNEL_DATA = 0x1B

    // Push codes: asynchronous, not a reply to a command.
    const val PUSH_MSG_WAITING = 0x83

    fun isPush(type: Int) = type >= 0x80
}

data class SelfInfo(
    val name: String,
    val frequencyMhz: Double,
    val bandwidthKhz: Double,
    val spreadingFactor: Int,
    val codingRate: Int,
    val txPower: Int,
)

data class DeviceInfo(
    val firmwareVersionCode: Int,
    val maxChannels: Int,
    val firmwareBuild: String,
    val model: String,
    val version: String,
)

data class ChannelInfo(val index: Int, val name: String, val secret: ByteArray)

/** A channel text. [text] is the full line as the firmware gives it, normally `Sender: body`. */
data class ChannelMessage(val channelIndex: Int, val pathLen: Int, val timestampSec: Long, val text: String)

class ProtocolException(message: String) : Exception(message)

object Protocol {
    // ---- commands ----

    fun appStart(appName: String = "meshcore-voice"): ByteArray =
        byteArrayOf(Cmd.APP_START.toByte(), 0, 0, 0, 0, 0, 0, 0) + appName.toByteArray(Charsets.UTF_8)

    fun deviceQuery(): ByteArray = byteArrayOf(Cmd.DEVICE_QUERY.toByte(), 0x03)

    fun getChannel(index: Int): ByteArray = byteArrayOf(Cmd.GET_CHANNEL.toByte(), index.toByte())

    fun setChannel(index: Int, name: String, secret: ByteArray): ByteArray {
        require(secret.size == 16) { "channel secret must be 16 bytes" }
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        require(nameBytes.size <= 32) { "channel name over 32 bytes" }
        val padded = nameBytes.copyOf(32)
        return byteArrayOf(Cmd.SET_CHANNEL.toByte(), index.toByte()) + padded + secret
    }

    fun setDeviceTime(epochSec: Long): ByteArray = byteArrayOf(Cmd.SET_DEVICE_TIME.toByte()) + u32(epochSec)

    fun sendChannelText(index: Int, epochSec: Long, text: String): ByteArray =
        byteArrayOf(Cmd.SEND_CHANNEL_TXT.toByte(), 0x00, index.toByte()) + u32(epochSec) + text.toByteArray(Charsets.UTF_8)

    fun syncNextMessage(): ByteArray = byteArrayOf(Cmd.SYNC_NEXT_MESSAGE.toByte())

    // ---- responses ----

    fun parseSelfInfo(p: ByteArray): SelfInfo {
        if (p.size < 58 || p[0].toInt() != Resp.SELF_INFO) throw ProtocolException("not a self-info frame (${p.size} bytes)")
        return SelfInfo(
            name = String(p, 58, p.size - 58, Charsets.UTF_8).trimEnd('\u0000').trim(),
            frequencyMhz = u32At(p, 48) / 1000.0,
            bandwidthKhz = u32At(p, 52) / 1000.0,
            spreadingFactor = p[56].toInt() and 0xFF,
            codingRate = p[57].toInt() and 0xFF,
            txPower = p[2].toInt() and 0xFF,
        )
    }

    fun parseDeviceInfo(p: ByteArray): DeviceInfo {
        if (p.size < 2 || p[0].toInt() != Resp.DEVICE_INFO) throw ProtocolException("not a device-info frame")
        val fw = p[1].toInt() and 0xFF
        if (fw < 3 || p.size < 80) {
            return DeviceInfo(fw, maxChannels = 1, firmwareBuild = "", model = "", version = "")
        }
        fun str(from: Int, len: Int) = String(p, from, len, Charsets.UTF_8).trimEnd('\u0000').trim()
        return DeviceInfo(
            firmwareVersionCode = fw,
            maxChannels = p[3].toInt() and 0xFF,
            firmwareBuild = str(8, 12),
            model = str(20, 40),
            version = str(60, 20),
        )
    }

    fun parseChannelInfo(p: ByteArray): ChannelInfo {
        if (p.size < 50 || p[0].toInt() != Resp.CHANNEL_INFO) throw ProtocolException("not a channel-info frame")
        val nameBytes = p.copyOfRange(2, 34)
        val end = nameBytes.indexOf(0).let { if (it < 0) nameBytes.size else it }
        return ChannelInfo(p[1].toInt() and 0xFF, String(nameBytes, 0, end, Charsets.UTF_8), p.copyOfRange(34, 50))
    }

    fun parseChannelMessage(p: ByteArray): ChannelMessage {
        val type = p.firstOrNull()?.toInt()?.and(0xFF) ?: throw ProtocolException("empty frame")
        val base = when (type) {
            Resp.CHANNEL_MSG -> 1
            Resp.CHANNEL_MSG_V3 -> 4 // SNR byte + 2 reserved
            else -> throw ProtocolException("not a channel message: 0x${type.toString(16)}")
        }
        if (p.size < base + 7) throw ProtocolException("channel message too short (${p.size} bytes)")
        return ChannelMessage(
            channelIndex = p[base].toInt() and 0xFF,
            pathLen = p[base + 1].toInt() and 0xFF,
            timestampSec = u32At(p, base + 3),
            text = String(p, base + 7, p.size - (base + 7), Charsets.UTF_8),
        )
    }

    /** Extracts the error code from an ERROR frame, or -1 if absent. */
    fun errorCode(p: ByteArray): Int = if (p.size >= 2) p[1].toInt() and 0xFF else -1

    // ---- helpers ----

    private fun u32(v: Long) = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte(),
    )

    private fun u32At(p: ByteArray, off: Int): Long =
        (p[off].toLong() and 0xFF) or
            ((p[off + 1].toLong() and 0xFF) shl 8) or
            ((p[off + 2].toLong() and 0xFF) shl 16) or
            ((p[off + 3].toLong() and 0xFF) shl 24)
}
