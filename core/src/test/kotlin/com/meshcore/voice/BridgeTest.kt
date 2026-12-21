package com.meshcore.voice

import com.meshcore.voice.bridge.Bridge
import com.meshcore.voice.bridge.ChannelDeduper
import com.meshcore.voice.bridge.Clock
import com.meshcore.voice.bridge.Contact
import com.meshcore.voice.bridge.ContactTable
import com.meshcore.voice.bridge.GmailClient
import com.meshcore.voice.bridge.Inbox
import com.meshcore.voice.bridge.InboundMail
import com.meshcore.voice.bridge.Limits
import com.meshcore.voice.bridge.MeshPoster
import com.meshcore.voice.bridge.ProcessedIds
import com.meshcore.voice.bridge.RateLimiter
import com.meshcore.voice.bridge.SendResult
import com.meshcore.voice.bridge.StatusInfo
import com.meshcore.voice.gmail.ReplyAddress
import com.meshcore.voice.mesh.RadioException
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FakeClock(var ms: Long = 1_800_000_000_000L) : Clock {
    override fun nowMs() = ms
    fun advance(ms: Long) { this.ms += ms }
    fun advanceMin(m: Long) = advance(TimeUnit.MINUTES.toMillis(m))
    fun advanceSec(s: Long) = advance(TimeUnit.SECONDS.toMillis(s))
}

class FakeGmail : GmailClient {
    val sent = mutableListOf<Pair<ReplyAddress, String>>()
    var calls = 0
    private val script = ArrayDeque<SendResult>()
    var default: SendResult = SendResult.Accepted
    fun then(vararg r: SendResult) = script.addAll(r)
    override fun send(to: ReplyAddress, body: String): SendResult {
        calls++
        val r = script.removeFirstOrNull() ?: default
        if (r == SendResult.Accepted) sent += to to body
        return r
    }
}

class RecordingMesh : MeshPoster {
    val lines = mutableListOf<String>()
    var failing = false
    override fun post(line: String) {
        if (failing) throw RadioException("usb unplugged")
        lines += line
    }
    fun take(): List<String> = lines.toList().also { lines.clear() }
}

class BridgeTest {
    private val voiceAddr = "15550001111.15552223333.AbCdEf1234@txt.voice.google.com"
    private val momAddr = ReplyAddress.parse(voiceAddr)!!

    private lateinit var clock: FakeClock
    private lateinit var gmail: FakeGmail
    private lateinit var mesh: RecordingMesh
    private lateinit var contacts: ContactTable
    private lateinit var inbox: Inbox
    private lateinit var logs: MutableList<String>
    private lateinit var bridge: Bridge

    @BeforeTest fun setUp() {
        clock = FakeClock()
        gmail = FakeGmail()
        mesh = RecordingMesh()
        logs = mutableListOf()
        contacts = ContactTable(listOf(Contact("mom", "15552223333", momAddr)))
        inbox = Inbox()
        bridge = Bridge(clock, gmail, mesh, contacts, inbox, ProcessedIds(), ChannelDeduper(), RateLimiter(), log = { logs += it })
        bridge.ownNodeName = "bridge"
        bridge.statusSource = { StatusInfo(true, true, true, clock.nowMs() - 12_000, "v1.12.0") }
        bridge.onChannelReady()
        assertEquals(listOf("bridge online"), mesh.take())
    }

    /** Sends one command from [sender]. Moves the clock on a second so repeated commands are not duplicates. */
    private fun cmd(text: String, sender: String = "alice", ageSec: Long = 0) {
        clock.advanceSec(1)
        bridge.onChannelText("$sender: $text", clock.nowMs() / 1000 - ageSec)
    }

    private fun mail(id: String, from: String = voiceAddr, body: String) =
        InboundMail(id, "\"Mom\" <$from>", body, clock.nowMs())

    // ---------------------------------------------------------------- who may send

    @Test fun `help lists commands and contact names`() {
        cmd("help")
        val out = mesh.take().joinToString(" ")
        assertTrue("mom" in out && "status" in out && "inbox" in out, out)
    }

    @Test fun `any sender on the channel may give a command`() {
        cmd("help", sender = "carol")
        cmd("mom hello", sender = "someone-else")
        val out = mesh.take()
        assertEquals(2, out.size)
        assertTrue("contacts" in out[0])
        assertEquals("sent mom", out[1])
        assertEquals(1, gmail.calls)
    }

    @Test fun `own node name is ignored`() {
        cmd("mom hello", sender = "bridge")
        assertTrue(mesh.take().isEmpty())
        assertEquals(0, gmail.calls)
    }

    @Test fun `a line the app just posted is ignored when it comes back under another name`() {
        cmd("help")
        val posted = mesh.take().first()
        cmd(posted, sender = "oldname")
        assertTrue(mesh.take().isEmpty())
    }

    // ---------------------------------------------------------------- commands

    @Test fun `send replies sent only after gmail accepts, body is exact`() {
        cmd("mom need help at the gate")
        assertEquals(listOf("sent mom"), mesh.take())
        assertEquals(1, gmail.sent.size)
        assertEquals(momAddr, gmail.sent[0].first)
        assertEquals("need help at the gate", gmail.sent[0].second)
    }

    @Test fun `test sends the fixed body`() {
        cmd("test mom")
        assertEquals(listOf("sent mom"), mesh.take())
        assertEquals("mesh test", gmail.sent.single().second)
    }

    @Test fun `unknown empty and too long replies never send`() {
        cmd("bob hi")
        cmd("test bob")
        cmd("test")
        cmd("mom")
        cmd("mom " + "a".repeat(161))
        cmd("15552223333 hello")
        assertEquals(listOf("unknown", "unknown", "unknown", "empty", "too long", "unknown"), mesh.take())
        assertEquals(0, gmail.calls)
    }

    @Test fun `status reports the pieces`() {
        cmd("status")
        val out = mesh.take().joinToString(" ")
        for (piece in listOf("usb up", "chan ok", "gmail in", "poll 12s ago", "bounce none", "queue 0", "fw v1.12.0", "contacts 1")) {
            assertTrue(piece in out, "missing '$piece' in: $out")
        }
    }

    @Test fun `a line at the radio's 160-byte cap may have been cut and is refused, not sent as a partial text`() {
        // "alice: mom " is 11 bytes; pad the message so the whole received line is exactly 160 bytes
        val body = "a".repeat(160 - "alice: mom ".toByteArray().size)
        cmd("mom $body")
        assertEquals(listOf("too long"), mesh.take())
        assertEquals(0, gmail.calls)
    }

    @Test fun `a line just under the cap is sent normally`() {
        val body = "a".repeat(159 - "alice: mom ".toByteArray().size)
        cmd("mom $body")
        assertEquals(listOf("sent mom"), mesh.take())
        assertEquals(body, gmail.sent.single().second)
    }

    @Test fun `the cap counts bytes, not characters`() {
        // each é is 2 bytes in UTF-8 and one GSM-7 character: 75 characters, 160 bytes in all
        val body = "é".repeat(74) + "a"
        assertEquals(160, "alice: mom $body".toByteArray().size)
        cmd("mom $body")
        assertEquals(listOf("too long"), mesh.take())
    }

    // ---------------------------------------------------------------- failures and the retry queue

    @Test fun `failed is reported once, sent is never claimed on error`() {
        gmail.default = SendResult.Failed("network")
        cmd("mom hello")
        assertEquals(listOf("failed mom"), mesh.take())
        assertEquals(1, bridge.queueDepth)
        repeat(10) { clock.advanceSec(30); bridge.tick() }
        assertTrue(mesh.take().none { it.startsWith("sent") || it.startsWith("failed") })
    }

    @Test fun `a queued send that later succeeds reports sent once`() {
        gmail.then(SendResult.Failed("network"), SendResult.Failed("network"))
        cmd("mom hello")
        assertEquals(listOf("failed mom"), mesh.take())
        repeat(30) { clock.advanceSec(10); bridge.tick() }
        assertEquals(listOf("sent mom"), mesh.take())
        assertEquals(0, bridge.queueDepth)
        assertEquals(1, gmail.sent.size)
        assertEquals("hello", gmail.sent[0].second)
    }

    @Test fun `a send still failing after 15 minutes gives up once`() {
        gmail.default = SendResult.Failed("network")
        cmd("mom hello")
        mesh.take()
        repeat(100) { clock.advanceSec(15); bridge.tick() } // 25 minutes
        assertEquals(listOf("gave up mom"), mesh.take())
        assertEquals(0, bridge.queueDepth)
    }

    @Test fun `the 21st queued item drops the oldest with one report`() {
        gmail.default = SendResult.Failed("network")
        val big = ContactTable(List(21) { Contact("c$it", "1555000%04d".format(it), momAddr) })
        val b = Bridge(clock, gmail, mesh, big, Inbox(), ProcessedIds(), ChannelDeduper(), RateLimiter(100, 100))
        b.ownNodeName = "bridge"
        b.onChannelReady()
        mesh.take()
        for (i in 0 until 21) {
            clock.advanceSec(1)
            b.onChannelText("alice: c$i hi", clock.nowMs() / 1000)
        }
        val out = mesh.take()
        assertEquals(21, out.count { it.startsWith("failed") })
        assertEquals(listOf("gave up c0"), out.filter { it.startsWith("gave up") })
        assertEquals(20, b.queueDepth)
    }

    @Test fun `retry uses the current address if the token changed meanwhile`() {
        gmail.then(SendResult.Failed("network"))
        cmd("mom hello")
        val newAddr = ReplyAddress.parse("15550001111.15552223333.ZzZzZz9999@txt.voice.google.com")!!
        contacts.updateAddress("mom", newAddr)
        repeat(5) { clock.advanceSec(10); bridge.tick() }
        assertEquals(newAddr, gmail.sent.last().first)
    }

    // ---------------------------------------------------------------- rate limit

    @Test fun `eleventh send to one contact in an hour is limited and never reaches gmail`() {
        repeat(10) { cmd("mom hi $it") }
        assertEquals(10, mesh.take().count { it == "sent mom" })
        cmd("mom one too many")
        assertEquals(listOf("limit"), mesh.take())
        assertEquals(10, gmail.calls)
        clock.advanceMin(61)
        cmd("mom later")
        assertEquals(listOf("sent mom"), mesh.take())
    }

    @Test fun `thirty-first send overall is limited`() {
        val names = (1..4).map { "p$it" }
        val many = ContactTable(names.map { Contact(it, "1555000${it.last()}000", momAddr) })
        val b = Bridge(clock, gmail, mesh, many, Inbox(), ProcessedIds(), ChannelDeduper(), RateLimiter())
        b.ownNodeName = "bridge"
        b.onChannelReady()
        mesh.take()
        var n = 0
        for (round in 0 until 8) for (nm in names) {
            if (n == 31) break
            clock.advanceSec(1)
            b.onChannelText("alice: $nm hi", clock.nowMs() / 1000)
            n++
        }
        val out = mesh.take()
        assertEquals(30, out.count { it.startsWith("sent") })
        assertEquals(listOf("limit"), out.filter { it == "limit" })
        assertEquals(30, gmail.calls)
    }

    @Test fun `rate limits can be changed while running`() {
        val rl = RateLimiter(perContact = 2, total = 100)
        val b = Bridge(clock, gmail, mesh, contacts, Inbox(), ProcessedIds(), ChannelDeduper(), rl)
        b.ownNodeName = "bridge"
        b.onChannelReady()
        mesh.take()
        fun send(text: String) { clock.advanceSec(1); b.onChannelText("alice: $text", clock.nowMs() / 1000) }
        send("mom 1"); send("mom 2"); send("mom 3")
        assertEquals(listOf("sent mom", "sent mom", "limit"), mesh.take())
        rl.perContact = 4 // the operator raised it in Settings
        send("mom 4"); send("mom 5")
        assertEquals(listOf("sent mom", "sent mom"), mesh.take())
        send("mom 6")
        assertEquals(listOf("limit"), mesh.take())
        assertEquals(4, gmail.calls)
    }

    @Test fun `the total limit can be changed independently`() {
        val rl = RateLimiter(perContact = 100, total = 1)
        val b = Bridge(clock, gmail, mesh, contacts, Inbox(), ProcessedIds(), ChannelDeduper(), rl)
        b.ownNodeName = "bridge"
        b.onChannelReady()
        mesh.take()
        fun send(text: String) { clock.advanceSec(1); b.onChannelText("alice: $text", clock.nowMs() / 1000) }
        send("mom 1"); send("mom 2")
        assertEquals(listOf("sent mom", "limit"), mesh.take())
        rl.total = 5
        send("mom 3")
        assertEquals(listOf("sent mom"), mesh.take())
    }

    // ---------------------------------------------------------------- duplicates, stale, future

    @Test fun `the same flooded message delivered twice sends one sms`() {
        clock.advanceSec(1)
        val ts = clock.nowMs() / 1000
        bridge.onChannelText("alice: mom need help", ts)
        bridge.onChannelText("alice: mom need help", ts)
        assertEquals(listOf("sent mom"), mesh.take())
        assertEquals(1, gmail.calls)
    }

    @Test fun `a message older than ten minutes is ignored`() {
        cmd("mom come now", ageSec = 11 * 60)
        assertTrue(mesh.take().isEmpty())
        assertEquals(0, gmail.calls)
    }

    @Test fun `a message nine minutes old is still acted on`() {
        cmd("mom come now", ageSec = 9 * 60)
        assertEquals(listOf("sent mom"), mesh.take())
    }

    @Test fun `a message five minutes in the future is acted on`() {
        cmd("mom hi", ageSec = -5 * 60)
        assertEquals(listOf("sent mom"), mesh.take())
    }

    @Test fun `a message 25 hours in the future is ignored`() {
        cmd("mom hi", ageSec = -25 * 3600)
        assertTrue(mesh.take().isEmpty())
        assertEquals(0, gmail.calls)
    }

    // ---------------------------------------------------------------- inbound mail

    @Test fun `inbound text from a known phone posts name colon body and lands in the inbox`() {
        bridge.onInboundMail(mail("m1", body = "on my way"))
        assertEquals(listOf("mom: on my way"), mesh.take())
        assertEquals(listOf("on my way"), inbox.all().map { it.body })
    }

    @Test fun `the same gmail message is never posted twice`() {
        bridge.onInboundMail(mail("m1", body = "hi"))
        bridge.onInboundMail(mail("m1", body = "hi"))
        assertEquals(listOf("mom: hi"), mesh.take())
        assertEquals(1, inbox.size)
    }

    @Test fun `inbound for an unknown phone does not post and does not add a row`() {
        bridge.onInboundMail(mail("m1", from = "15550001111.15559998888.QqQqQq1234@txt.voice.google.com", body = "hello"))
        assertTrue(mesh.take().isEmpty())
        assertEquals(1, contacts.size)
        assertEquals(0, inbox.size)
    }

    @Test fun `mail that is not from voice is ignored`() {
        bridge.onInboundMail(InboundMail("m1", "Bank <alerts@example.com>", "your balance", clock.nowMs()))
        bridge.onInboundMail(InboundMail("m2", "x <15550001111.15552223333.AbCdEf1234@grandcentral.bounces.google.com>", "hi", clock.nowMs()))
        assertTrue(mesh.take().isEmpty())
    }

    @Test fun `a changed token updates the stored address for that phone`() {
        val fresh = "15550001111.15552223333.NewTokenZ99@txt.voice.google.com"
        bridge.onInboundMail(mail("m1", from = fresh, body = "hi"))
        assertEquals(fresh, contacts.get("mom")!!.replyAddress.full)
        assertEquals(listOf("mom: hi"), mesh.take())
    }

    @Test fun `an outbound echo of a body just sent is not posted inbound`() {
        cmd("mom need help")
        mesh.take()
        bridge.onInboundMail(mail("echo1", body = "need help"))
        assertTrue(mesh.take().isEmpty())
        assertEquals(0, inbox.size)
        // a genuinely different reply still comes through
        bridge.onInboundMail(mail("m2", body = "ok coming"))
        assertEquals(listOf("mom: ok coming"), mesh.take())
    }

    @Test fun `the same words much later are a real reply, not an echo`() {
        cmd("mom ok")
        mesh.take()
        clock.advanceMin(10)
        bridge.onInboundMail(mail("m1", body = "ok"))
        assertEquals(listOf("mom: ok"), mesh.take())
    }

    @Test fun `a long inbound text is split into several lines in order`() {
        val body = (1..80).joinToString(" ") { "w$it" }
        bridge.onInboundMail(mail("m1", body = body))
        val lines = mesh.take()
        assertTrue(lines.size in 2..Limits.MAX_REPLY_LINES, "${lines.size}")
        assertTrue(lines.all { it.toByteArray().size <= 160 - "bridge: ".length })
        assertTrue(lines.first().startsWith("mom: w1 "))
    }

    // ---------------------------------------------------------------- inbox

    @Test fun `inbox keeps 30 and drops the oldest`() {
        repeat(35) { bridge.onInboundMail(mail("m$it", body = "msg $it")) }
        assertEquals(30, inbox.size)
        assertEquals("msg 5", inbox.all().first().body)
        assertEquals("msg 34", inbox.all().last().body)
    }

    @Test fun `inbox command sends the newest five oldest first, one text per line`() {
        repeat(8) { bridge.onInboundMail(mail("m$it", body = "msg $it")) }
        mesh.take()
        cmd("inbox")
        assertEquals((3..7).map { "mom: msg $it" }, mesh.take())
    }

    @Test fun `inbox lines cut at a word boundary with an ellipsis`() {
        bridge.onInboundMail(mail("m1", body = (1..60).joinToString(" ") { "word$it" }))
        mesh.take()
        cmd("inbox")
        val line = mesh.take().single()
        assertTrue(line.endsWith("…"))
        assertTrue(line.toByteArray().size <= 160 - "bridge: ".length)
    }

    @Test fun `empty inbox says so`() {
        cmd("inbox")
        assertEquals(listOf("inbox empty"), mesh.take())
    }

    // ---------------------------------------------------------------- bounces

    @Test fun `a bounce soon after a send posts bounced once`() {
        cmd("mom hi")
        mesh.take()
        clock.advanceMin(2)
        bridge.onBounce("mom")
        bridge.onBounce("mom")
        assertEquals(listOf("bounced mom"), mesh.take())
        assertNotNull(bridge.lastBounceMs)
        assertEquals(0, inbox.size)
    }

    @Test fun `a bounce long after the send is recorded but not posted`() {
        cmd("mom hi")
        mesh.take()
        clock.advanceMin(30)
        bridge.onBounce("mom")
        assertTrue(mesh.take().isEmpty())
        assertNotNull(bridge.lastBounceMs)
    }

    @Test fun `status shows the last bounce`() {
        cmd("mom hi")
        bridge.onBounce("mom")
        mesh.take()
        cmd("status")
        assertTrue("bounce mom" in mesh.take().joinToString(" "))
    }

    // ---------------------------------------------------------------- gmail sign-in expiry

    @Test fun `auth expiry posts signed out once and stops all sends`() {
        gmail.then(SendResult.AuthExpired)
        cmd("mom hello")
        assertEquals(listOf("gmail signed out", "failed mom"), mesh.take())
        val callsAfter = gmail.calls
        cmd("mom again")
        repeat(10) { clock.advanceSec(30); bridge.tick() }
        assertEquals(callsAfter, gmail.calls, "no gmail calls while signed out")
        assertTrue(mesh.take().none { it == "gmail signed out" })
    }

    @Test fun `queued sends go out after signing back in`() {
        gmail.then(SendResult.AuthExpired)
        cmd("mom hello")
        mesh.take()
        clock.advanceSec(30)
        bridge.onGmailSignedIn()
        bridge.tick()
        assertEquals(listOf("sent mom"), mesh.take())
    }

    @Test fun `onAuthExpired from the poller posts once`() {
        bridge.onAuthExpired()
        bridge.onAuthExpired()
        assertEquals(listOf("gmail signed out"), mesh.take())
        assertTrue(bridge.gmailSignedOut)
    }

    // ---------------------------------------------------------------- heartbeat and mesh state

    @Test fun `heartbeat posts at the interval`() {
        clock.advance(Limits.DEFAULT_HEARTBEAT_MS - 1000)
        bridge.tick()
        assertTrue(mesh.take().isEmpty())
        clock.advanceSec(2)
        bridge.tick()
        assertEquals(listOf("bridge ok"), mesh.take())
        bridge.tick()
        assertTrue(mesh.take().isEmpty())
    }

    @Test fun `heartbeat interval zero turns it off`() {
        bridge.heartbeatMs = 0
        clock.advance(TimeUnit.DAYS.toMillis(2))
        bridge.tick()
        assertTrue(mesh.take().isEmpty())
    }

    @Test fun `nothing posts while the mesh is down and replies wait for the channel`() {
        bridge.onMeshDown()
        clock.advance(Limits.DEFAULT_HEARTBEAT_MS * 2)
        bridge.tick()
        assertTrue(mesh.take().isEmpty())
        bridge.onInboundMail(mail("m1", body = "hello"))
        assertTrue(mesh.take().isEmpty())
        bridge.onChannelReady()
        assertEquals(listOf("mom: hello", "bridge online"), mesh.take())
    }

    @Test fun `a failed radio write keeps the line for later`() {
        mesh.failing = true
        bridge.onInboundMail(mail("m1", body = "hello"))
        mesh.failing = false
        assertTrue(mesh.take().isEmpty())
        bridge.onChannelReady()
        assertEquals(listOf("mom: hello", "bridge online"), mesh.take())
    }

    // ---------------------------------------------------------------- secrets stay out of logs

    @Test fun `logs never contain the token or the full address`() {
        gmail.then(SendResult.Failed("network error"))
        cmd("mom hello")
        repeat(5) { clock.advanceSec(10); bridge.tick() }
        bridge.onInboundMail(mail("m1", from = "15550001111.15552223333.RotatedTok77@txt.voice.google.com", body = "reply"))
        bridge.onInboundMail(mail("m2", from = "15550001111.15559998888.OtherTok1234@txt.voice.google.com", body = "stranger"))
        cmd("mom ok", sender = "stranger")
        val all = logs.joinToString("\n")
        assertTrue(all.isNotEmpty())
        for (secret in listOf("AbCdEf1234", "RotatedTok77", "OtherTok1234", "txt.voice.google.com", "15552223333", "15559998888")) {
            assertFalse(secret in all, "log leaked $secret:\n$all")
        }
    }

    @Test fun `contact label shows only the last four digits`() {
        val label = contacts.get("mom")!!.logLabel()
        assertEquals("mom(…3333)", label)
    }
}
