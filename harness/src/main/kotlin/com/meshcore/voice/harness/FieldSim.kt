package com.meshcore.voice.harness

import com.meshcore.voice.mesh.ChannelMessage
import com.meshcore.voice.mesh.CompanionClient
import com.meshcore.voice.mesh.Resp
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Acts as a field companion on the test channel: sends commands and checks what the bridge says back.
 * Exit status is non-zero on the first mismatch.
 */
class FieldSim(portPath: String?, private val bridgeName: String, private val timeoutMs: Long) {
    private val client: CompanionClient = Probe.connect(portPath)
    private val heard = LinkedBlockingQueue<ChannelMessage>()
    private var slot = -1
    private val myName get() = client.selfInfo!!.name

    private var passed = 0
    private var failed = 0

    init {
        val cfg = HarnessConfig.load()
        slot = (1 until client.deviceInfo!!.maxChannels).firstOrNull {
            val ch = client.getChannel(it)
            ch.name == cfg.channelName && ch.secret.contentEquals(cfg.channelSecret)
        } ?: error("test channel not on this radio; run: probe setup-test-channel --port <this radio>")
        client.onPush = { type, _ ->
            if (type == Resp.PUSH_MSG_WAITING) pull()
        }
        pull()
        heard.clear()
    }

    private fun pull() {
        runCatching { client.drainMessages { if (it.channelIndex == slot) heard.put(it) } }
    }

    private fun send(text: String, ts: Long = System.currentTimeMillis() / 1000) {
        client.sendChannelText(slot, ts, text)
    }

    /** Collects lines from the bridge until [count] arrive or [timeoutMs] passes. */
    private fun replies(count: Int, waitMs: Long = timeoutMs): List<String> {
        val out = mutableListOf<String>()
        val end = System.currentTimeMillis() + waitMs
        val prefix = "$bridgeName: "
        while (out.size < count && System.currentTimeMillis() < end) {
            val m = heard.poll(500, TimeUnit.MILLISECONDS) ?: continue
            if (m.text.startsWith(prefix)) out += m.text.removePrefix(prefix)
        }
        return out
    }

    private fun silence(ms: Long): List<String> = replies(Int.MAX_VALUE, ms)

    private fun check(name: String, ok: Boolean, detail: String) {
        if (ok) { passed++; println("  PASS  $name") } else { failed++; println("  FAIL  $name -> $detail") }
    }

    private fun expect(name: String, command: String, count: Int = 1, accept: (List<String>) -> Boolean) {
        heard.clear()
        send(command)
        val got = replies(count)
        check(name, got.size >= count && accept(got), "sent '$command', got $got")
    }

    fun runAll(): Int {
        try {
            println("field-sim '$myName' -> bridge '$bridgeName' on slot $slot")
            expect("help lists commands and contacts", "help") { it.joinToString(" ").let { s -> "mom" in s && "status" in s } }
            expect("status reports the pieces", "status") { it.joinToString(" ").let { s -> "usb up" in s && "chan ok" in s && "contacts 1" in s } }
            expect("unknown name", "bob hi") { it == listOf("unknown") }
            expect("a typed phone number is not a name", "15552223333 hi") { it == listOf("unknown") }
            expect("empty message", "mom") { it == listOf("empty") }
            // 81 braces are short on the mesh but cost 162 septets as an SMS.
            expect("too long for an SMS", "mom " + "{".repeat(81)) { it == listOf("too long") }
            // The sender's radio cuts this line at 160 bytes. The bridge must refuse it, not text half of it.
            expect("a line cut by the radio is refused", "mom " + "a".repeat(150)) { it == listOf("too long") }
            // The inbox may hold texts from earlier runs: either it is empty, or every line is `name: text`.
            // `inbox` answers with up to 5 lines. Read them all, so none leak into the next scenario's replies.
            heard.clear()
            send("inbox")
            val inbox = replies(Int.MAX_VALUE, 15_000)
            check(
                "inbox answers",
                inbox.isNotEmpty() && inbox.size <= 5 &&
                    (inbox == listOf("inbox empty") || inbox.all { l -> Regex("^[a-z0-9-]+: .+").matches(l) }),
                "got $inbox",
            )
            expect("test mom sends", "test mom") { it == listOf("sent mom") }
            expect("message to mom sends", "mom need help at the gate") { it == listOf("sent mom") }

            // The same flooded message arriving twice must send once. The repeat goes out after the first
            // reply: a radio cannot hear while it transmits, so back-to-back copies can swallow the reply.
            heard.clear()
            val ts = System.currentTimeMillis() / 1000
            send("mom dup check", ts)
            check("first copy sends", replies(1) == listOf("sent mom"), "no 'sent mom' for the first copy")
            send("mom dup check", ts)
            val dup = silence(12_000)
            check("second copy of the same message is ignored", dup.isEmpty(), "got $dup")
        } finally {
            client.close()
        }
        println("\n$passed passed, $failed failed")
        return if (failed == 0) 0 else 1
    }
}
