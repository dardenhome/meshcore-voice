package com.meshcore.voice

import com.meshcore.voice.bridge.MeshLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MeshLinesTest {
    private fun bytes(s: String) = s.toByteArray().size

    @Test fun `text cap leaves room for name and separator`() {
        assertEquals(160 - 6 - 2, MeshLines.textCap("bridge"))
    }

    @Test fun `short text is one line`() {
        assertEquals(listOf("sent mom"), MeshLines.split("sent mom", 100))
    }

    @Test fun `long text splits at spaces in order and every line fits`() {
        val words = (1..60).map { "word$it" }
        val lines = MeshLines.split(words.joinToString(" "), 50, maxLines = 100)
        assertTrue(lines.size > 1)
        assertTrue(lines.all { bytes(it) <= 50 })
        assertEquals(words, lines.flatMap { it.split(" ") })
    }

    @Test fun `a single huge word is cut hard`() {
        val lines = MeshLines.split("x".repeat(120), 50)
        assertEquals(listOf(50, 50, 20), lines.map { it.length })
    }

    @Test fun `output is capped at max lines and marked with an ellipsis`() {
        val lines = MeshLines.split((1..200).joinToString(" ") { "word$it" }, 40, maxLines = 3)
        assertEquals(3, lines.size)
        assertTrue(lines.last().endsWith("…"))
        assertTrue(lines.all { bytes(it) <= 40 })
    }

    @Test fun `cutOne leaves a fitting line alone`() {
        assertEquals("mom: on my way", MeshLines.cutOne("mom: on my way", 100))
    }

    @Test fun `cutOne cuts at a word boundary and marks it`() {
        val out = MeshLines.cutOne("mom: this is a rather long message that will not fit", 30)
        assertTrue(out.endsWith("…"))
        assertTrue(bytes(out) <= 30)
        assertTrue(out.dropLast(1).split(" ").all { it in "mom: this is a rather long message that will not fit".split(" ") })
    }

    @Test fun `multibyte characters are measured in bytes and never split`() {
        val lines = MeshLines.split("é".repeat(40), 21) // 2 bytes each
        assertTrue(lines.all { bytes(it) <= 21 })
        assertEquals("é".repeat(40), lines.joinToString(""))
    }
}
