package dev.kalle.aichat

internal data class ListItemSplit(val items: List<CheckItem>, val target: String, val cursor: Int, val files: List<NoteFile> = emptyList())

internal fun Note.splitItem(id: String, start: Int, end: Int): ListItemSplit? {
    val index = items.indexOfFirst { it.id == id && !it.section }
    if (index < 0) return null
    val source = items[index]
    val left = minOf(start, end).coerceIn(0, source.text.length)
    val right = maxOf(start, end).coerceIn(0, source.text.length)
    // Keep details on the original named row when inserting a blank above it.
    if ((source.recipe.isNotEmpty() || source.meta.isNotEmpty()) && left == 0 && right == 0 && source.text.isNotEmpty()) {
        val next = items.toMutableList().apply { add(index, CheckItem(checked = source.checked)) }
        return ListItemSplit(next, source.id, 0, files)
    }
    val prefix = if (effectiveKind() == "storage") {
        val last = items.filterNot { it.section }.mapNotNull { storageBox(it.text)?.label?.takeWhile(Char::isDigit)?.toLongOrNull() }.maxOrNull() ?: 0L
        "${last + 1} - "
    } else ""
    val added = CheckItem(text = prefix + source.text.substring(right), checked = source.checked,
        timestamp = System.currentTimeMillis().takeIf { effectiveKind() == TimestampedList.KIND })
    val original = source.text.substring(0, left)
    return ListItemSplit(items.toMutableList().apply {
        this[index] = if (prefix.isEmpty()) source.copy(text = original) else source.withCardText(original)
        add(index + 1, added)
    }, added.id, prefix.length, files.map { file ->
        if (file.field != "item:$id") file
        else if (file.offset >= right) file.copy(field = "item:${added.id}", offset = prefix.length + file.offset - right)
        else file.copy(offset = file.offset.coerceAtMost(left))
    })
}
