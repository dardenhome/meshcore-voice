package com.meshcore.voice

import com.meshcore.voice.bridge.Bridge
import com.meshcore.voice.bridge.ChannelDeduper
import com.meshcore.voice.bridge.Contact
import com.meshcore.voice.bridge.ContactTable
import com.meshcore.voice.bridge.Inbox
import com.meshcore.voice.bridge.MeshPosterHolder
import com.meshcore.voice.bridge.ProcessedIds
import com.meshcore.voice.bridge.RateLimiter
import com.meshcore.voice.gmail.ReplyAddress
import com.meshcore.voice.mesh.ChannelConfig
import com.meshcore.voice.mesh.LinkPhase
import com.meshcore.voice.mesh.RadioLink
import com.meshcore.voice.mesh.Transport
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RadioLinkTest {
    private val secret = ByteArray(16) { (it + 1).toByte() }
    private val cfg = ChannelConfig("mcv-test", secret)
    private val addr = ReplyAddress.parse("15550001111.15552223333.AbCdEf1234@txt.voice.google.com")!!

    private lateinit var clock: FakeClock
    private lateinit var gmail: FakeGmail
    private lateinit var bridge: Bridge
    private lateinit var holder: MeshPosterHolder
    private var link: RadioLink? = null
    private var channel: ChannelConfig? = cfg
    private var radios = ArrayDeque<SimRadio>()
    private var opened = 0

    @BeforeTest fun setUp() {
        clock = FakeClock()
        gmail = FakeGmail()
        holder = MeshPosterHolder()
        bridge = Bridge(
            clock, gmail, holder, ContactTable(listOf(Contact("mom", "15552223333", addr))), Inbox(),
            ProcessedIds(), ChannelDeduper(), RateLimiter(),
        )
    }

    @AfterTest fun tearDown() {
        link?.stop()
    }

    private fun makeLink(): RadioLink {
        val l = RadioLink(
            openTransport = { opened++; radios.removeFirstOrNull() as Transport? },
            bridge = bridge, channel = { channel }, clock = clock,
            retryDelaysMs = listOf(20), settleMs = 0, commandTimeoutMs = 2_000,
        )
        holder.target = l
        link = l
        return l
    }

    private fun waitUntil(ms: Long = 5_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }

    @Test fun `connect checks the preset, writes the channel in the first free slot, sets the clock, and announces`() {
        val radio = SimRadio().also { radios += it }
        val l = makeLink()
        assertTrue(l.connectOnce())
        assertEquals(LinkPhase.READY, l.state.phase)
        assertEquals(1, l.state.slot)
        assertEquals("v1.19.0-sim", l.state.firmware)
        assertEquals("mcv-test", radio.channels[1]?.first)
        assertTrue(secret.contentEquals(radio.channels[1]!!.second))
        assertEquals(clock.nowMs() / 1000, radio.timeSet)
        assertEquals("bridge", bridge.ownNodeName)
        assertEquals(listOf("bridge online"), radio.textsSent())
        assertEquals(listOf(1), radio.sent.map { it.first })
    }

    @Test fun `a wrong preset stops the bridge and says what is wrong, and writes nothing`() {
        val radio = SimRadio(freqMhz = 869.618, sf = 8).also { radios += it }
        val l = makeLink()
        assertFalse(l.connectOnce())
        assertEquals(LinkPhase.PRESET_MISMATCH, l.state.phase)
        val detail = l.state.detail!!
        assertTrue("frequency" in detail && "869.618" in detail && "spreading factor 8" in detail, detail)
        assertEquals(0, radio.setChannelCalls)
        assertTrue(radio.textsSent().isEmpty())
        assertNull(radio.timeSet)
    }

    @Test fun `the app never retunes, renames, or changes power`() {
        val radio = SimRadio().also { radios += it }
        makeLink().connectOnce()
        val mismatch = SimRadio(freqMhz = 900.0).also { radios += it }
        makeLink().connectOnce()
        for (r in listOf(radio, mismatch)) {
            assertTrue(r.commands.none { it == 0x0B || it == 0x08 || it == 0x0C }, "forbidden command in ${r.commands}")
        }
    }

    @Test fun `an existing slot with the same name and secret is reused without a write`() {
        val radio = SimRadio().also { it.channels[3] = "mcv-test" to secret; radios += it }
        val l = makeLink()
        assertTrue(l.connectOnce())
        assertEquals(3, l.state.slot)
        assertEquals(0, radio.setChannelCalls)
    }

    @Test fun `the same name with a different secret is overwritten in place`() {
        val radio = SimRadio().also { it.channels[2] = "mcv-test" to ByteArray(16) { 9 }; radios += it }
        val l = makeLink()
        assertTrue(l.connectOnce())
        assertEquals(2, l.state.slot)
        assertTrue(secret.contentEquals(radio.channels[2]!!.second))
    }

    @Test fun `public slot is never overwritten and a full radio is reported`() {
        val radio = SimRadio(maxChannels = 3).also {
            it.channels[1] = "a" to ByteArray(16); it.channels[2] = "b" to ByteArray(16); radios += it
        }
        val l = makeLink()
        assertFalse(l.connectOnce())
        assertEquals(LinkPhase.NO_CHANNEL_SLOT, l.state.phase)
        assertEquals("Public", radio.channels[0]!!.first)
        assertEquals(0, radio.setChannelCalls)
    }

    @Test fun `no channel configured does not even open the radio`() {
        channel = null
        radios += SimRadio()
        val l = makeLink()
        assertFalse(l.connectOnce())
        assertEquals(LinkPhase.CHANNEL_NOT_CONFIGURED, l.state.phase)
        assertEquals(0, opened)
    }

    @Test fun `no radio attached is reported`() {
        val l = makeLink()
        assertFalse(l.connectOnce())
        assertEquals(LinkPhase.NO_RADIO, l.state.phase)
    }

    @Test fun `a command heard on our channel is answered, and Public chatter is ignored`() {
        val radio = SimRadio().also { radios += it }
        val l = makeLink()
        l.connectOnce()
        radio.sent.clear()
        val ts = clock.nowMs() / 1000
        radio.hear(0, "alice: help", ts)            // wrong channel
        assertFalse(waitUntil(300) { radio.sent.isNotEmpty() })
        radio.hear(1, "alice: help", ts)            // our channel
        assertTrue(waitUntil { radio.sent.isNotEmpty() })
        assertTrue("mom" in radio.textsSent().joinToString(" "))
        assertTrue(radio.sent.all { it.first == 1 })
    }

    @Test fun `commands queued in the radio before connect are pulled and acted on`() {
        val radio = SimRadio().also { radios += it }
        radio.hear(1, "alice: mom hello", clock.nowMs() / 1000, notify = false)
        radio.hear(0, "someone: noise", clock.nowMs() / 1000, notify = false)
        val l = makeLink()
        assertTrue(l.connectOnce())
        assertTrue(waitUntil { "sent mom" in radio.textsSent() })
        assertEquals("hello", gmail.sent.single().second)
    }

    @Test fun `unplug, replug, and the next command still works`() {
        val first = SimRadio().also { radios += it }
        val second = SimRadio() // not available until the test "plugs it in"
        val l = makeLink()
        l.start()
        assertTrue(l.awaitReady(5_000))
        first.unplug()
        assertTrue(waitUntil { l.state.phase != LinkPhase.READY })
        assertEquals(LinkPhase.NO_RADIO, l.state.phase)

        // While nothing is plugged in, a reply waits in the bridge's backlog instead of being lost.
        bridge.onInboundMail(com.meshcore.voice.bridge.InboundMail("m1", "\"M\" <${addr.full}>", "hi from mom", clock.nowMs()))
        Thread.sleep(150) // several retry cycles with no radio
        assertFalse(l.state.ready)
        assertTrue(second.textsSent().isEmpty())

        radios += second // plug it back in
        assertTrue(l.awaitReady(5_000))
        assertTrue(waitUntil { "mom: hi from mom" in second.textsSent() })
        assertTrue("bridge online" in second.textsSent())

        second.hear(1, "alice: help", clock.nowMs() / 1000)
        assertTrue(waitUntil { second.textsSent().any { "contacts" in it } })
    }

    @Test fun `status info reflects the link`() {
        radios += SimRadio()
        val l = makeLink()
        assertFalse(l.statusInfo(true, null).usbConnected)
        l.connectOnce()
        val s = l.statusInfo(true, 5L)
        assertTrue(s.usbConnected && s.channelConfigured)
        assertNotNull(s.firmware)
    }

    @Test fun `posts in the same second get strictly increasing timestamps so identical replies are distinct packets`() {
        val radio = SimRadio().also { radios += it }
        val l = makeLink()
        l.connectOnce()
        radio.sentTimestamps.clear()
        repeat(5) { l.post("sent mom") }
        val ts = radio.sentTimestamps.toList()
        assertEquals(5, ts.size)
        assertTrue(ts.zipWithNext().all { (a, b) -> b > a }, "timestamps must increase: $ts")
        assertTrue(ts.first() >= clock.nowMs() / 1000)
    }
}
