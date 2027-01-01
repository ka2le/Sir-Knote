package dev.kalle.aichat

internal enum class NoteSort(val label: String) {
    MANUAL("Manual order"), NEWEST("Newest first"), OLDEST("Oldest first"), TITLE("Title A–Z")
}

// Batch selection belongs to the whole ordered result, including unselected cards.
internal fun List<Note>.sameOverviewOrder(other: List<Note>) =
    size == other.size && indices.all { this[it].id == other[it].id }

internal fun List<Note>.sortedOverview(sort: NoteSort): List<Note> = when (sort) {
    NoteSort.MANUAL -> overviewOrder()
    NoteSort.NEWEST -> sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.updated }.thenBy { it.id })
    NoteSort.OLDEST -> sortedWith(compareByDescending<Note> { it.pinned }.thenBy { it.updated }.thenBy { it.id })
    NoteSort.TITLE -> sortedWith(compareByDescending<Note> { it.pinned }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.heading }.thenBy { it.id })
}

internal fun List<Note>.overviewOrder(): List<Note> = sortedWith(
    compareByDescending<Note> { it.pinned }.thenBy { it.overviewOrder ?: -it.updated }.thenBy { it.id })

// Keep the order, never the old note values. A new match gets a place ahead
// of the existing results in its own pin group.
internal fun List<Note>.inSearchOrder(ids: List<String>): List<Note> {
    val live = associateBy { it.id }
    return navigationOrder(ids, map { it.id }).map { live.getValue(it) }.sortedByDescending { it.pinned }
}

internal data class OverviewDrop(val target: String?, val after: Boolean, val pinned: Boolean)

// Resolve against the complete collection so dragging with search/tags active retains hidden entries.
internal fun List<Note>.moveOverview(source: String, drop: OverviewDrop): List<Note> {
    val ordered = overviewOrder()
    val moving = ordered.find { it.id == source } ?: return this
    if (drop.target == source) return this
    val rest = ordered.filterNot { it.id == source }.toMutableList()
    val anchor = drop.target?.let { id -> rest.indexOfFirst { it.id == id && it.pinned == drop.pinned } }
    if (drop.target != null && (anchor == null || anchor < 0)) return this
    val index = if (anchor != null) anchor + if (drop.after) 1 else 0
        else if (drop.pinned) rest.count { it.pinned } else if (drop.after) rest.size else rest.count { it.pinned }
    rest.add(index, moving.copy(pinned = drop.pinned))
    if (rest.map { it.id to it.pinned } == ordered.map { it.id to it.pinned }) return this
    return rest.mapIndexed { rank, note -> note.copy(overviewOrder = rank.toLong()) }
}
