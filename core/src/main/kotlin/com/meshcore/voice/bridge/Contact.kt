package com.meshcore.voice.bridge

import com.meshcore.voice.gmail.ReplyAddress

data class Contact(
    val name: String,
    val phone: String,
    val replyAddress: ReplyAddress,
    val lastVerifiedAt: Long? = null,
) {
    /** Safe for logs: name and last four digits only. */
    fun logLabel(): String = "$name(…${phone.takeLast(4)})"
}

object ContactNames {
    val RESERVED = setOf("help", "status", "inbox", "test")
    private val VALID = Regex("^[a-z0-9-]+$")

    fun normalize(name: String): String = name.trim().lowercase()

    /** Returns an error message, or null if the (normalized) name is usable. */
    fun validate(name: String): String? = when {
        name.isEmpty() -> "name is empty"
        !VALID.matches(name) -> "use letters, digits and hyphens only"
        name in RESERVED -> "'$name' is reserved"
        else -> null
    }
}

/** The set of people the mesh may text. Mutations call [onChange] so a store can persist them. */
class ContactTable(
    initial: List<Contact> = emptyList(),
    private val onChange: (List<Contact>) -> Unit = {},
) {
    private val rows = LinkedHashMap<String, Contact>().also { m -> initial.forEach { m[it.name] = it } }

    val size: Int get() = rows.size
    fun all(): List<Contact> = rows.values.toList()
    fun names(): List<String> = rows.keys.toList()
    fun get(name: String): Contact? = rows[ContactNames.normalize(name)]
    fun byPhone(phone: String): Contact? = rows.values.firstOrNull { ReplyAddress.samePhone(it.phone, phone) }

    /** Adds or replaces a row. Throws on an invalid or reserved name. */
    fun put(contact: Contact) {
        val name = ContactNames.normalize(contact.name)
        ContactNames.validate(name)?.let { throw IllegalArgumentException(it) }
        rows[name] = contact.copy(name = name)
        onChange(all())
    }

    fun remove(name: String): Boolean {
        val removed = rows.remove(ContactNames.normalize(name)) != null
        if (removed) onChange(all())
        return removed
    }

    fun updateAddress(name: String, address: ReplyAddress) {
        val c = get(name) ?: return
        rows[c.name] = c.copy(replyAddress = address)
        onChange(all())
    }
}
