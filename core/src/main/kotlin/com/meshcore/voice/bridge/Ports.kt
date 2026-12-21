package com.meshcore.voice.bridge

import com.meshcore.voice.gmail.ReplyAddress

interface Clock {
    fun nowMs(): Long
}

object SystemClock : Clock {
    override fun nowMs() = System.currentTimeMillis()
}

sealed interface SendResult {
    /** The Gmail API accepted the message. */
    data object Accepted : SendResult

    /** The send failed and may succeed later. */
    data class Failed(val reason: String) : SendResult

    /** Gmail rejected the credentials (invalid_grant, or 401 after a refresh). */
    data object AuthExpired : SendResult
}

interface GmailClient {
    /** Sends a plain-text message. Must not return [SendResult.Accepted] unless Gmail accepted it. */
    fun send(to: ReplyAddress, body: String): SendResult
}

/** One inbound Voice SMS copy, after the Gmail layer has extracted the text. */
data class InboundMail(
    val id: String,
    /** The raw `From:` header. */
    val from: String,
    /** The SMS text only, with any Voice footer already removed. */
    val body: String,
    val receivedAtMs: Long,
)

/**
 * Posts one line on the private channel under the radio's own node name.
 * Throws [com.meshcore.voice.mesh.RadioException] (or any exception) if the line was not handed to the radio.
 */
interface MeshPoster {
    fun post(line: String)
}

/** What the `status` command reports. The bridge fills in contact count and queue depth itself. */
data class StatusInfo(
    val usbConnected: Boolean,
    val channelConfigured: Boolean,
    val gmailSignedIn: Boolean,
    val lastPollMs: Long?,
    val firmware: String?,
)

/**
 * Lets the [Bridge] and the radio link refer to each other: build the bridge with this holder,
 * build the link with the bridge, then set [target] to the link.
 */
class MeshPosterHolder : MeshPoster {
    @Volatile var target: MeshPoster? = null

    override fun post(line: String) {
        (target ?: throw IllegalStateException("mesh poster not wired")).post(line)
    }
}
