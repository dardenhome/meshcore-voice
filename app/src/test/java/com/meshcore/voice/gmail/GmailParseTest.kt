package com.meshcore.voice.gmail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GmailParseTest {
    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())

    /** A made-up message in the shape of the Gmail API's `format=full` response, not a real Voice copy. */
    private fun message(plain: String, extraPart: String = "") = """
        {"id":"abc","internalDate":"1800000000000","snippet":"snip",
         "payload":{"mimeType":"multipart/alternative",
           "headers":[{"name":"From","value":"\"Mom\" <15550001111.15552223333.AbCdEf1234@txt.voice.google.com>"},
                      {"name":"Subject","value":"SMS from Mom"}],
           "parts":[{"mimeType":"text/plain","body":{"data":"${b64(plain)}"}}$extraPart]}}
    """.trimIndent()

    @Test fun `reads headers case-insensitively, the date, and the plain body`() {
        val m = GmailRestClient.parseMessage(message("on my way\n\n--\nTo respond to this text message, reply to this email or visit Google Voice."))
        assertEquals("\"Mom\" <15550001111.15552223333.AbCdEf1234@txt.voice.google.com>", m.header("from"))
        assertEquals(1800000000000L, m.internalDate)
        assertTrue(m.plainText().startsWith("on my way"))
        val from = ReplyAddress.parseFromHeader(m.header("From")!!)
        assertNotNull(from)
        assertEquals("15552223333", from!!.theirNumber)
    }

    @Test fun `plain text wins over html and extraction strips the footer`() {
        val html = ",{\"mimeType\":\"text/html\",\"body\":{\"data\":\"${b64("<div>ignored</div>")}\"}}"
        val m = GmailRestClient.parseMessage(message("see you soon\n-- \nSent using Google Voice", html))
        assertEquals("see you soon", VoiceBodyExtractor.extract(m.plainText()))
    }

    @Test fun `html only message falls back to stripped text`() {
        val json = """{"internalDate":"1","payload":{"mimeType":"text/html","headers":[],"body":{"data":"${b64("<p>hello&nbsp;there<br>line two</p>")}"}}}"""
        assertEquals("hello there\nline two", GmailRestClient.parseMessage(json).plainText().trim())
    }

    @Test fun `unicode survives the round trip`() {
        assertEquals("café ☕", GmailRestClient.parseMessage(message("café ☕")).plainText())
    }
}
