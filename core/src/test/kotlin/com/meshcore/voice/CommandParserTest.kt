package com.meshcore.voice

import com.meshcore.voice.bridge.CommandParser
import com.meshcore.voice.bridge.ContactNames
import com.meshcore.voice.bridge.Gsm7
import com.meshcore.voice.bridge.ParsedCommand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommandParserTest {
    private val names = setOf("mom", "dad-2")

    private fun p(s: String) = CommandParser.parse(s, names)

    @Test fun `name then message sends the rest`() {
        assertEquals(ParsedCommand.Send("mom", "need help at the gate"), p("mom need help at the gate"))
    }

    @Test fun `matching is case-insensitive and the body keeps its case`() {
        assertEquals(ParsedCommand.Send("mom", "Need Help"), p("MOM Need Help"))
    }

    @Test fun `message is trimmed and sent as is`() {
        assertEquals(ParsedCommand.Send("mom", "hi  there"), p("  mom    hi  there  "))
    }

    @Test fun `test name sends the fixed body`() {
        assertEquals(ParsedCommand.Test("mom"), p("test mom"))
        assertEquals(ParsedCommand.Test("mom"), p("TEST Mom"))
    }

    @Test fun `test with a missing or unknown name is unknown`() {
        assertEquals(ParsedCommand.Unknown, p("test"))
        assertEquals(ParsedCommand.Unknown, p("test bob"))
    }

    @Test fun `help status inbox`() {
        assertEquals(ParsedCommand.Help, p("help"))
        assertEquals(ParsedCommand.Status, p("Status"))
        assertEquals(ParsedCommand.Inbox, p("INBOX"))
    }

    @Test fun `unknown first token is unknown and never a send`() {
        assertEquals(ParsedCommand.Unknown, p("bob hello"))
        assertEquals(ParsedCommand.Unknown, p("15555550100 hello")) // a number typed on the mesh
        assertEquals(ParsedCommand.Unknown, p(""))
        assertEquals(ParsedCommand.Unknown, p("   "))
    }

    @Test fun `known name with an empty message is empty`() {
        assertEquals(ParsedCommand.Empty, p("mom"))
        assertEquals(ParsedCommand.Empty, p("mom    "))
    }

    @Test fun `hyphenated names work`() {
        assertEquals(ParsedCommand.Send("dad-2", "hi"), p("dad-2 hi"))
    }

    @Test fun `reserved names cannot be contacts`() {
        for (r in listOf("help", "status", "inbox", "test")) {
            assertNotNull(ContactNames.validate(r), r)
        }
        assertNull(ContactNames.validate("mom"))
        assertNotNull(ContactNames.validate("mo m"))
        assertNotNull(ContactNames.validate("mom!"))
        assertNotNull(ContactNames.validate(""))
    }

    @Test fun `a body of exactly 160 characters is accepted`() {
        val body = "a".repeat(160)
        assertEquals(ParsedCommand.Send("mom", body), p("mom $body"))
    }

    @Test fun `a body over 160 characters is too long`() {
        assertEquals(ParsedCommand.TooLong, p("mom " + "a".repeat(161)))
    }

    @Test fun `extension characters cost two septets`() {
        assertTrue(Gsm7.fits("{".repeat(80)))
        assertFalse(Gsm7.fits("{".repeat(81)))
        assertEquals(160, Gsm7.septets("{".repeat(80)))
        assertEquals(ParsedCommand.TooLong, p("mom " + "{".repeat(81)))
    }

    @Test fun `characters outside GSM-7 are too long even when short`() {
        assertEquals(ParsedCommand.TooLong, p("mom on my way 😀"))
        assertEquals(ParsedCommand.TooLong, p("mom it’s me")) // curly apostrophe
        assertNull(Gsm7.septets("日本語"))
    }

    @Test fun `ordinary punctuation and accents are GSM-7`() {
        assertTrue(Gsm7.fits("Où est-on? 5:30pm, ok! (yes) @home £5 & more"))
    }
}
