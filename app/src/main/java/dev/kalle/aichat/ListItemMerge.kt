package dev.kalle.aichat

internal data class ListItemMerge(val items: List<CheckItem>, val target: String, val cursor: Int, val files: List<NoteFile> = emptyList())

// Use the editor's displayed order: checked rows live in their own group, and
// section headings remain boundaries rather than being turned into item text.
internal fun Note.mergeItemUp(id: String): ListItemMerge? {
    val source = items.find { it.id == id }?.takeUnless { it.section } ?: return null
    val rows = items.filter { if (source.checked) !it.section && it.checked else it.section || !it.checked }
    val previous = rows.getOrNull(rows.indexOfFirst { it.id == id } - 1)?.takeUnless { it.section } ?: return null
    // Backspace must not silently discard a linked recipe or row metadata.
    if (source.recipe.isNotEmpty() || source.meta.isNotEmpty()) {
        if (previous.text.isNotEmpty() || previous.recipe.isNotEmpty() || previous.meta.isNotEmpty()) return null
        return ListItemMerge(items.filterNot { it.id == previous.id }, source.id, 0, files.map { file ->
            if (file.field == "item:${previous.id}") file.copy(field = "item:${source.id}") else file
        })
    }
    return ListItemMerge(items.mapNotNull {
        when (it.id) {
            source.id -> null
            previous.id -> it.copy(text = it.text + source.text)
            else -> it
        }
    }, previous.id, previous.text.length, files.map { file ->
        if (file.field == "item:${source.id}") file.copy(field = "item:${previous.id}", offset = previous.text.length + file.offset) else file
    })
}
