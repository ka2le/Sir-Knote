package dev.kalle.aichat

/** Type membership is derived, so linked updates, type changes and Undo cannot leave stale tags. */
internal val listTypeTags = mapOf(
    "plain" to NoteTag("General", 0xFFAFC981),
    "shopping" to NoteTag("Shopping", 0xFFECAA7E),
    "store_order" to NoteTag("Store order", 0xFFFFCA79),
    "storage" to NoteTag("Storage", 0xFF8FBFF7),
    TimestampedList.KIND to NoteTag("Time stamped", 0xFF7AD6D2),
    BooksWire.KIND to NoteTag("Books to get", 0xFF91DBAD),
    BookNotesWire.KIND to NoteTag("Book notes", 0xFFC5A8F5),
    PodcastNotesWire.KIND to NoteTag("Podcast", 0xFFF6A5AE),
).mapValues { (kind, tag) -> tag.copy(id = "list-type:$kind") }

internal val Note.listTypeTag: NoteTag?
    get() = if (checklist && promptTemplate == null) listTypeTags[effectiveKind()] else null

internal val NoteTag.isListTypeTag: Boolean get() = listTypeTags.values.any { it.id == id }

// Reuse an existing same-name tag and its colour/identity rather than displaying duplicate tags.
internal fun List<NoteTag>.withListTypeTags(): List<NoteTag> = this + listTypeTags.values.filter { type ->
    none { it.name.equals(type.name, ignoreCase = true) }
}

internal fun Note.hasTag(tag: NoteTag): Boolean =
    tag.name in tags || listTypeTag?.name?.equals(tag.name, ignoreCase = true) == true

internal fun Note.displayTags(catalog: List<NoteTag>): List<NoteTag> = catalog.withListTypeTags().filter(::hasTag)

internal fun Note.matchesTagFilters(catalog: List<NoteTag>, filters: Collection<String>): Boolean =
    catalog.filter { it.id in filters }.all(::hasTag)
