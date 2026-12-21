package com.meshcore.voice.harness

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class RadioConfigTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun `radio params are kHz and Hz little-endian`() {
        // 910525 kHz = 0x000DE4BD, 62500 Hz = 0x0000F424
        assertContentEquals(
            b(0x0B, 0xBD, 0xE4, 0x0D, 0x00, 0x24, 0xF4, 0x00, 0x00, 7, 5),
            RadioConfig.setRadioParamsFrame(910_525, 62_500, 7, 5),
        )
    }

    @Test fun `node name frame is the command byte then the name`() {
        assertContentEquals(b(0x08) + "bridge".toByteArray(), RadioConfig.setAdvertNameFrame("bridge"))
        assertFailsWith<IllegalArgumentException> { RadioConfig.setAdvertNameFrame("") }
        assertFailsWith<IllegalArgumentException> { RadioConfig.setAdvertNameFrame("x".repeat(32)) }
    }

    @Test fun `tx power frame is the command byte then dBm`() {
        assertContentEquals(b(0x0C, 2), RadioConfig.setTxPowerFrame(2))
        assertFailsWith<IllegalArgumentException> { RadioConfig.setTxPowerFrame(0) }
        assertFailsWith<IllegalArgumentException> { RadioConfig.setTxPowerFrame(31) }
    }
}
