package dev.kalle.aichat

internal val Note.canConvert: Boolean
    get() = id != BooksWire.NOTE_ID && listKind != BooksWire.KIND &&
        (noteType == NoteType.TEXT || noteType == NoteType.LIST)

/** Convert content in place, moving inline attachments with their surrounding text. */
internal fun Note.convertNoteType(): Note {
    if (!canConvert) return this
    if (checklist) {
        val starts = mutableMapOf<String, Int>()
        val text = buildString {
            append(body)
            items.forEachIndexed { index, row ->
                if (index > 0 || body.isNotEmpty()) append('\n')
                starts["item:${row.id}"] = length
                append(row.text)
            }
        }
        return copy(checklist = false, body = text, items = emptyList(), listKind = "plain",
            storeOrderId = null, cardView = false, files = files.map { file ->
                starts[file.field]?.let { start -> file.copy(field = "body",
                    offset = start + file.offset.coerceIn(0, fieldText(file.field).orEmpty().length)) } ?: file
            })
    }
    val lines = Regex("\r\n|\n|\r").split(body)
    val rows = lines.map { CheckItem(text = it) }
    val starts = listOf(0) + Regex("\r\n|\n|\r").findAll(body).map { it.range.last + 1 }.toList()
    return copy(checklist = true, body = "", items = rows, listKind = "plain",
        storeOrderId = null, cardView = false, files = files.map { file ->
            if (file.field != "body") file else {
                val offset = file.offset.coerceIn(0, body.length)
                val index = starts.indexOfLast { it <= offset }
                file.copy(field = "item:${rows[index].id}", offset = (offset - starts[index]).coerceAtMost(lines[index].length))
            }
        })
}
