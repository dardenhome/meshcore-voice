package com.meshcore.voice.gmail

import java.util.Base64

/** Builds the one kind of message this app sends: plain text, no subject, to a Voice SMS address. */
object OutgoingMessage {
    /**
     * An RFC 822 message. Header values never contain a line break, so a body cannot inject headers
     * and a stray newline in an address cannot add a recipient.
     */
    fun rfc822(to: ReplyAddress, fromEmail: String, body: String): String {
        require('\r' !in fromEmail && '\n' !in fromEmail && '<' !in fromEmail) { "bad sender address" }
        val text = body.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\r\n")
        return "To: ${to.full}\r\n" +
            "From: $fromEmail\r\n" +
            "Subject: \r\n" +
            "MIME-Version: 1.0\r\n" +
            "Content-Type: text/plain; charset=UTF-8\r\n" +
            "Content-Transfer-Encoding: 8bit\r\n" +
            "\r\n" + text
    }

    /** The `raw` field of the Gmail send API: base64url of the message, no padding required. */
    fun gmailRaw(to: ReplyAddress, fromEmail: String, body: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(rfc822(to, fromEmail, body).toByteArray(Charsets.UTF_8))
}
