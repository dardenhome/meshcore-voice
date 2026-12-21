package com.meshcore.voice.bridge

import com.meshcore.voice.gmail.ReplyAddress

/**
 * The bridge rules, with no Android, USB, or network code. Feed it channel text, inbound mail, and
 * a periodic [tick]. It talks out through [GmailClient] and [MeshPoster].
 *
 * Replies are posted under the radio's own node name. While the mesh is not ready (USB unplugged or
 * the channel not yet written) replies wait in a backlog and go out in order once [onChannelReady] runs.
 *
 * All public methods are synchronized, so the USB reader thread and the poll thread may both call in.
 */
class Bridge(
    private val clock: Clock,
    private val gmail: GmailClient,
    private val mesh: MeshPoster,
    val contacts: ContactTable,
    val inbox: Inbox,
    private val processed: ProcessedIds,
    private val deduper: ChannelDeduper = ChannelDeduper(),
    private val rate: RateLimiter = RateLimiter(),
    private val log: (String) -> Unit = {},
) {
    @Volatile var ownNodeName: String = ""
    @Volatile var heartbeatMs: Long = Limits.DEFAULT_HEARTBEAT_MS
    @Volatile var statusSource: () -> StatusInfo = { StatusInfo(false, false, false, null, null) }

    private class Pending(val contact: String, val body: String, val firstAtMs: Long) {
        var attempts = 0
        var nextAtMs = 0L
    }

    private data class Sent(val contact: String, val body: String, val atMs: Long)

    private val queue = ArrayDeque<Pending>()
    private val ownPosts = LinkedHashMap<String, Long>()
    private val recentSent = ArrayDeque<Sent>()
    private val lastSendAt = HashMap<String, Long>()
    private val bounceReportedFor = HashMap<String, Long>()
    private val backlog = ArrayDeque<String>()

    private var meshReady = false
    private var signedOut = false
    private var lastHeartbeatMs = 0L

    var lastInboundPostMs: Long? = null; private set
    var lastOutboundAcceptMs: Long? = null; private set
    var lastBounceMs: Long? = null; private set
    var lastBounceContact: String? = null; private set

    val queueDepth: Int @Synchronized get() = queue.size
    val gmailSignedOut: Boolean @Synchronized get() = signedOut

    // ------------------------------------------------------------------ mesh state

    /** The channel is written and the radio is listening. Flushes waiting replies, then announces. */
    @Synchronized
    fun onChannelReady() {
        meshReady = true
        flushBacklog()
        if (meshReady) {
            postText("bridge online")
            lastHeartbeatMs = clock.nowMs()
        }
    }

    /** USB dropped, or the preset or channel check failed. Replies wait until [onChannelReady]. */
    @Synchronized
    fun onMeshDown() {
        meshReady = false
    }

    // ------------------------------------------------------------------ channel input

    /** [fullText] is the whole channel line as the firmware delivered it: `Sender: body`. */
    @Synchronized
    fun onChannelText(fullText: String, timestampSec: Long) {
        val now = clock.nowMs()
        val split = fullText.indexOf(": ")
        if (split <= 0) return
        val sender = fullText.substring(0, split).trim()
        val body = fullText.substring(split + 2)

        if (ownNodeName.isNotEmpty() && sender == ownNodeName) return
        if (isOwnRecentPost(body, now)) return
        if (deduper.seenBefore("$sender|$timestampSec|$body", now)) {
            log("ignored duplicate from $sender")
            return
        }
        val ageMs = now - timestampSec * 1000
        if (ageMs > Limits.STALE_COMMAND_MS) {
            log("ignored stale command from $sender (${ageMs / 1000}s old)")
            return
        }
        if (-ageMs > Limits.FUTURE_SKEW_CAP_MS) {
            log("ignored command from $sender stamped too far ahead")
            return
        }
        handleCommand(sender, body, fullText.toByteArray(Charsets.UTF_8).size)
    }

    /**
     * [lineBytes] is the whole received line. The firmware silently cuts a channel line at
     * [Limits.MESH_LINE_CAP_BYTES]. A line that long may have lost the end of the message, and the
     * bridge cannot tell, so it refuses to turn it into a text rather than send half a message.
     */
    private fun handleCommand(sender: String, body: String, lineBytes: Int) {
        when (val cmd = CommandParser.parse(body, contacts.names().toSet())) {
            ParsedCommand.Help -> {
                val names = contacts.names().joinToString(" ").ifEmpty { "none" }
                postText("cmds: help status inbox test <name> | <name> <msg>. contacts: $names")
            }
            ParsedCommand.Status -> postText(statusText())
            ParsedCommand.Inbox -> postInbox()
            is ParsedCommand.Test -> {
                log("rx cmd sender=$sender cmd=test contact=${cmd.contact}")
                sendSms(cmd.contact, CommandParser.TEST_BODY)
            }
            is ParsedCommand.Send -> {
                if (lineBytes >= Limits.MESH_LINE_CAP_BYTES) {
                    log("refused line of $lineBytes bytes: may have been cut by the radio")
                    postText("too long")
                } else {
                    log("rx cmd sender=$sender cmd=send contact=${cmd.contact}")
                    sendSms(cmd.contact, cmd.body)
                }
            }
            ParsedCommand.Unknown -> postText("unknown")
            ParsedCommand.Empty -> postText("empty")
            ParsedCommand.TooLong -> postText("too long")
        }
    }

    // ------------------------------------------------------------------ outbound SMS

    private fun sendSms(contactName: String, body: String) {
        val contact = contacts.get(contactName)
        if (contact == null) {
            postText("unknown")
            return
        }
        val now = clock.nowMs()
        if (!rate.allows(contact.name, now)) {
            postText("limit")
            return
        }
        if (signedOut) {
            failAndQueue(contact.name, body, now)
            return
        }
        when (val r = gmail.send(contact.replyAddress, body)) {
            SendResult.Accepted -> {
                recordAccepted(contact.name, body, now)
                postText("sent ${contact.name}")
            }
            SendResult.AuthExpired -> {
                markSignedOut()
                failAndQueue(contact.name, body, now)
            }
            is SendResult.Failed -> {
                log("gmail send failed contact=${contact.logLabel()} reason=${r.reason}")
                failAndQueue(contact.name, body, now)
            }
        }
    }

    private fun failAndQueue(name: String, body: String, now: Long) {
        postText("failed $name")
        queue.addLast(Pending(name, body, now).also { it.nextAtMs = now + backoffMs(0) })
        while (queue.size > Limits.OUTBOUND_QUEUE_SIZE) {
            val dropped = queue.removeFirst()
            postText("gave up ${dropped.contact}")
        }
    }

    private fun recordAccepted(name: String, body: String, now: Long) {
        rate.record(name, now)
        lastSendAt[name] = now
        lastOutboundAcceptMs = now
        recentSent.addLast(Sent(name, body, now))
        while (recentSent.isNotEmpty() && now - recentSent.first().atMs > Limits.OUTBOUND_ECHO_WINDOW_MS) {
            recentSent.removeFirst()
        }
        log("gmail send ok contact=$name")
    }

    private fun backoffMs(attempts: Int): Long =
        listOf(5L, 15L, 30L, 60L, 120L)[attempts.coerceAtMost(4)] * 1000

    // ------------------------------------------------------------------ inbound mail

    @Synchronized
    fun onInboundMail(mail: InboundMail) {
        if (processed.contains(mail.id)) return
        processed.add(mail.id)

        val addr = ReplyAddress.parseFromHeader(mail.from)
        if (addr == null) {
            log("ignored mail that is not a Voice text")
            return
        }
        val contact = contacts.byPhone(addr.theirNumber)
        if (contact == null) {
            log("ignored text from unknown number …${addr.theirNumber.takeLast(4)}")
            return
        }
        if (contact.replyAddress != addr) {
            contacts.updateAddress(contact.name, addr)
            log("updated reply address contact=${contact.logLabel()}")
        }
        val body = mail.body.trim()
        if (body.isEmpty()) return
        val now = clock.nowMs()
        if (recentSent.any { it.contact == contact.name && it.body == body && now - it.atMs <= Limits.OUTBOUND_ECHO_WINDOW_MS }) {
            log("ignored echo of our own send contact=${contact.name}")
            return
        }
        inbox.add(InboxEntry(contact.name, body, now))
        lastInboundPostMs = now
        postText("${contact.name}: $body")
        log("post inbound contact=${contact.logLabel()}")
    }

    /**
     * A `mailer-daemon` bounce was seen. [contactName] is the contact it could be matched to, if any.
     * It is never posted to the mesh, except one `bounced <name>` shortly after a send to that contact.
     */
    @Synchronized
    fun onBounce(contactName: String?) {
        val now = clock.nowMs()
        lastBounceMs = now
        lastBounceContact = contactName
        if (contactName == null) return
        val sentAt = lastSendAt[contactName] ?: return
        if (now - sentAt <= Limits.BOUNCE_REPORT_WINDOW_MS && bounceReportedFor[contactName] != sentAt) {
            bounceReportedFor[contactName] = sentAt
            postText("bounced $contactName")
        }
    }

    /** Gmail refused our credentials. Stop sending and polling, and say so once. */
    @Synchronized
    fun onAuthExpired() = markSignedOut()

    @Synchronized
    fun onGmailSignedIn() {
        signedOut = false
        queue.forEach { it.nextAtMs = 0 }
    }

    private fun markSignedOut() {
        if (!signedOut) {
            signedOut = true
            postText("gmail signed out")
        }
    }

    // ------------------------------------------------------------------ periodic work

    /** Call about once a second. Retries queued sends, expires old ones, and posts the heartbeat. */
    @Synchronized
    fun tick() {
        val now = clock.nowMs()
        pruneOwnPosts(now)

        val it = queue.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (now - p.firstAtMs >= Limits.OUTBOUND_RETRY_WINDOW_MS) {
                it.remove()
                postText("gave up ${p.contact}")
            }
        }

        if (!signedOut) {
            for (p in queue.toList()) {
                if (now < p.nextAtMs) continue
                val contact = contacts.get(p.contact)
                if (contact == null) {
                    queue.remove(p)
                    continue
                }
                when (val r = gmail.send(contact.replyAddress, p.body)) {
                    SendResult.Accepted -> {
                        queue.remove(p)
                        recordAccepted(p.contact, p.body, now)
                        postText("sent ${p.contact}")
                    }
                    SendResult.AuthExpired -> {
                        markSignedOut()
                        break
                    }
                    is SendResult.Failed -> {
                        p.attempts++
                        p.nextAtMs = now + backoffMs(p.attempts)
                        log("retry failed contact=${contact.logLabel()} attempt=${p.attempts} reason=${r.reason}")
                    }
                }
            }
        }

        if (meshReady && heartbeatMs > 0 && now - lastHeartbeatMs >= heartbeatMs) {
            lastHeartbeatMs = now
            postText("bridge ok")
        }
    }

    // ------------------------------------------------------------------ replies

    private fun statusText(): String {
        val s = statusSource()
        val now = clock.nowMs()
        fun ago(ms: Long?) = if (ms == null) "never" else "${(now - ms) / 1000}s ago"
        val bounce = lastBounceMs?.let { "${lastBounceContact ?: "?"} ${(now - it) / 60_000}m ago" } ?: "none"
        return listOf(
            "usb ${if (s.usbConnected) "up" else "down"}",
            "chan ${if (s.channelConfigured) "ok" else "none"}",
            "gmail ${if (!s.gmailSignedIn || signedOut) "out" else "in"}",
            "poll ${ago(s.lastPollMs)}",
            "bounce $bounce",
            "queue ${queue.size}",
            "fw ${s.firmware ?: "?"}",
            "contacts ${contacts.size}",
        ).joinToString(", ")
    }

    private fun postInbox() {
        val entries = inbox.newest(Limits.INBOX_REPLY_COUNT)
        if (entries.isEmpty()) {
            postText("inbox empty")
            return
        }
        val cap = MeshLines.textCap(ownNodeName)
        postLines(entries.map { MeshLines.cutOne("${it.contact}: ${it.body}", cap) })
    }

    private fun postText(text: String) {
        postLines(MeshLines.split(text, MeshLines.textCap(ownNodeName)))
    }

    private fun postLines(lines: List<String>) {
        for (line in lines) {
            if (!meshReady) {
                enqueueBacklog(line)
                continue
            }
            try {
                mesh.post(line)
                ownPosts[line] = clock.nowMs()
            } catch (e: Exception) {
                log("mesh post failed: ${e.message}")
                meshReady = false
                enqueueBacklog(line)
            }
        }
    }

    private fun enqueueBacklog(line: String) {
        backlog.addLast(line)
        while (backlog.size > 50) backlog.removeFirst()
    }

    private fun flushBacklog() {
        while (backlog.isNotEmpty() && meshReady) {
            val line = backlog.first()
            try {
                mesh.post(line)
                ownPosts[line] = clock.nowMs()
                backlog.removeFirst()
            } catch (e: Exception) {
                log("mesh post failed: ${e.message}")
                meshReady = false
            }
        }
    }

    private fun isOwnRecentPost(body: String, now: Long): Boolean {
        pruneOwnPosts(now)
        return ownPosts.containsKey(body)
    }

    private fun pruneOwnPosts(now: Long) {
        val it = ownPosts.entries.iterator()
        while (it.hasNext()) if (now - it.next().value > Limits.OWN_POST_ECHO_WINDOW_MS) it.remove()
    }
}
