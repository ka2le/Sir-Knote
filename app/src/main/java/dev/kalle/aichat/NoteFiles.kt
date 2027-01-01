package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

internal data class NoteFile(val id: String, val name: String, val mime: String,
    val field: String = "body", val offset: Int = 0, val bytes: Long = 0) {
    val image get() = mime.startsWith("image/")
    val audio get() = mime.startsWith("audio/")
    fun json() = JSONObject().put("id", id).put("name", name).put("mime", mime)
        .put("field", field).put("offset", offset).put("bytes", bytes)
}
internal fun noteFiles(array: JSONArray?): List<NoteFile> = if (array == null) emptyList() else List(array.length()) { i ->
    array.getJSONObject(i).let { j ->
        NoteFile(j.getString("id"), j.getString("name"), j.getString("mime"), j.optString("field", "body"),
            j.optInt("offset").coerceAtLeast(0), j.optLong("bytes")).also {
            require(it.id.matches(Regex("[a-fA-F0-9-]{36}")) && it.name.isNotBlank() && it.name !in setOf(".", "..") &&
                it.name.none { c -> c == '/' || c == '\\' || c.code < 32 }) { "Invalid attached file" }
        }
    }
}
internal data class FileInsertion(val field: String, val start: Int, val end: Int = start)
internal fun Note.fieldText(field: String): String? = when {
    field == "body" -> body
    field.startsWith("item:") -> items.find { it.id == field.removePrefix("item:") }?.text
    else -> null
}
internal fun Note.withFieldText(field: String, text: String) = if (field == "body") copy(body = text)
    else copy(items = items.map {
        if ("item:${it.id}" != field) it else if (effectiveKind() == "storage") it.withCardText(text) else it.copy(text = text)
    })

/** Ordinary edits keep file positions attached to the same surrounding text. */
internal fun rebaseFileOffset(offset: Int, before: String, after: String): Int {
    if (before == after) return offset.coerceIn(0, after.length)
    var prefix = 0
    while (prefix < minOf(before.length, after.length) && before[prefix] == after[prefix]) prefix++
    var suffix = 0
    while (suffix < minOf(before.length, after.length) - prefix && before[before.lastIndex - suffix] == after[after.lastIndex - suffix]) suffix++
    val end = before.length - suffix
    return when {
        offset < prefix -> offset
        offset >= end -> offset + after.length - before.length
        else -> prefix
    }.coerceIn(0, after.length)
}
internal fun Note.rebaseFiles(before: Note): Note {
    if (files != before.files) return this // An inline operation already placed its occurrences precisely.
    return copy(files = files.mapNotNull { file ->
        val afterText = fieldText(file.field) ?: return@mapNotNull null
        file.copy(offset = rebaseFileOffset(file.offset, before.fieldText(file.field).orEmpty(), afterText))
    })
}
internal fun Note.fieldFiles(field: String) = files.filter { it.field == field }.sortedBy { it.offset }
internal fun Note.fieldWithFileNames(field: String): String {
    val text = fieldText(field).orEmpty()
    var cursor = 0
    return buildString {
        fieldFiles(field).forEach { file ->
            val at = file.offset.coerceIn(cursor, text.length)
            append(text.substring(cursor, at))
            if (isNotEmpty() && last() != '\n') append('\n')
            append(file.name); append('\n'); cursor = at
        }
        append(text.substring(cursor))
    }
}

/** Merge only explicit occurrence additions/removals; unrelated imported clips survive stale editors. */
internal fun mergeNoteFiles(current: List<NoteFile>, before: List<NoteFile>, after: List<NoteFile>): List<NoteFile> {
    val old = before.associateBy { it.id }; val next = after.associateBy { it.id }
    return current.filterNot { it.id in old && it.id !in next }.map { row ->
        if (row.id in old && next[row.id] != old[row.id]) next[row.id] ?: row else row
    } + after.filter { it.id !in old && current.none { c -> c.id == it.id } }
}
