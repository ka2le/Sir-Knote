package dev.kalle.aichat

internal data class SectionRows(val visible: List<CheckItem>, val hiddenCounts: Map<String, Int>)

internal data class DuplicateItemLabel(val context: String, val checkedSection: String?)

internal fun Note.countsTowardProgress(row: CheckItem): Boolean =
    !row.section && (row.text.isNotBlank() || files.any { it.field == "item:${row.id}" })

// Use the checked group being displayed, including when a filter is active.
internal fun Note.checkedHeading(checked: List<CheckItem>): String {
    val done = checked.count { countsTowardProgress(it) }
    return when (val blanks = checked.size - done) {
        0 -> ui("Checked  ·  @1", done)
        1 -> ui("Checked  ·  @1 + 1 blank", done)
        else -> ui("Checked  ·  @1 + @2 blanks", done, blanks)
    }
}

// Use the original order, before filtering, folding or collecting checked rows.
// The same section name may itself occur more than once.
internal fun List<CheckItem>.duplicateItemLabels(): Map<String, DuplicateItemLabel> {
    val duplicates = asSequence().filterNot { it.section }.groupingBy { it.text.trim().lowercase() }
        .eachCount().filterValues { it > 1 }
    if (duplicates.isEmpty()) return emptyMap()
    val headings = filter { it.section }
    val headingCounts = headings.groupingBy { it.text.trim().lowercase() }.eachCount()
    val groups = mutableMapOf<String, MutableList<Pair<CheckItem, String>>>()
    var section = "No section".ui()
    var position = 0
    for (row in this) {
        val name = row.text.trim()
        if (row.section) {
            position++
            section = if (name.isBlank() || headingCounts[name.lowercase()] != 1)
                "${name.ifBlank { "Untitled section".ui() }} · $position" else name
        } else if (name.lowercase() in duplicates) groups.getOrPut(name.lowercase()) { mutableListOf() }.add(row to section)
    }
    return buildMap {
        for ((name, group) in groups) {
            val counts = group.groupingBy { it.second }.eachCount()
            // A named duplicate in a different section can still be open, even under a folded heading.
            val ambiguous = (name.isNotEmpty() && counts.size > 1) ||
                (headings.isNotEmpty() && group.count { it.first.checked } > 1)
            val seen = mutableMapOf<String, Int>()
            for ((row, label) in group) {
                val context = if (counts.getValue(label) == 1) label else {
                    val occurrence = seen.getOrDefault(label, 0) + 1
                    seen[label] = occurrence
                    if (headings.isEmpty()) occurrence.toString() else "$label · $occurrence"
                }
                put(row.id, DuplicateItemLabel(context, context.takeIf { row.checked && ambiguous }))
            }
        }
    }
}

// Count exactly what expanding would reveal. Checked items stay in their own group.
internal fun List<CheckItem>.visibleSectionRows(collapsed: Set<String>): SectionRows {
    if (collapsed.isEmpty()) return SectionRows(this, emptyMap())
    val counts = mutableMapOf<String, Int>()
    var hiddenUnder: String? = null
    val visible = ArrayList<CheckItem>(size)
    for (row in this) {
        if (row.section) {
            hiddenUnder = row.id.takeIf { it in collapsed }
            if (hiddenUnder != null) counts[hiddenUnder] = 0
        } else if (hiddenUnder != null && !row.checked) {
            counts[hiddenUnder] = counts.getValue(hiddenUnder) + 1
            continue
        }
        visible.add(row)
    }
    return SectionRows(visible, counts)
}

// A null anchor means adding at the end of the list.
internal fun List<CheckItem>.sectionAt(anchor: String?): String? {
    val index = if (anchor == null) lastIndex else indexOfFirst { it.id == anchor }
    return (index downTo 0).firstOrNull { this[it].section }?.let { this[it].id }
}

// Loose rows before the first heading cannot receive a section.
private fun List<CheckItem>.sectionRangeAt(index: Int): IntRange? {
    val heading = (index downTo 0).firstOrNull { this[it].section } ?: return null
    val end = (index + 1 until size).firstOrNull { this[it].section } ?: size
    return heading until end
}

// Draw the marker against visible rows. Checked rows are displayed separately.
internal fun List<CheckItem>.sectionDrop(source: String, drop: DropSlot): DropSlot? {
    val range = sectionRangeAt(indexOfFirst { it.id == drop.id }) ?: return null
    if (this[range.first].id == source) return null
    val anchor = if (drop.after) range.last { this[it].section || !this[it].checked } else range.first
    return DropSlot(this[anchor].id, drop.after)
}

// Resolve both ranges in saved order so filtered, collapsed and checked children travel too.
internal fun Note.moveChecklistItem(source: String, target: String, after: Boolean): Note {
    val start = items.indexOfFirst { it.id == source }
    val drop = items.indexOfFirst { it.id == target }
    if (start < 0 || drop < 0 || items[start].checked != items[drop].checked) return this
    fun rangeAt(index: Int) = if (items[start].section) items.sectionRangeAt(index) else index..index
    val moving = rangeAt(start) ?: return this
    val receiving = rangeAt(drop) ?: return this
    val destination = if (after) receiving.last + 1 else receiving.first
    val end = moving.last + 1
    if (destination in start..end) return this
    val result = items.toMutableList()
    result.subList(start, end).clear()
    result.addAll(if (destination > end) destination - (end - start) else destination, items.subList(start, end))
    return copy(items = result)
}

// Derive membership from order so moving a row or deleting a divider updates its color.
internal fun List<CheckItem>.sectionColors(): Map<String, Long> = buildMap {
    var inherited: Long? = null
    for (row in this@sectionColors) {
        if (row.section) inherited = row.sectionColor.takeIf { row.colorBelow }
        val color = if (row.section) row.sectionColor else inherited
        if (color != null) put(row.id, color)
    }
}

// Sort each run independently; dividers stay attached to their existing rows.
internal fun <T> List<T>.sortedBetweenSections(isSection: (T) -> Boolean, comparator: Comparator<in T>,
                                             include: (T) -> Boolean = { true }): List<T> = buildList {
    val run = mutableListOf<T>()
    fun sortedRun(): List<T> {
        val sorted = run.filter(include).sortedWith(comparator).iterator()
        return run.map { if (include(it)) sorted.next() else it }
    }
    for (row in this@sortedBetweenSections) {
        if (isSection(row)) {
            addAll(sortedRun()); run.clear(); add(row)
        } else run.add(row)
    }
    addAll(sortedRun())
}
