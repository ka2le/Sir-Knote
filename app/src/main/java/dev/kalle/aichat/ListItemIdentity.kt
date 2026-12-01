package dev.kalle.aichat

// Repeated text is valid. Repeated identity is not: editors and Keep address rows by ID.
// Keep the first occurrence linked and give every additional occurrence its own identity.
internal fun Note.withUniqueItemIds(): Note {
    val reserved = items.map { it.id }.toMutableSet()
    val seen = mutableSetOf<String>()
    val repaired = items.map { row ->
        if (seen.add(row.id)) row else {
            var id: String
            do { id = newId() } while (!reserved.add(id))
            row.copy(id = id)
        }
    }
    return if (repaired == items) this else copy(items = repaired)
}
