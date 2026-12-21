package com.meshcore.voice.bridge

/**
 * GSM 03.38 character set check. An SMS that is entirely GSM-7 fits 160 septets in one part.
 * Characters in the extension table cost two septets. Anything else forces UCS-2 and splits.
 */
object Gsm7 {
    private const val BASIC =
        "@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞ\u001BÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?" +
            "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà"

    private const val EXTENDED = "\u000C^{}\\[~]|€"

    /** Septet length, or null if the text contains a character GSM-7 cannot carry. */
    fun septets(text: String): Int? {
        var n = 0
        for (ch in text) {
            n += when {
                ch == '\u001B' -> return null // escape is not text
                BASIC.indexOf(ch) >= 0 -> 1
                EXTENDED.indexOf(ch) >= 0 -> 2
                else -> return null
            }
        }
        return n
    }

    fun fits(text: String, cap: Int = Limits.SMS_BODY_CAP): Boolean {
        val n = septets(text) ?: return false
        return n <= cap
    }
}
