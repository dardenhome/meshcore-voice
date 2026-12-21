package com.meshcore.voice.bridge

/** Fits text into mesh lines measured in UTF-8 bytes. */
object MeshLines {
    const val ELLIPSIS = "…"

    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8).size

    /** The room left for text once the firmware adds `<node name>: `. */
    fun textCap(ownNodeName: String, lineCap: Int = Limits.MESH_LINE_CAP_BYTES): Int =
        lineCap - bytes(ownNodeName) - 2

    /** Longest prefix of [s] that fits in [cap] bytes, never splitting a character. */
    private fun hardCut(s: String, cap: Int): String {
        var used = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val n = bytes(String(Character.toChars(cp)))
            if (used + n > cap) break
            used += n
            i += Character.charCount(cp)
        }
        return s.substring(0, i)
    }

    /**
     * Splits [text] into lines of at most [cap] bytes, breaking at spaces. At most [maxLines] lines;
     * if text remains, the last line ends with an ellipsis.
     */
    fun split(text: String, cap: Int, maxLines: Int = Limits.MAX_REPLY_LINES): List<String> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()
        var cur = ""
        val queue = ArrayDeque(words)
        while (queue.isNotEmpty()) {
            val w = queue.removeFirst()
            val candidate = if (cur.isEmpty()) w else "$cur $w"
            when {
                bytes(candidate) <= cap -> cur = candidate
                cur.isNotEmpty() -> {
                    lines += cur
                    cur = ""
                    queue.addFirst(w)
                }
                else -> { // one word longer than a line
                    val head = hardCut(w, cap)
                    lines += head
                    queue.addFirst(w.substring(head.length))
                }
            }
        }
        if (cur.isNotEmpty()) lines += cur
        if (lines.size <= maxLines) return lines
        val kept = lines.take(maxLines).toMutableList()
        kept[maxLines - 1] = cutOne(kept[maxLines - 1] + " " + lines[maxLines], cap)
        return kept
    }

    /** One line. If [text] does not fit, cut at a word boundary and end with an ellipsis. */
    fun cutOne(text: String, cap: Int): String {
        val t = text.trim()
        if (bytes(t) <= cap) return t
        val room = cap - bytes(ELLIPSIS)
        val head = hardCut(t, room)
        val atWord = head.lastIndexOf(' ')
        val cut = if (atWord > 0 && head.length < t.length && t[head.length] != ' ') head.substring(0, atWord) else head
        return cut.trimEnd() + ELLIPSIS
    }
}
