package com.meshcore.voice.bridge

sealed interface ParsedCommand {
    data object Help : ParsedCommand
    data object Status : ParsedCommand
    data object Inbox : ParsedCommand

    /** `test <name>` for a known contact. The SMS body is [TEST_BODY]. */
    data class Test(val contact: String) : ParsedCommand

    /** `<name> <message>` for a known contact, message already trimmed and within the SMS cap. */
    data class Send(val contact: String, val body: String) : ParsedCommand

    /** Reply `unknown`. Never sends. */
    data object Unknown : ParsedCommand

    /** Known name, empty message. Reply `empty`. */
    data object Empty : ParsedCommand

    /** Message over 160 GSM-7 characters or not GSM-7. Reply `too long`. */
    data object TooLong : ParsedCommand
}

object CommandParser {
    const val TEST_BODY = "mesh test"

    /**
     * [body] is the channel text after the sender's `Name: ` prefix. [contacts] are the known names,
     * already lowercase.
     */
    fun parse(body: String, contacts: Set<String>): ParsedCommand {
        val line = body.trim()
        if (line.isEmpty()) return ParsedCommand.Unknown
        val firstEnd = line.indexOfFirst { it.isWhitespace() }
        val first = (if (firstEnd < 0) line else line.substring(0, firstEnd)).lowercase()
        val rest = if (firstEnd < 0) "" else line.substring(firstEnd).trim()

        return when (first) {
            "help" -> ParsedCommand.Help
            "status" -> ParsedCommand.Status
            "inbox" -> ParsedCommand.Inbox
            "test" -> {
                val name = rest.substringBefore(' ').lowercase()
                if (name.isNotEmpty() && name in contacts) ParsedCommand.Test(name) else ParsedCommand.Unknown
            }
            else -> {
                if (first !in contacts) return ParsedCommand.Unknown
                when {
                    rest.isEmpty() -> ParsedCommand.Empty
                    !Gsm7.fits(rest) -> ParsedCommand.TooLong
                    else -> ParsedCommand.Send(first, rest)
                }
            }
        }
    }
}
