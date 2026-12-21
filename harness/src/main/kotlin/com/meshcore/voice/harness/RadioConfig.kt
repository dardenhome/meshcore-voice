package com.meshcore.voice.harness

import com.meshcore.voice.mesh.CompanionClient
import com.meshcore.voice.mesh.Preset
import com.meshcore.voice.mesh.Protocol
import com.meshcore.voice.mesh.Resp
import com.meshcore.voice.mesh.SelfInfo

/**
 * Development-only radio configuration. Lives in :harness on purpose, so the shipped app has no
 * code path that retunes or renames a radio.
 */
object RadioConfig {
    private const val CMD_SET_ADVERT_NAME = 0x08
    private const val CMD_SET_RADIO_PARAMS = 0x0B
    private const val CMD_SET_TX_POWER = 0x0C

    private fun u32(v: Long) = ByteArray(4) { ((v shr (8 * it)) and 0xFF).toByte() }

    /** Frequency in kHz and bandwidth in Hz, as the firmware stores them. */
    fun setRadioParamsFrame(freqKhz: Long, bwHz: Long, sf: Int, cr: Int): ByteArray =
        byteArrayOf(CMD_SET_RADIO_PARAMS.toByte()) + u32(freqKhz) + u32(bwHz) + byteArrayOf(sf.toByte(), cr.toByte())

    fun setAdvertNameFrame(name: String): ByteArray {
        val b = name.toByteArray(Charsets.UTF_8)
        require(b.isNotEmpty() && b.size <= 31) { "node name must be 1..31 bytes" }
        return byteArrayOf(CMD_SET_ADVERT_NAME.toByte()) + b
    }

    fun setTxPowerFrame(dbm: Int): ByteArray {
        require(dbm in 1..30) { "tx power must be 1..30 dBm" }
        return byteArrayOf(CMD_SET_TX_POWER.toByte(), dbm.toByte())
    }

    fun setTxPower(c: CompanionClient, dbm: Int) {
        c.request(setTxPowerFrame(dbm), Resp.OK)
    }

    fun applyPreset(c: CompanionClient) {
        c.request(
            setRadioParamsFrame(
                Math.round(Preset.FREQUENCY_MHZ * 1000),
                Math.round(Preset.BANDWIDTH_KHZ * 1000),
                Preset.SPREADING_FACTOR,
                Preset.CODING_RATE,
            ),
            Resp.OK,
        )
    }

    fun rename(c: CompanionClient, name: String) {
        c.request(setAdvertNameFrame(name), Resp.OK)
    }

    /** Re-reads self info to confirm a change took effect. */
    fun readSelfInfo(c: CompanionClient): SelfInfo =
        Protocol.parseSelfInfo(c.request(Protocol.appStart(), Resp.SELF_INFO))
}
