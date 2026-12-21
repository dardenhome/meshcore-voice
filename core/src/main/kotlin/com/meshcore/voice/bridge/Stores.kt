package com.meshcore.voice.bridge

data class InboxEntry(val contact: String, val body: String, val atMs: Long)

/** The latest [capacity] inbound texts that were posted. Oldest first. */
class Inbox(
    initial: List<InboxEntry> = emptyList(),
    private val capacity: Int = Limits.INBOX_SIZE,
    private val onChange: (List<InboxEntry>) -> Unit = {},
) {
    private val entries = ArrayDeque(initial.takeLast(capacity))

    val size: Int get() = entries.size
    fun all(): List<InboxEntry> = entries.toList()
    fun newest(n: Int): List<InboxEntry> = entries.toList().takeLast(n)

    fun add(entry: InboxEntry) {
        entries.addLast(entry)
        while (entries.size > capacity) entries.removeFirst()
        onChange(all())
    }
}

/** Gmail message ids already handled, so a restart never posts a text twice. */
class ProcessedIds(
    initial: List<String> = emptyList(),
    private val capacity: Int = Limits.PROCESSED_ID_MEMORY,
    private val onChange: (List<String>) -> Unit = {},
) {
    private val ids = LinkedHashSet<String>(initial.takeLast(capacity))

    fun contains(id: String) = id in ids

    fun add(id: String) {
        ids.add(id)
        while (ids.size > capacity) ids.remove(ids.first())
        onChange(ids.toList())
    }
}

/** Drops repeats of the same channel message within a window. */
class ChannelDeduper(private val windowMs: Long = Limits.DEDUPE_WINDOW_MS) {
    private val seen = LinkedHashMap<String, Long>()

    /** True if [key] was seen inside the window. Records it either way. */
    fun seenBefore(key: String, nowMs: Long): Boolean {
        val it = seen.entries.iterator()
        while (it.hasNext()) if (nowMs - it.next().value > windowMs) it.remove() else break
        val dup = seen.containsKey(key)
        if (!dup) seen[key] = nowMs
        return dup
    }
}

/**
 * Counts accepted SMS sends in a rolling window, per contact and overall. The two limits can be
 * changed while running, for example when the operator saves new settings.
 */
class RateLimiter(
    perContact: Int = Limits.SMS_LIMIT_PER_CONTACT_PER_HOUR,
    total: Int = Limits.SMS_LIMIT_TOTAL_PER_HOUR,
    private val windowMs: Long = Limits.RATE_WINDOW_MS,
) {
    @Volatile var perContact: Int = perContact
    @Volatile var total: Int = total

    private val sends = ArrayDeque<Pair<String, Long>>()

    private fun prune(nowMs: Long) {
        while (sends.isNotEmpty() && nowMs - sends.first().second >= windowMs) sends.removeFirst()
    }

    @Synchronized
    fun allows(contact: String, nowMs: Long): Boolean {
        prune(nowMs)
        return sends.size < total && sends.count { it.first == contact } < perContact
    }

    @Synchronized
    fun record(contact: String, nowMs: Long) {
        prune(nowMs)
        sends += contact to nowMs
    }
}
