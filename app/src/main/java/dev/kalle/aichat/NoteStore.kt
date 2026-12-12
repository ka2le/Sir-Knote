package dev.kalle.aichat

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal fun newId(): String = UUID.randomUUID().toString()
internal data class CheckItem(
    val id: String = newId(), val text: String = "", val checked: Boolean = false,
    val section: Boolean = false, val sectionColor: Long? = null, val colorBelow: Boolean = section,
    val passage: BookNotesWire.Passage? = null,
    val timestamp: Long? = null, val timestampDraft: String? = null,
    val podcastPosition: PodcastNotesWire.Position? = null,
)
internal data class Photo(val id: String, val name: String)
internal data class NoteTag(val name: String, val color: Long, val meaning: String = "",
                            val shorthand: String = name, val id: String = name, val titleDraft: String? = null,
                            val loose: Boolean = false) {
    val displayName get() = if (isListTypeTag) name.ui() else name
    val label get() = if (isListTypeTag) displayName else shorthand.ifBlank { name }
}
internal enum class NoteType(val label: String) { TEXT("Note"), LIST("List"), SYSTEM_PROMPT("System prompt"), BOOK("Book notes"), PODCAST("Podcast notes") }

internal val starterTags = listOf(
    NoteTag("CrittersRobotsDragons", 0xFF91DBAD, "My board game CrittersRobotsDragons, its design, rules and development", "CRD"),
    NoteTag("Idea", 0xFFFFCA79, "An idea, invention or possible project"),
    NoteTag("Philosophy / Shower Thought", 0xFFC5A8F5, "A reflection, philosophical question or shower thought", "Phil"),
    NoteTag("Work", 0xFF8FBFF7, "Work topics including ERP, Webclient, sales orders and business software"),
    NoteTag("App", 0xFF7AD6D2, "An app, app development or a software feature"),
    NoteTag("Game", 0xFFF6A5AE, "Board games, video games or game design"),
    NoteTag("Food", 0xFFECAA7E, "Ingredients, cooking, recipes, meals or groceries"),
    NoteTag("Organisation", 0xFFAFC981, "Planning, arranging, tidying, scheduling or organising tasks", "Org"),
)
internal data class Note(
    val id: String = newId(), val checklist: Boolean, val title: String = "", val body: String = "",
    val items: List<CheckItem> = emptyList(), val photos: List<Photo> = emptyList(), val tags: Set<String> = emptySet(),
    val revision: Long = 0, val taggedRevision: Long = 0, val updated: Long = System.currentTimeMillis(),
    val pinned: Boolean = false, val alwaysContext: Boolean = false,
    val listKind: String = "plain", val cardView: Boolean = false,
    val storeOrderId: String? = null,
    val promptTemplate: PromptTemplate? = null,
    val color: Long? = null,
    val overviewOrder: Long? = null,
    val readingBookId: String? = null,
    val podcastId: String? = null,
    val summary: String = "", val summaryRevision: Long = -1,
    val autoTagEmpty: Boolean = false,
    val summaryManual: Boolean = false,
    val files: List<NoteFile> = emptyList(),
) {
    val noteType get() = if (listKind == BookNotesWire.KIND) NoteType.BOOK else if (listKind == PodcastNotesWire.KIND) NoteType.PODCAST else if (promptTemplate != null) NoteType.SYSTEM_PROMPT else if (checklist) NoteType.LIST else NoteType.TEXT
    val hasContent get() = title.isNotBlank() || body.isNotBlank() || items.any { it.section || it.text.isNotBlank() } || photos.isNotEmpty() || files.isNotEmpty()
    // Existing suggestions stay settled across edits and prompt/model changes.
    // Revision markers also retain an empty result explicitly accepted or undone.
    val needsTags get() = hasContent && tags.isEmpty() && revision != taggedRevision
    val needsSummary get() = hasContent && !summaryManual && summary.isBlank() && revision != summaryRevision
    val overviewSummary get() = summaryForOverview(summary)
    val displayHeading get() = if (promptTemplate != null && title == promptTemplate.title) title.ui() else headingText(true)
    val heading get() = headingText(false)
    private fun headingText(display: Boolean): String = title.ifBlank {
        (if (checklist) items.firstOrNull { it.text.isNotBlank() }?.text else body.lineSequence().firstOrNull { it.isNotBlank() })
            ?.shortHeading()?.takeIf { it.isNotBlank() } ?: files.firstOrNull()?.name ?: (if (checklist) "Untitled checklist" else "Untitled note").let { if (display) it.ui() else it }
    }
    fun matches(query: String) = query.isBlank() || sequenceOf(title, body, summary).plus(items.asSequence().map { it.text })
        .plus(photos.asSequence().map { it.name }).plus(files.asSequence().map { it.name }).plus(tags.asSequence())
        .plus(sequenceOf(listTypeTag?.name.orEmpty())).any { it.contains(query.trim(), ignoreCase = true) }
}

private fun String.shortHeading(): String {
    val text = trim()
    val end = Regex("\\S+").findAll(text).take(3).takeWhile { it.range.last < 15 }
        .lastOrNull()?.range?.last?.plus(1) ?: 15
    return text.take(end)
}

private fun <T> JSONArray.mapObjects(f: (JSONObject) -> T) = List(length()) { f(getJSONObject(it)) }
internal fun Note.encode() = JSONObject().apply {
    put("list", checklist); put("title", title); put("body", body)
    put("items", JSONArray(items.map { JSONObject().put("id", it.id).put("text", it.text).put("checked", it.checked)
        .put("section", it.section).put("sectionColor", it.sectionColor ?: JSONObject.NULL).put("colorBelow", it.colorBelow).put("passage", it.passage?.json() ?: JSONObject.NULL)
        .put("podcastPosition", it.podcastPosition?.json() ?: JSONObject.NULL)
        .put("timestamp", it.timestamp ?: JSONObject.NULL).put("timestampDraft", it.timestampDraft ?: JSONObject.NULL) }))
    put("photos", JSONArray(photos.map { JSONObject().put("id", it.id).put("name", it.name) }))
    put("files", JSONArray(files.map { it.json() }))
    put("autoTagEmpty", autoTagEmpty)
    put("tags", JSONArray(tags)); put("rev", revision); put("tagRev", taggedRevision); put("updated", updated)
    put("pinned", pinned); put("context", alwaysContext); put("kind", listKind); put("cards", cardView)
    put("readingBookId", readingBookId ?: JSONObject.NULL)
    put("podcastId", podcastId ?: JSONObject.NULL)
    put("storeOrderId", storeOrderId ?: JSONObject.NULL)
    put("color", color ?: JSONObject.NULL)
    put("overviewOrder", overviewOrder ?: JSONObject.NULL)
    put("summary", summary); put("summaryRev", summaryRevision)
    put("summaryManual", summaryManual)
}.toString()

internal fun decodeNote(id: String, json: String): Note {
    val j = JSONObject(json)
    val tags = j.getJSONArray("tags")
    return Note(id, j.getBoolean("list"), j.getString("title"), j.getString("body"),
        j.getJSONArray("items").mapObjects {
            val section = it.optBoolean("section")
            CheckItem(it.getString("id"), it.getString("text"), !section && it.getBoolean("checked"), section,
                if (it.opt("sectionColor") is Number) it.getLong("sectionColor") else null, it.optBoolean("colorBelow"), it.optJSONObject("passage")?.let(BookNotesWire::passage),
                timestamp = if (it.opt("timestamp") is Number) it.getLong("timestamp") else null,
                timestampDraft = it.opt("timestampDraft") as? String,
                podcastPosition = it.optJSONObject("podcastPosition")?.let(PodcastNotesWire::position))
        },
        j.getJSONArray("photos").mapObjects { Photo(it.getString("id"), it.getString("name")) },
        List(tags.length()) { tags.getString(it) }.toSet(), j.getLong("rev"), j.getLong("tagRev"), j.getLong("updated"),
        j.optBoolean("pinned"), j.optBoolean("context"),
        j.optString("kind", "plain").takeIf { it in setOf("plain", "shopping", "store_order", "storage", TimestampedList.KIND, BooksWire.KIND, BookNotesWire.KIND, PodcastNotesWire.KIND) } ?: "plain", j.optBoolean("cards"),
        j.optString("storeOrderId").takeIf { j.opt("storeOrderId") is String && it.isNotBlank() },
        color = if (j.opt("color") is Number) j.getLong("color") else null,
        overviewOrder = if (j.opt("overviewOrder") is Number) j.getLong("overviewOrder") else null,
        readingBookId = j.optString("readingBookId").takeIf { j.opt("readingBookId") is String && it.isNotBlank() },
        podcastId = j.opt("podcastId") as? String,
        summary = j.optString("summary", ""), summaryRevision = j.optLong("summaryRev", -1), autoTagEmpty = j.optBoolean("autoTagEmpty"),
        summaryManual = j.optBoolean("summaryManual"), files = noteFiles(j.optJSONArray("files")))
}

// Derived suggestions do not change the content revision or the note's date, including linked notes.
internal fun Note.applySuggestionUpdate(before: Note, desired: Note): Note? {
    if (desired.summary == before.summary && desired.summaryRevision == before.summaryRevision &&
        desired.summaryManual == before.summaryManual && desired.tags == before.tags && desired.taggedRevision == before.taggedRevision) return null
    if (desired.copy(tags = before.tags, taggedRevision = before.taggedRevision,
            summary = before.summary, summaryRevision = before.summaryRevision, summaryManual = before.summaryManual) != before) return null
    if (revision != before.revision) return this
    val updateSummary = desired.summary != before.summary || desired.summaryRevision != before.summaryRevision || desired.summaryManual != before.summaryManual
    return copy(summary = if (updateSummary) desired.summary else summary,
        summaryRevision = if (updateSummary) revision else summaryRevision,
        summaryManual = if (updateSummary) desired.summaryManual else summaryManual,
        tags = (tags - (before.tags - desired.tags)) + (desired.tags - before.tags),
        taggedRevision = if (desired.taggedRevision != before.taggedRevision) revision else taggedRevision)
}

internal data class NoteChange(val id: String, val note: Note?, val discarded: List<Photo> = emptyList(), val session: String = newId())
internal class NoteStore(private val context: Context) : SQLiteOpenHelper(context, "notes.db", null, 5) {
    private val imageDir = File(context.filesDir, "note-images")
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE note(id TEXT PRIMARY KEY, data TEXT NOT NULL)")
        createNoteVersions(db)
        createTags(db)
        starterTags.forEach { insertTag(db, it) }
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE tag ADD COLUMN description TEXT NOT NULL DEFAULT ''")
        if (oldVersion < 3) {
            val saved = db.rawQuery("SELECT name,color,description FROM tag ORDER BY rowid", null).use { c ->
                buildList { while (c.moveToNext()) add(NoteTag(c.getString(0), c.getLong(1), c.getString(2))) }
            }
            db.execSQL("ALTER TABLE tag RENAME TO legacy_tag")
            createTags(db)
            val tags = starterTags.map { starter ->
                saved.find { it.name.equals(starter.name, true) }?.copy(shorthand = starter.shorthand) ?: starter
            } + saved.filter { tag -> starterTags.none { it.name.equals(tag.name, true) } }
            tags.forEach { insertTag(db, it) }
            db.execSQL("DROP TABLE legacy_tag")
        }
        if (oldVersion >= 3 && oldVersion < 4) db.execSQL("ALTER TABLE tag ADD COLUMN loose INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 5) createNoteVersions(db)
    }
    fun load(): Pair<List<Note>, List<NoteTag>> {
        val db = writableDatabase
        // Commit repaired identities before exposing them to Keep's persisted ID mapping.
        // Otherwise restarting between repair and the next edit could export the row twice.
        db.beginTransaction()
        val notes = try {
            val repairs = mutableListOf<Note>()
            val loaded = db.rawQuery("SELECT id,data FROM note", null).use { c ->
                buildList { while (c.moveToNext()) {
                    val saved = decodeNote(c.getString(0), c.getString(1))
                    val repaired = saved.withUniqueItemIds()
                    if (repaired != saved) repairs += repaired
                    add(repaired)
                } }
            }
            repairs.forEach { db.execSQL("UPDATE note SET data=? WHERE id=?", arrayOf(it.encode(), it.id)) }
            db.setTransactionSuccessful()
            loaded
        } finally { db.endTransaction() }
        val savedTags = readableDatabase.rawQuery("SELECT name,color,description,shorthand,id,title_draft,loose FROM tag ORDER BY rowid", null).use { c ->
            buildList { while (c.moveToNext()) add(NoteTag(c.getString(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getInt(6) != 0)) }
        }
        val tags = savedTags
        // Recover private files left by an interrupted import or attachment removal.
        synchronized(NoteStore::class.java) {
            if (!cleanedImages) {
                val referenced = notes.flatMap { it.photos }.map { it.id }.toHashSet()
                db.rawQuery("SELECT note_id,data FROM note_version", null).use { c ->
                    while (c.moveToNext()) referenced.addAll(decodeNote(c.getString(0), c.getString(1)).photos.map { it.id })
                }
                imageDir.listFiles()?.filter { it.isFile && it.name !in referenced }?.forEach { it.delete() }
                cleanedImages = true
            }
        }
        return notes.sortedByDescending { it.updated } to tags
    }
    fun write(changes: List<NoteChange>, tags: List<NoteTag>, deletedTags: Set<String> = emptySet()) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            // A deleted identity cannot be revived by an earlier edit in the same batch.
            // Delete first so a newly created tag can reuse the removed tag's name.
            deletedTags.forEach { db.delete("tag", "id=?", arrayOf(it)) }
            tags.filterNot { it.id in deletedTags }.forEach { tag ->
                insertTag(db, tag)
            }
            changes.forEach { (id, note, _, session) ->
                if (note == null) db.delete("note", "id=?", arrayOf(id))
                else {
                    // A queued ordinary edit accepted before Readwing linked this note must not erase its new identity/anchors.
                    val linked = if(!isSourceNoteKind(note.listKind)) db.rawQuery("SELECT data FROM note WHERE id=?",arrayOf(id)).use {
                        if(it.moveToFirst()) decodeNote(id,it.getString(0)).takeIf { n -> isSourceNoteKind(n.listKind) } else null
                    } else null
                    val saved=if(linked==null) note else note.copy(checklist=true,listKind=linked.listKind,
                        readingBookId=linked.readingBookId,podcastId=linked.podcastId,items=linked.items,revision=maxOf(note.revision,linked.revision)+1)
                    val before = db.rawQuery("SELECT data FROM note WHERE id=?", arrayOf(id)).use {
                        if (it.moveToFirst()) decodeNote(id, it.getString(0)) else null
                    }
                    recordNoteVersion(db, before, saved, session)
                    db.execSQL("INSERT OR REPLACE INTO note(id,data) VALUES(?,?)", arrayOf(id, saved.encode()))
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        // Historical versions can still reference removed attachments; load() cleans orphaned files.
    }

    fun versions(id: String): List<NoteVersion> = readableDatabase.rawQuery(
        "SELECT id,saved_at,data FROM note_version WHERE note_id=? ORDER BY id DESC", arrayOf(id)).use { c ->
        buildList { while (c.moveToNext()) add(NoteVersion(c.getLong(0), c.getLong(1), decodeNote(id, c.getString(2)))) }
    }

    private fun createTags(db: SQLiteDatabase) = db.execSQL("CREATE TABLE tag(id TEXT PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE, color INTEGER NOT NULL, description TEXT NOT NULL DEFAULT '', shorthand TEXT NOT NULL, title_draft TEXT, loose INTEGER NOT NULL DEFAULT 0)")
    private fun insertTag(db: SQLiteDatabase, tag: NoteTag) {
        val values = ContentValues().apply {
            put("id", tag.id); put("name", tag.name); put("color", tag.color)
            put("description", tag.meaning); put("shorthand", tag.shorthand); put("title_draft", tag.titleDraft)
            put("loose", if (tag.loose) 1 else 0)
        }
        if (db.update("tag", values, "id=?", arrayOf(tag.id)) == 0)
            check(db.insertOrThrow("tag", null, values) != -1L)
    }

    fun image(photo: Photo) = File(imageDir, photo.id)
    fun importImage(uri: Uri): Photo {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "Image"
        val photo = Photo(newId(), name)
        imageDir.mkdirs()
        val file = image(photo)
        try {
            checkNotNull(resolver.openInputStream(uri)) { "Could not open this image." }.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Choose a supported image file." }
            return photo
        } catch (e: Throwable) { file.delete(); throw e }
    }
    private companion object { var cleanedImages = false }
}
