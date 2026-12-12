package dev.kalle.aichat

import android.database.sqlite.SQLiteDatabase

internal data class NoteVersion(val id: Long, val savedAt: Long, val note: Note)

// Compare user-visible values, not bookkeeping from typing, tagging or sync.
internal fun Note.versionContent() = copy(revision = 0, taggedRevision = 0, updated = 0,
    summaryRevision = -1, autoTagEmpty = false, overviewOrder = null, summaryManual = false)

internal fun createNoteVersions(db: SQLiteDatabase) {
    db.execSQL("CREATE TABLE note_version(id INTEGER PRIMARY KEY AUTOINCREMENT, note_id TEXT NOT NULL, session TEXT NOT NULL, saved_at INTEGER NOT NULL, data TEXT NOT NULL, UNIQUE(note_id,session))")
}

// Called inside the same transaction as the note write. One durable row per editing session,
// updated as autosave runs; a new process/session never overwrites a previous version.
internal fun recordNoteVersion(db: SQLiteDatabase, before: Note?, after: Note, session: String) {
    if (before?.versionContent() == after.versionContent()) return
    fun insert(note: Note, key: String, time: Long) = db.execSQL(
        "INSERT INTO note_version(note_id,session,saved_at,data) VALUES(?,?,?,?)",
        arrayOf<Any>(note.id, key, time, note.encode()))
    val latest = db.rawQuery("SELECT session,data FROM note_version WHERE note_id=? ORDER BY id DESC LIMIT 1", arrayOf(after.id)).use {
        if (it.moveToFirst()) it.getString(0) to decodeNote(after.id, it.getString(1)) else null
    }
    if (latest == null && before != null) insert(before, newId(), before.updated)
    // Only coalesce consecutive saves: an external write in between starts a separate version.
    if (latest?.first?.substringBefore(':') == session) {
        val previous = db.rawQuery("SELECT data FROM note_version WHERE note_id=? ORDER BY id DESC LIMIT 1 OFFSET 1", arrayOf(after.id)).use {
            if (it.moveToFirst()) decodeNote(after.id, it.getString(0)) else null
        }
        if (previous?.versionContent() == after.versionContent())
            db.delete("note_version", "note_id=? AND session=?", arrayOf(after.id, latest.first))
        else db.execSQL("UPDATE note_version SET saved_at=?,data=? WHERE note_id=? AND session=?",
            arrayOf<Any>(System.currentTimeMillis(), after.encode(), after.id, latest.first))
    } else insert(after, if (latest == null) session else "$session:${newId()}", System.currentTimeMillis())
}

internal enum class VersionField { TITLE, TAGS, SUMMARY, PHOTO, COLOUR, SECTION_COLOUR, STORE_ORDER, KIND, FLAGS }
internal data class VersionLine(val text: String, val change: Int = 0, val field: VersionField? = null)

// An LCS line diff retains unchanged context. Bound memory for very large notes.
internal fun versionDiff(before: String, after: String): List<VersionLine> =
    versionDiff(before.lines().map { VersionLine(it) }, after.lines().map { VersionLine(it) })

internal fun versionDiff(a: List<VersionLine>, b: List<VersionLine>): List<VersionLine> {
    if (a == b) return b
    if (a.size.toLong() * b.size > 1_000_000) return a.map { it.copy(change = -1) } + b.map { it.copy(change = 1) }
    val lengths = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed())
        lengths[i][j] = if (a[i] == b[j]) lengths[i + 1][j + 1] + 1 else maxOf(lengths[i + 1][j], lengths[i][j + 1])
    return buildList {
        var i = 0; var j = 0
        while (i < a.size || j < b.size) when {
            i < a.size && j < b.size && a[i] == b[j] -> { add(a[i]); i++; j++ }
            i < a.size && (j == b.size || lengths[i + 1][j] >= lengths[i][j + 1]) -> add(a[i++].copy(change = -1))
            else -> add(b[j++].copy(change = 1))
        }
    }
}

internal fun Note.versionText(): String = versionLines().joinToString("\n") { it.text }

internal fun Note.versionLines(): List<VersionLine> = buildList {
    fun line(text: String, field: VersionField? = null) { add(VersionLine(text, field = field)) }
    line(ui("Title: @1", title), VersionField.TITLE)
    if (body.isNotEmpty()) body.lines().forEach { line(it) }
    items.forEach { row ->
        row.podcastPosition?.let { line(ui("Podcast · @1", it.displayLabel)) }
        row.passage?.let { line(ui("Passage · page @1", it.pageNumber ?: it.page)); it.quote.lines().forEach { text -> line(text) } }
        if (row.timestamp != null || row.timestampDraft != null) line(TimestampedList.display(row))
        val text = if (row.section) "--- ${row.text} ---" else "${if (row.checked) "☑" else "☐"} ${row.text}"
        text.lines().forEach { line(it) }
        if (row.sectionColor != null || row.colorBelow) line("Section colour: ${row.sectionColor ?: "Default"} · Colour rows below: ${row.colorBelow}", VersionField.SECTION_COLOUR)
    }
    photos.forEach { line(ui("Image: @1", it.name), VersionField.PHOTO) }
    files.forEach { line(ui("File: @1 · @2 @ @3", it.name, it.field, it.offset), VersionField.PHOTO) }
    line(ui("Tags: @1", tags.sorted().joinToString(", ")), VersionField.TAGS)
    (ui("AI summary: @1", summary)).lines().forEach { line(it, VersionField.SUMMARY) }
    line("${if (checklist) "List" else "Note"} · $listKind", VersionField.KIND)
    line(ui("Pinned: @1 · AI context: @2", pinned, alwaysContext), VersionField.FLAGS)
    color?.let { line("Colour: $it", VersionField.COLOUR) }
    storeOrderId?.let { line("Store order: $it", VersionField.STORE_ORDER) }
    if (cardView) line("Card view".ui())
}
