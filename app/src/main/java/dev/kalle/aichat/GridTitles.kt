package dev.kalle.aichat

// Compare the actual two-line headings, including Search's own leading ellipsis.
// Index the filtered notebook once and measure only groups encountered while scrolling.
internal class GridTitles(notes: List<Note>, query: String, private val clipped: (String) -> String) {
    private val needle = query.trim()
    private val headings = notes.asSequence().filter { it.title.isNotBlank() }.distinctBy { it.title }
        .associate { note ->
            val hit = if (needle.isNotEmpty() && note.title.contains(needle, ignoreCase = true))
                note.searchExcerpt(needle) else null
            note.title to (hit?.text ?: note.title)
        }
    private val groups = headings.keys.groupBy { headings.getValue(it).take(2) }
    private val alternatives = mutableMapOf<String, Map<String, Lazy<String?>>>()

    operator fun get(title: String): String? {
        val key = headings[title]?.take(2) ?: return null
        val group = groups.getValue(key)
        if (group.size < 2) return null
        return alternatives.getOrPut(key) {
            buildMap {
                for (titles in group.groupBy { clipped(headings.getValue(it)) }.values) {
                    if (titles.size < 2) continue
                    val sorted = titles.sorted()
                    for ((i, full) in sorted.withIndex()) {
                        val shared = maxOf(full.commonPrefixWith(sorted.getOrNull(i - 1).orEmpty()).length,
                            full.commonPrefixWith(sorted.getOrNull(i + 1).orEmpty()).length)
                        // Only fit a replacement when its card is actually composed.
                        put(full, lazy { compactTitle(full, shared, needle) { clipped(it) == it } })
                    }
                }
            }
        }[title]?.value
    }
}

private val titleWord = Regex("""[^\s·|/—–]+""")

// Prefer a continuous ending. If it would drop the destination or the highlighted
// words, keep those two pieces together and elide only the material between them.
private fun compactTitle(full: String, shared: Int, needle: String, fits: (String) -> Boolean): String? {
    if (fits(full)) return full
    val words = titleWord.findAll(full).map { it.range }.toList()
    if (words.isEmpty()) return null
    val match = if (needle.isEmpty()) -1 else full.indexOf(needle, ignoreCase = true)
    val pivot = words.firstOrNull { it.last >= shared } ?: words.last()
    val focus = if (match < 0) words.last() else match until match + needle.length
    // Keep the whole word around a partial search, but never at the cost of
    // the distinguishing word. Only the exact query receives the highlight.
    val word = words.firstOrNull { focus.first in it && focus.last in it }
    if (word != null && word != focus) {
        fitTitle(full, words, pivot, word, true, fits)?.let { return it }
    }
    return fitTitle(full, words, pivot, focus, match >= 0, fits)
}

private fun fitTitle(full: String, words: List<IntRange>, pivot: IntRange, focus: IntRange,
                     searching: Boolean, fits: (String) -> Boolean): String? {
    val last = words.last()
    var context = pivot
    if (context.first in focus || focus.first in context) {
        // For siblings differing only in their final word, keep the preceding
        // phrase's first word (e.g. the place before a day) if space permits.
        val start = full.take(context.first).trimEnd(' ', '—', '–', '/', '|', '·').indexOfLast { it in "·|/—–" }
        context = if (searching && focus.last < last.first) last
            else words.firstOrNull { it.first > start && it.last < focus.first } ?: focus
    }
    val left = if (context.first < focus.first) context else focus
    val right = if (context.first < focus.first) focus else context
    fun ending(from: Int) = (if (from > 0) "…" else "") + full.substring(from)
    var best: String? = null
    for (range in words.asReversed()) {
        if (range.first > left.first) continue
        val tail = ending(range.first)
        if (!fits(tail)) break
        best = tail
    }
    if (best != null) return best
    if (left.last < right.first) {
        val second = full.substring(right)
        for (word in words) {
            if (word.last < left.last) continue
            if (word.last >= right.first) break
            val first = full.substring(left.first, word.last + 1)
            // Spend one ellipsis on the missing words. If only a separator
            // was dropped, a line break already separates the two phrases.
            val gap = full.substring(word.last + 1, right.first)
            val stacked = "$first\n$second"
            val pair = when {
                titleWord.containsMatchIn(gap) -> "$first … $second"
                left.first > 0 -> "…$stacked"
                right.last < full.lastIndex -> "$stacked…"
                else -> stacked
            }
            best = when {
                fits(pair) -> pair
                fits(stacked) -> stacked
                else -> break
            }
        }
        if (best != null) return best
    }
    // A long unbroken identifier can differ only at the very end. Keep the
    // existing result if shortening it would discard a search match.
    if (searching) return null
    var start = full.length
    while (start > 0) {
        val earlier = full.offsetByCodePoints(start, -1)
        if (!fits(ending(earlier))) break
        start = earlier
    }
    return if (start < full.length) ending(start) else null
}
