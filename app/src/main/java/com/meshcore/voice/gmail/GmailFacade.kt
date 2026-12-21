package com.meshcore.voice.gmail

import com.meshcore.voice.BuildConfig
import com.meshcore.voice.bridge.GmailClient
import com.meshcore.voice.bridge.SendResult
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/** The real Gmail implementation. Added with the sign-in work. */
interface RealGmail {
    fun send(to: ReplyAddress, body: String): SendResult
    fun fetchVoiceTexts(): List<RawVoiceMail>
    fun fetchBounces(): List<RawBounce>
}

/**
 * The one Gmail object the bridge uses. In a debug build it can be switched to a fake, so the whole
 * pipeline can be tested without texting anyone. A release build is always [Mode.REAL].
 */
class GmailFacade : GmailClient, GmailInbox {
    enum class Mode { REAL, FAKE_ACCEPT, FAKE_FAIL, FAKE_INVALID_GRANT }

    @Volatile var real: RealGmail? = null
    @Volatile var mode: Mode = if (BuildConfig.DEBUG) Mode.FAKE_ACCEPT else Mode.REAL
        set(value) {
            // A release build can never leave real mode.
            field = if (BuildConfig.DEBUG) value else Mode.REAL
        }

    private val injected = ConcurrentLinkedQueue<RawVoiceMail>()
    private val seq = AtomicLong()

    /** Debug only: queue a fake inbound Voice copy for the next poll. */
    fun inject(fromHeader: String, body: String, nowMs: Long): String {
        check(BuildConfig.DEBUG) { "mail injection is a debug-build feature" }
        val id = "inj-$nowMs-${seq.incrementAndGet()}" // unique across restarts: handled ids are remembered
        injected += RawVoiceMail(id, fromHeader, body, nowMs)
        return id
    }

    /** Debug only. */
    fun describeLatestVoiceMasked(): String {
        check(BuildConfig.DEBUG) { "debug build only" }
        val r = real as? GmailRestClient ?: return "not signed in"
        return r.describeLatestVoiceMasked()
    }

    override fun send(to: ReplyAddress, body: String): SendResult = when (mode) {
        Mode.FAKE_ACCEPT -> SendResult.Accepted
        Mode.FAKE_FAIL -> SendResult.Failed("simulated failure")
        Mode.FAKE_INVALID_GRANT -> SendResult.AuthExpired
        Mode.REAL -> real?.send(to, body) ?: SendResult.AuthExpired
    }

    override fun fetchVoiceTexts(): List<RawVoiceMail> {
        val out = mutableListOf<RawVoiceMail>()
        while (true) out += injected.poll() ?: break
        return when (mode) {
            Mode.REAL -> out + (real?.fetchVoiceTexts() ?: throw GmailAuthException("not signed in"))
            Mode.FAKE_INVALID_GRANT -> throw GmailAuthException("simulated invalid_grant")
            else -> out
        }
    }

    override fun fetchBounces(): List<RawBounce> =
        if (mode == Mode.REAL) real?.fetchBounces() ?: emptyList() else emptyList()
}
