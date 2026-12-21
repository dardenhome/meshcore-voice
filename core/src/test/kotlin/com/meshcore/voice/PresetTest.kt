package com.meshcore.voice

import com.meshcore.voice.mesh.Preset
import com.meshcore.voice.mesh.SelfInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PresetTest {
    private fun info(f: Double = 910.525, bw: Double = 62.5, sf: Int = 7, cr: Int = 5) =
        SelfInfo("n", f, bw, sf, cr, 22)

    @Test fun `the preset matches`() = assertTrue(Preset.mismatches(info()).isEmpty())

    @Test fun `wrong frequency is reported`() {
        val m = Preset.mismatches(info(f = 915.0))
        assertEquals(1, m.size)
        assertTrue("frequency" in m[0] && "915.0" in m[0])
    }

    @Test fun `each parameter is checked`() {
        assertEquals(1, Preset.mismatches(info(bw = 125.0)).size)
        assertEquals(1, Preset.mismatches(info(sf = 9)).size)
        assertEquals(1, Preset.mismatches(info(cr = 8)).size)
        assertEquals(4, Preset.mismatches(info(f = 868.0, bw = 250.0, sf = 12, cr = 8)).size)
    }
}
