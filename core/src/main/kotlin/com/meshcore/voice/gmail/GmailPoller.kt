package com.meshcore.voice.gmail

import com.meshcore.voice.bridge.Bridge
import com.meshcore.voice.bridge.Clock
import com.meshcore.voice.bridge.InboundMail
import com.meshcore.voice.bridge.Limits
import com.meshcore.voice.bridge.ProcessedIds
import java.io.IOException

/** Gmail rejected our credentials (invalid_grant, or 401 after a token refresh). */
class GmailAuthException(message: String) : Exception(message)

/** Gmail asked us to slow down (HTTP 429, or 403 with a rate-limit reason). */
class GmailRateLimitException(message: String, val retryAfterMs: Long? = null) : Exception(message)

data class RawVoiceMail(val id: String, val fromHeader: String, val plainBody: String, val receivedAtMs: Long)

data class RawBounce(val id: String, val body: String, val receivedAtMs: Long)

/**
 * Read side of Gmail. The real implementation lives in :app. Both calls return recent messages;
 * the poller and the bridge remember which ids they have handled.
 */
interface GmailInbox {
    /** Recent mail from `@txt.voice.google.com`. Newest or oldest first, either is fine. */
    @Throws(Exception::class)
    fun fetchVoiceTexts(): List<RawVoiceMail>

    /** Recent `mailer-daemon` mail that mentions `txt.voice.google.com`. */
    @Throws(Exception::class)
    fun fetchBounces(): List<RawBounce>
}

/**
 * Pulls the SMS text out of the plain-text part of a Google Voice copy. The real shape, observed on
 * a live message, is a blank line, a bare `<https://voice.google.com>` link line, the message text,
 * then a footer that starts with `YOUR ACCOUNT <…> HELP CENTER`.
 */
object VoiceBodyExtractor {
    private val FOOTER_MARKERS = listOf(
        Regex("(?im)^\\s*YOUR ACCOUNT\\b"),
        Regex("(?im)^\\s*--\\s*$"),
        Regex("(?im)^\\s*To respond to this text message"),
        Regex("(?im)^\\s*Sent using Google Voice"),
    )
    private val LINK_ONLY_LINE = Regex("(?im)^\\s*<https?://voice\\.google\\.com[^>\\s]*>\\s*$")

    fun extract(plain: String): String {
        val text = plain.replace("\r\n", "\n")
        val cut = FOOTER_MARKERS.mapNotNull { it.find(text)?.range?.first }.minOrNull() ?: text.length
        return text.substring(0, cut).replace(LINK_ONLY_LINE, "").trim()
    }
}

/**
 * One poll cycle for the inbound side. Call [pollOnce] every [Limits.POLL_INTERVAL_MS]; it handles
 * its own back-off after a rate limit and tells the bridge when Gmail sign-in has failed.
 */
class GmailPoller(
    private val inbox: GmailInbox,
    private val bridge: Bridge,
    private val clock: Clock,
    private val seenBounces: ProcessedIds = ProcessedIds(),
    private val log: (String) -> Unit = {},
    private val verbose: Boolean = false,
) {
    @Volatile var lastSuccessMs: Long? = null; private set
    @Volatile var backoffUntilMs: Long = 0; private set
    @Volatile var currentDelayMs: Long = Limits.POLL_INTERVAL_MS; private set

    private var rateLimitStreak = 0

    /** Seconds left in a rate-limit back-off, for the status line. Zero when not backing off. */
    fun backoffRemainingMs(): Long = (backoffUntilMs - clock.nowMs()).coerceAtLeast(0)

    /** Returns true if Gmail was reached. Never throws. */
    fun pollOnce(): Boolean {
        val now = clock.nowMs()
        if (now < backoffUntilMs) return false
        if (bridge.gmailSignedOut) return false
        return try {
            val texts = inbox.fetchVoiceTexts()
            for (m in texts) {
                bridge.onInboundMail(InboundMail(m.id, m.fromHeader, VoiceBodyExtractor.extract(m.plainBody), m.receivedAtMs))
            }
            val bounces = inbox.fetchBounces()
            for (b in bounces) handleBounce(b)
            if (verbose || texts.isNotEmpty() || bounces.isNotEmpty() || lastSuccessMs == null) {
                log("gmail poll ok new_texts=${texts.size} new_bounces=${bounces.size}")
            }
            lastSuccessMs = clock.nowMs()
            rateLimitStreak = 0
            currentDelayMs = Limits.POLL_INTERVAL_MS
            true
        } catch (e: GmailAuthException) {
            log("gmail auth failed")
            bridge.onAuthExpired()
            false
        } catch (e: GmailRateLimitException) {
            rateLimitStreak++
            val wait = e.retryAfterMs ?: (Limits.POLL_INTERVAL_MS shl rateLimitStreak.coerceAtMost(5))
            currentDelayMs = wait.coerceAtMost(15 * 60_000L)
            backoffUntilMs = clock.nowMs() + currentDelayMs
            log("gmail rate limited, backing off ${currentDelayMs / 1000}s")
            false
        } catch (e: IOException) {
            log("gmail poll failed: ${e.message}")
            false
        } catch (e: Exception) {
            log("gmail poll error: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun handleBounce(b: RawBounce) {
        if (seenBounces.contains(b.id)) return
        seenBounces.add(b.id)
        val addr = BOUNCE_ADDRESS.find(b.body)?.value?.let { ReplyAddress.parse(it) }
        val contact = addr?.let { bridge.contacts.byPhone(it.theirNumber)?.name }
        bridge.onBounce(contact)
    }

    private companion object {
        val BOUNCE_ADDRESS = Regex("[0-9]{7,15}\\.[0-9]{7,15}\\.[A-Za-z0-9_-]{4,}@txt\\.voice\\.google\\.com", RegexOption.IGNORE_CASE)
    }
}
