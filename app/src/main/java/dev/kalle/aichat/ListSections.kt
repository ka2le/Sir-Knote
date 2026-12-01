package dev.kalle.aichat

// Derive membership from order so moving or deleting a divider changes its range immediately.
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
