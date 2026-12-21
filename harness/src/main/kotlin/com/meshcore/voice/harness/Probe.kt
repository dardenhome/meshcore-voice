package com.meshcore.voice.harness

import com.meshcore.voice.mesh.CompanionClient
import com.meshcore.voice.mesh.Preset
import com.meshcore.voice.mesh.Resp

/** Talks to one radio and prints what it says. Never prints a channel secret. */
object Probe {
    fun connect(portPath: String?): CompanionClient {
        val path = portPath ?: JvmSerialTransport.candidates().singleOrNull()
            ?: error("pass --port; found: ${JvmSerialTransport.candidates()}")
        val client = CompanionClient(JvmSerialTransport(path), log = { System.err.println("  [client] $it") })
        client.open()
        // Some boards reset when the port opens. Give the firmware a moment before the first command.
        Thread.sleep(1500)
        client.connect()
        println("port:      $path")
        return client
    }

    fun info(portPath: String?) {
        val c = connect(portPath)
        try {
            val s = c.selfInfo!!
            val d = c.deviceInfo!!
            println("node name: ${s.name}")
            println("firmware:  ${d.version.ifEmpty { "?" }} (build ${d.firmwareBuild.ifEmpty { "?" }}, protocol code ${d.firmwareVersionCode})")
            println("model:     ${d.model.ifEmpty { "?" }}")
            println("channels:  ${d.maxChannels} slots")
            println("radio:     ${s.frequencyMhz} MHz, BW ${s.bandwidthKhz} kHz, SF${s.spreadingFactor}, CR${s.codingRate}, tx ${s.txPower} dBm")
            val bad = Preset.mismatches(s)
            println(if (bad.isEmpty()) "preset:    MATCH" else "preset:    MISMATCH\n  - " + bad.joinToString("\n  - "))
            println("channel slots (names only):")
            for (i in 0 until d.maxChannels) {
                val ch = runCatching { c.getChannel(i) }.getOrNull()
                println("  [$i] ${ch?.name?.ifEmpty { "(empty)" } ?: "?"}")
            }
        } finally {
            c.close()
        }
    }

    fun listen(portPath: String?, channel: Int, seconds: Int) {
        val c = connect(portPath)
        try {
            c.onPush = { type, _ ->
                if (type == Resp.PUSH_MSG_WAITING) {
                    runCatching { c.drainMessages { println("rx ch${it.channelIndex} path=${it.pathLen} ts=${it.timestampSec}: ${it.text}") } }
                        .onFailure { System.err.println("drain failed: ${it.message}") }
                }
            }
            c.drainMessages { println("rx (queued) ch${it.channelIndex} ts=${it.timestampSec}: ${it.text}") }
            println("listening on channel $channel for ${seconds}s…")
            Thread.sleep(seconds * 1000L)
        } finally {
            c.close()
        }
    }

    /** Debug aid: optionally write raw bytes, then print everything received as hex and text. */
    fun raw(portPath: String?, sendHex: String?, seconds: Int, dtr: Boolean?) {
        val path = portPath ?: JvmSerialTransport.candidates().singleOrNull() ?: error("pass --port")
        val t = JvmSerialTransport(path)
        val start = System.currentTimeMillis()
        t.open(object : com.meshcore.voice.mesh.TransportListener {
            override fun onBytes(bytes: ByteArray) {
                val hex = bytes.joinToString(" ") { "%02x".format(it) }
                val txt = String(bytes, Charsets.ISO_8859_1).map { if (it in ' '..'~') it else '.' }.joinToString("")
                println("+${System.currentTimeMillis() - start}ms rx ${bytes.size}B: $hex | $txt")
            }
            override fun onClosed(cause: Throwable?) = println("closed: ${cause?.message}")
        })
        if (dtr != null) t.setDtr(dtr)
        println("opened $path")
        Thread.sleep(1500)
        if (sendHex != null) {
            val bytes = sendHex.split(" ", ",").filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()
            println("tx ${bytes.size}B: ${bytes.joinToString(" ") { "%02x".format(it) }}")
            t.write(bytes)
        }
        Thread.sleep(seconds * 1000L)
        t.close()
    }

    /** Writes the throwaway test channel into [slot], sets the clock, and optionally sends one line. */
    fun setupTestChannel(portPath: String?, slot: Int, sendText: String?) {
        val cfg = HarnessConfig.load()
        val c = connect(portPath)
        try {
            val d = c.deviceInfo!!
            require(slot in 1 until d.maxChannels) { "slot must be 1..${d.maxChannels - 1} (slot 0 is Public)" }
            val existing = c.getChannel(slot)
            if (existing.name.isNotEmpty() && existing.name != cfg.channelName) {
                error("slot $slot already holds '${existing.name}'. Refusing to overwrite; pick another --slot.")
            }
            val now = System.currentTimeMillis() / 1000
            c.setDeviceTime(now)
            println("clock:     set to $now")
            c.setChannel(slot, cfg.channelName, cfg.channelSecret)
            val back = c.getChannel(slot)
            val ok = back.name == cfg.channelName && back.secret.contentEquals(cfg.channelSecret)
            println("channel:   slot $slot '${back.name}' ${if (ok) "written and read back OK" else "READ-BACK MISMATCH"}")
            if (sendText != null) {
                c.sendChannelText(slot, now, sendText)
                println("sent:      '$sendText' on slot $slot (radio accepted it)")
            }
        } finally {
            c.close()
        }
    }

    /** Dev tool: put the radio on the preset, and optionally rename it. */
    fun configure(portPath: String?, name: String?) {
        val c = connect(portPath)
        try {
            val before = c.selfInfo!!
            println("before:    ${before.name}, ${before.frequencyMhz} MHz, BW ${before.bandwidthKhz}, SF${before.spreadingFactor}, CR${before.codingRate}")
            if (Preset.mismatches(before).isNotEmpty()) {
                RadioConfig.applyPreset(c)
            }
            if (name != null && name != before.name) RadioConfig.rename(c, name)
            val after = RadioConfig.readSelfInfo(c)
            println("after:     ${after.name}, ${after.frequencyMhz} MHz, BW ${after.bandwidthKhz}, SF${after.spreadingFactor}, CR${after.codingRate}")
            val bad = Preset.mismatches(after)
            println(if (bad.isEmpty()) "preset:    MATCH" else "preset:    STILL MISMATCHED\n  - " + bad.joinToString("\n  - "))
            if (name != null) println(if (after.name == name) "name:      $name" else "name:      NOT APPLIED (reads '${after.name}')")
        } finally {
            c.close()
        }
    }

    /**
     * Two radios on the Mac. [senderPort] transmits on the test channel, [receiverPort] listens.
     * Proves receiving, and measures how long a line can be before the firmware cuts or refuses it.
     */
    fun pairTest(senderPort: String, receiverPort: String, slot: Int, lowPowerDbm: Int?) {
        val rx = connect(receiverPort)
        val tx = connect(senderPort)
        val rxPower = rx.selfInfo!!.txPower
        val txPower = tx.selfInfo!!.txPower
        if (lowPowerDbm != null) {
            RadioConfig.setTxPower(rx, lowPowerDbm)
            RadioConfig.setTxPower(tx, lowPowerDbm)
            println("tx power:  both radios set to $lowPowerDbm dBm for this test (will restore $rxPower / $txPower)")
        }
        val inbox = java.util.concurrent.LinkedBlockingQueue<com.meshcore.voice.mesh.ChannelMessage>()
        try {
            rx.onPush = { type, frame ->
                println("  [rx push 0x${type.toString(16)} ${frame.size}B]")
                if (type == Resp.PUSH_MSG_WAITING) {
                    runCatching { rx.drainMessages { inbox.put(it) } }.onFailure { System.err.println("drain failed: ${it.message}") }
                }
            }
            rx.drainMessages { println("  (discarded queued message: ${it.text})") } // clear anything queued before the test
            val senderName = tx.selfInfo!!.name
            val prefix = "$senderName: ".toByteArray().size
            println("sender '$senderName' (prefix $prefix bytes) -> receiver '${rx.selfInfo!!.name}', slot $slot")

            fun roundTrip(text: String, waitMs: Long = 20_000): com.meshcore.voice.mesh.ChannelMessage? {
                inbox.clear()
                tx.sendChannelText(slot, System.currentTimeMillis() / 1000, text)
                val deadline = System.currentTimeMillis() + waitMs
                while (System.currentTimeMillis() < deadline) {
                    inbox.poll(2, java.util.concurrent.TimeUnit.SECONDS)?.let { return it }
                    // The push may not arrive. Ask directly.
                    runCatching { rx.drainMessages { inbox.put(it) } }
                    inbox.poll()?.let { return it }
                }
                return null
            }

            val hello = roundTrip("pair test ${System.currentTimeMillis() % 100000}")
            if (hello == null) {
                println("RECEIVE:   FAILED, nothing arrived within 20s")
                return
            }
            println("RECEIVE:   ok  path=${hello.pathLen} ts=${hello.timestampSec} text='${hello.text}'")

            println("line cap (sender name + ': ' + text, in bytes):")
            for (total in listOf(120, 133, 140, 150, 155, 159, 160, 161, 165)) {
                val text = "x".repeat(total - prefix)
                val sent = runCatching { roundTrip(text, 15_000) }
                val got = sent.getOrNull()
                val result = when {
                    sent.isFailure -> "radio refused the send: ${sent.exceptionOrNull()?.message}"
                    got == null -> "sent, nothing received"
                    got.text.toByteArray().size == total -> "received whole"
                    else -> "received CUT to ${got.text.toByteArray().size} bytes"
                }
                println("  $total bytes: $result")
                Thread.sleep(1500)
            }
        } finally {
            if (lowPowerDbm != null) {
                runCatching { RadioConfig.setTxPower(rx, rxPower) }.onFailure { println("WARNING: could not restore receiver tx power to $rxPower dBm") }
                runCatching { RadioConfig.setTxPower(tx, txPower) }.onFailure { println("WARNING: could not restore sender tx power to $txPower dBm") }
                println("tx power:  restored to $rxPower / $txPower dBm")
            }
            tx.close()
            rx.close()
        }
    }

    /** Sends one line on the test channel as this radio, then prints what comes back for [waitSec] seconds. */
    fun say(portPath: String?, text: String, waitSec: Int) {
        val cfg = HarnessConfig.load()
        val c = connect(portPath)
        try {
            val slot = (1 until c.deviceInfo!!.maxChannels).firstOrNull {
                val ch = c.getChannel(it)
                ch.name == cfg.channelName && ch.secret.contentEquals(cfg.channelSecret)
            } ?: error("test channel not on this radio; run: probe setup-test-channel")
            val heard = java.util.concurrent.LinkedBlockingQueue<String>()
            c.onPush = { type, _ ->
                if (type == Resp.PUSH_MSG_WAITING) runCatching { c.drainMessages { if (it.channelIndex == slot) heard.put(it.text) } }
            }
            c.drainMessages { } // drop anything queued earlier
            c.sendChannelText(slot, System.currentTimeMillis() / 1000, text)
            println("sent:      '$text'")
            val end = System.currentTimeMillis() + waitSec * 1000L
            while (System.currentTimeMillis() < end) heard.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS)?.let { println("heard:     $it") }
        } finally {
            c.close()
        }
    }
}
