package com.meshcore.voice.gmail

/**
 * A Google Voice SMS relay address: `<voice-number>.<their-number>.<token>@txt.voice.google.com`.
 *
 * The token is a secret. [toString] never shows it or the full address.
 */
class ReplyAddress private constructor(
    val voiceNumber: String,
    val theirNumber: String,
    val token: String,
) {
    val full: String get() = "$voiceNumber.$theirNumber.$token@$DOMAIN"

    override fun toString(): String = "ReplyAddress(phone=…${theirNumber.takeLast(4)})"
    override fun equals(other: Any?) = other is ReplyAddress && other.full == full
    override fun hashCode() = full.hashCode()

    companion object {
        const val DOMAIN = "txt.voice.google.com"
        const val BOUNCE_DOMAIN = "grandcentral.bounces.google.com"

        private val LOCAL = Regex("^(\\d{7,15})\\.(\\d{7,15})\\.([A-Za-z0-9_-]{4,})$")
        private val ANGLE = Regex("<([^<>]+)>")

        /** Parses a bare address. Returns null for anything that is not a sendable Voice address. */
        fun parse(address: String): ReplyAddress? {
            val a = address.trim()
            val at = a.lastIndexOf('@')
            if (at <= 0) return null
            val domain = a.substring(at + 1).lowercase()
            if (domain != DOMAIN) return null // also rejects grandcentral.bounces.google.com
            val m = LOCAL.matchEntire(a.substring(0, at)) ?: return null
            return ReplyAddress(m.groupValues[1], m.groupValues[2], m.groupValues[3])
        }

        /** Parses a `From:` header such as `"Mom" <1805….1360….tok@txt.voice.google.com>`. */
        fun parseFromHeader(header: String): ReplyAddress? {
            val inner = ANGLE.find(header)?.groupValues?.get(1) ?: header
            return parse(inner)
        }

        /** The name part of a `From:` header, without quotes or the ` (SMS)` Voice adds. Empty if none. */
        fun displayName(header: String): String =
            header.substringBefore('<', "").trim().trim('"').removeSuffix("(SMS)").trim().trim('"').trim()

        fun digitsOnly(s: String): String = s.filter { it.isDigit() }

        /** Compares two phone numbers by digits, ignoring a leading US country code. */
        fun samePhone(a: String, b: String): Boolean {
            fun norm(x: String): String {
                val d = digitsOnly(x)
                return if (d.length == 11 && d.startsWith("1")) d.substring(1) else d
            }
            val na = norm(a)
            val nb = norm(b)
            return na.isNotEmpty() && na == nb
        }
    }
}
