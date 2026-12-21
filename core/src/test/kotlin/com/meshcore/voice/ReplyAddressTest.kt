package com.meshcore.voice

import com.meshcore.voice.gmail.ReplyAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReplyAddressTest {
    private val good = "15550001111.15552223333.AbCdEf1234@txt.voice.google.com"

    @Test fun `accepts the proven shape`() {
        val a = assertNotNull(ReplyAddress.parse(good))
        assertEquals("15550001111", a.voiceNumber)
        assertEquals("15552223333", a.theirNumber)
        assertEquals("AbCdEf1234", a.token)
        assertEquals(good, a.full)
    }

    @Test fun `extracts the sender phone from the second number`() {
        val a = assertNotNull(ReplyAddress.parse("15550001111.15552223333.AbCdEf1234@txt.voice.google.com"))
        assertEquals("15552223333", a.theirNumber)
    }

    @Test fun `rejects a missing token`() {
        assertNull(ReplyAddress.parse("15550001111.15552223333@txt.voice.google.com"))
        assertNull(ReplyAddress.parse("15550001111.15552223333.@txt.voice.google.com"))
    }

    @Test fun `rejects the grandcentral bounce address`() {
        assertNull(ReplyAddress.parse("15550001111.15552223333.AbCdEf1234@grandcentral.bounces.google.com"))
    }

    @Test fun `rejects other domains and junk`() {
        assertNull(ReplyAddress.parse("15550001111.15552223333.AbCdEf1234@gmail.com"))
        assertNull(ReplyAddress.parse("15550001111.15552223333.AbCdEf1234@evil.txt.voice.google.com.example.com"))
        assertNull(ReplyAddress.parse("not an address"))
        assertNull(ReplyAddress.parse(""))
        assertNull(ReplyAddress.parse("abc.def.ghijkl@txt.voice.google.com")) // numbers must be digits
    }

    @Test fun `domain match is case-insensitive`() {
        assertNotNull(ReplyAddress.parse(good.replace("txt.voice", "TXT.Voice")))
    }

    @Test fun `parses a From header with a display name`() {
        val a = assertNotNull(ReplyAddress.parseFromHeader("\"Mom\" <$good>"))
        assertEquals(good, a.full)
    }

    @Test fun `parses a bare From header`() {
        assertNotNull(ReplyAddress.parseFromHeader(good))
    }

    @Test fun `From header with a non-voice address is rejected`() {
        assertNull(ReplyAddress.parseFromHeader("Someone <someone@example.com>"))
    }

    @Test fun `toString hides the token and full address`() {
        val s = assertNotNull(ReplyAddress.parse(good)).toString()
        assertFalse("AbCdEf1234" in s)
        assertFalse("txt.voice" in s)
        assertTrue("3333" in s)
    }

    @Test fun `phones compare by digits and ignore a leading US country code`() {
        assertTrue(ReplyAddress.samePhone("+1 (555) 222-3333", "15552223333"))
        assertTrue(ReplyAddress.samePhone("5552223333", "15552223333"))
        assertFalse(ReplyAddress.samePhone("5552223333", "5552223334"))
        assertFalse(ReplyAddress.samePhone("", ""))
    }

    @Test fun `display name drops quotes and the SMS suffix`() {
        assertEquals("Mom", ReplyAddress.displayName("\"Mom (SMS)\" <$good>"))
        assertEquals("Mom Smith", ReplyAddress.displayName("Mom Smith <$good>"))
        assertEquals("", ReplyAddress.displayName(good))
    }
}
