package com.meshcore.voice

import com.meshcore.voice.bridge.Bridge
import com.meshcore.voice.bridge.ChannelDeduper
import com.meshcore.voice.bridge.Contact
import com.meshcore.voice.bridge.ContactTable
import com.meshcore.voice.bridge.Inbox
import com.meshcore.voice.bridge.Limits
import com.meshcore.voice.bridge.ProcessedIds
import com.meshcore.voice.bridge.RateLimiter
import com.meshcore.voice.gmail.GmailAuthException
import com.meshcore.voice.gmail.GmailInbox
import com.meshcore.voice.gmail.GmailPoller
import com.meshcore.voice.gmail.GmailRateLimitException
import com.meshcore.voice.gmail.RawBounce
import com.meshcore.voice.gmail.RawVoiceMail
import com.meshcore.voice.gmail.ReplyAddress
import com.meshcore.voice.gmail.VoiceBodyExtractor
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeInbox : GmailInbox {
    var voice = mutableListOf<RawVoiceMail>()
    var bounces = mutableListOf<RawBounce>()
    var failure: Exception? = null
    var calls = 0
    override fun fetchVoiceTexts(): List<RawVoiceMail> { calls++; failure?.let { throw it }; return voice.toList() }
    override fun fetchBounces(): List<RawBounce> = bounces.toList()
}

class GmailPollerTest {
    private val addrStr = "15550001111.15552223333.AbCdEf1234@txt.voice.google.com"
    private val addr = ReplyAddress.parse(addrStr)!!
    private lateinit var clock: FakeClock
    private lateinit var inbox: FakeInbox
    private lateinit var mesh: RecordingMesh
    private lateinit var bridge: Bridge
    private lateinit var poller: GmailPoller

    @BeforeTest fun setUp() {
        clock = FakeClock()
        inbox = FakeInbox()
        mesh = RecordingMesh()
        bridge = Bridge(
            clock, FakeGmail(), mesh, ContactTable(listOf(Contact("mom", "15552223333", addr))), Inbox(),
            ProcessedIds(), ChannelDeduper(), RateLimiter(),
        )
        bridge.ownNodeName = "bridge"
        bridge.onChannelReady()
        mesh.take()
        poller = GmailPoller(inbox, bridge, clock)
    }

    private fun voice(id: String, body: String) = RawVoiceMail(id, "\"Mom\" <$addrStr>", body, clock.nowMs())

    @Test fun `a new text is posted, footer removed, and polling again does not repeat it`() {
        inbox.voice += voice("m1", "on my way\n\n--\nTo respond to this text message, reply to this email or visit Google Voice.\n")
        assertTrue(poller.pollOnce())
        assertTrue(poller.pollOnce())
        assertEquals(listOf("mom: on my way"), mesh.take())
        assertEquals(clock.nowMs(), poller.lastSuccessMs)
    }

    @Test fun `extractor handles the real Google Voice copy shape`() {
        val real = "\n<https://voice.google.com>\nneed help at the gate\nYOUR ACCOUNT <https://voice.google.com> HELP CENTER\n" +
            "<https://support.google.com/voice#topic=1> HELP FORUM\n<https://productforums.google.com/forum/#!forum/voice>\n" +
            "This email was sent to you because you indicated that you'd like to receive\nemail notifications for text messages.\n" +
            "Google LLC\n1600 Amphitheatre Pkwy\nMountain View CA 94043 USA\n"
        assertEquals("need help at the gate", VoiceBodyExtractor.extract(real))
    }

    @Test fun `a multi-line message keeps its lines and a link the sender typed`() {
        val real = "\n<https://voice.google.com>\nmeet at https://example.com/x\nsecond line\nYOUR ACCOUNT <https://voice.google.com> HELP CENTER\nfooter"
        assertEquals("meet at https://example.com/x\nsecond line", VoiceBodyExtractor.extract(real))
    }

    @Test fun `extractor keeps the whole text when there is no footer`() {
        assertEquals("hello there\nsecond line", VoiceBodyExtractor.extract("hello there\r\nsecond line\r\n"))
        assertEquals("hi", VoiceBodyExtractor.extract("hi\n-- \nSent using Google Voice"))
        assertEquals("", VoiceBodyExtractor.extract("\n--\nfooter"))
    }

    @Test fun `rate limit backs off, skips polls, and doubles while it continues`() {
        inbox.failure = GmailRateLimitException("slow down")
        assertFalse(poller.pollOnce())
        val first = poller.currentDelayMs
        assertTrue(first > Limits.POLL_INTERVAL_MS)
        val callsAfterFirst = inbox.calls
        clock.advance(first - 1000)
        assertFalse(poller.pollOnce())
        assertEquals(callsAfterFirst, inbox.calls, "must not call Gmail during back-off")
        assertTrue(poller.backoffRemainingMs() > 0)
        clock.advance(2000)
        assertFalse(poller.pollOnce())
        assertTrue(poller.currentDelayMs > first)
    }

    @Test fun `back-off clears after a good poll`() {
        inbox.failure = GmailRateLimitException("slow down", retryAfterMs = 30_000)
        poller.pollOnce()
        inbox.failure = null
        clock.advance(31_000)
        assertTrue(poller.pollOnce())
        assertEquals(Limits.POLL_INTERVAL_MS, poller.currentDelayMs)
        assertEquals(0, poller.backoffRemainingMs())
    }

    @Test fun `auth failure signs out once and stops calling gmail`() {
        inbox.failure = GmailAuthException("invalid_grant")
        assertFalse(poller.pollOnce())
        assertEquals(listOf("gmail signed out"), mesh.take())
        val calls = inbox.calls
        repeat(3) { clock.advanceSec(30); poller.pollOnce() }
        assertEquals(calls, inbox.calls)
        assertTrue(mesh.take().isEmpty())
    }

    @Test fun `a network error is survived and not reported on the mesh`() {
        inbox.failure = IOException("no route")
        assertFalse(poller.pollOnce())
        assertTrue(mesh.take().isEmpty())
        assertEquals(null, poller.lastSuccessMs)
        inbox.failure = null
        assertTrue(poller.pollOnce())
    }

    @Test fun `a bounce naming a contact is matched and reported once if recent`() {
        clock.advanceSec(1)
        bridge.onChannelText("alice: mom hi", clock.nowMs() / 1000)
        mesh.take()
        inbox.bounces += RawBounce("b1", "Delivery to $addrStr failed", clock.nowMs())
        poller.pollOnce()
        poller.pollOnce()
        assertEquals(listOf("bounced mom"), mesh.take())
    }

    @Test fun `a bounce that names no known address is recorded without a post`() {
        inbox.bounces += RawBounce("b1", "something failed", clock.nowMs())
        poller.pollOnce()
        assertTrue(mesh.take().isEmpty())
        assertTrue(bridge.lastBounceMs != null)
    }
}
