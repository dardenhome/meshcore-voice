package com.meshcore.voice

import com.meshcore.voice.gmail.OutgoingMessage
import com.meshcore.voice.gmail.ReplyAddress
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OutgoingMessageTest {
    private val to = ReplyAddress.parse("15550001111.15552223333.AbCdEf1234@txt.voice.google.com")!!

    @Test fun `message is plain text to the stored address with only the sms body`() {
        val m = OutgoingMessage.rfc822(to, "me@example.com", "need help at the gate")
        val (head, body) = m.split("\r\n\r\n", limit = 2)
        assertEquals("need help at the gate", body)
        assertTrue("To: ${to.full}" in head)
        assertTrue("From: me@example.com" in head)
        assertTrue("Content-Type: text/plain; charset=UTF-8" in head)
        assertFalse("html" in m.lowercase())
        assertFalse("multipart" in m.lowercase())
        assertFalse("bounces" in m)
    }

    @Test fun `subject is empty`() {
        assertTrue(OutgoingMessage.rfc822(to, "me@example.com", "x").lines().any { it == "Subject: " })
    }

    @Test fun `gmail raw is url-safe base64 that decodes back to the message`() {
        val raw = OutgoingMessage.gmailRaw(to, "me@example.com", "hi + there / ok?")
        assertFalse('+' in raw || '/' in raw || '=' in raw)
        val back = String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)
        assertTrue(back.endsWith("\r\n\r\nhi + there / ok?"))
    }

    @Test fun `a body cannot add headers`() {
        val m = OutgoingMessage.rfc822(to, "me@example.com", "hi\nBcc: someone@example.com")
        val head = m.substringBefore("\r\n\r\n")
        assertFalse("Bcc" in head)
    }

    @Test fun `a sender address with a line break is refused`() {
        assertFailsWith<IllegalArgumentException> { OutgoingMessage.rfc822(to, "me@example.com\r\nBcc: x@y.z", "hi") }
    }
}
