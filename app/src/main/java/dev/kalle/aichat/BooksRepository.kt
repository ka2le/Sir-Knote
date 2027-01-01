package dev.kalle.aichat

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class BooksSnapshot(val note: Note?, val tag: NoteTag?)

/** The one writer for the linked note, shared by the normal notes editor and the local provider. */
internal class BooksRepository private constructor(private val context: Context) {
    private val store = NoteStore(context)
    private val gate = Any()
    private val mutable = MutableStateFlow(snapshot())
    val state = mutable.asStateFlow()

    private fun read(db: SQLiteDatabase): Note? = db.rawQuery("SELECT data FROM note WHERE id=?", arrayOf(BooksWire.NOTE_ID)).use {
        if (it.moveToFirst()) decodeNote(BooksWire.NOTE_ID, it.getString(0)) else null
    }
    private fun tag(db: SQLiteDatabase): NoteTag? = db.rawQuery(
        "SELECT name,color,description,shorthand,id,title_draft,loose FROM tag WHERE id=?", arrayOf(TAG_ID)).use {
        if (it.moveToFirst()) NoteTag(it.getString(0), it.getLong(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getInt(6) != 0) else null
    }
    private fun snapshot() = BooksSnapshot(read(store.readableDatabase), tag(store.readableDatabase))
    private fun ensureTag(db: SQLiteDatabase): String {
        tag(db)?.let { return it.name }
        val name = "Books"
        db.rawQuery("SELECT name FROM tag WHERE name=? COLLATE NOCASE", arrayOf(name)).use {
            if (it.moveToFirst()) return it.getString(0)
        }
        db.execSQL("INSERT INTO tag(id,name,color,description,shorthand,title_draft) VALUES(?,?,?,?,?,NULL)",
            arrayOf<Any>(TAG_ID, name, 0xFF91DBAD, "Books to get in Readwing", name))
        return name
    }
    private fun fresh(db: SQLiteDatabase) = Note(id = BooksWire.NOTE_ID, checklist = true,
        title = "Books to get", tags = setOf(ensureTag(db)), listKind = BooksWire.KIND)
    private fun save(db: SQLiteDatabase, note: Note?, session: String = newId()) {
        if (note != null) recordNoteVersion(db, read(db), note, session)
        if (note == null) db.delete("note", "id=?", arrayOf(BooksWire.NOTE_ID))
        else db.execSQL("INSERT OR REPLACE INTO note(id,data) VALUES(?,?)", arrayOf(note.id, note.encode()))
    }
    private fun <T> transaction(action: (SQLiteDatabase) -> T): T = synchronized(gate) {
        val db = store.writableDatabase
        db.beginTransaction()
        val result = try { action(db).also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
        val next = snapshot()
        if (mutable.value != next) {
            mutable.value = next
            context.contentResolver.notifyChange(Uri.parse(BooksWire.URI), null, 0)
        }
        result
    }
    fun read(): Note? = synchronized(gate) { read(store.readableDatabase) }

    fun connect(token: String, legacy: List<BooksWire.Row>): Note? = transaction { db ->
        receipts(db)
        if (!received(db, "migration:$token")) {
            val current = read(db) ?: fresh(db)
            val rows = BooksWire.merge(current.rows(), emptyList(), legacy)
            save(db, current.withRows(rows).copy(revision = current.revision + 1, updated = System.currentTimeMillis()))
            receipt(db, "migration:$token")
        }
        read(db)
    }
    fun apply(token: String, before: List<BooksWire.Row>, after: List<BooksWire.Row>): Note? = transaction { db ->
        receipts(db)
        if (!received(db, "edit:$token")) {
            val current = read(db)
            val rows = BooksWire.merge(current?.rows().orEmpty(), before, after)
            if (current != null || rows.isNotEmpty()) {
                val base = current ?: fresh(db)
                save(db, base.withRows(rows).copy(revision = base.revision + 1, updated = System.currentTimeMillis()))
            }
            receipt(db, "edit:$token")
        }
        read(db)
    }
    /** Compute a field-level change against the editor's displayed version, inside the write transaction. */
    fun edit(before: Note?, desired: Note?, session: String = newId()): Note? = transaction { db ->
        val current = read(db)
        if (current != null && before != null && desired != null) current.applySuggestionUpdate(before, desired)?.let {
            save(db, it, session); return@transaction it
        }
        val merged = when {
            desired == null -> null
            current == null && before != null -> {
                val rows = BooksWire.merge(emptyList(), before.rows(), desired.rows())
                if (rows.isEmpty()) null else fresh(db).withRows(rows)
            }
            current == null -> desired
            before == null -> current.withRows(BooksWire.merge(current.rows(), emptyList(), desired.rows()))
            else -> current.withRows(BooksWire.merge(current.rows(), before.rows(), desired.rows())).copy(
                title = if (before.title != desired.title) desired.title else current.title,
                body = if (before.body != desired.body) desired.body else current.body,
                tags = (current.tags - (before.tags - desired.tags)) + (desired.tags - before.tags),
                photos = if (before.photos != desired.photos) desired.photos else current.photos,
                pinned = if (before.pinned != desired.pinned) desired.pinned else current.pinned,
                color = if (before.color != desired.color) desired.color else current.color,
                alwaysContext = if (before.alwaysContext != desired.alwaysContext) desired.alwaysContext else current.alwaysContext,
                cardView = if (before.cardView != desired.cardView) desired.cardView else current.cardView,
                overviewOrder = if (before.overviewOrder != desired.overviewOrder) desired.overviewOrder else current.overviewOrder)
        }?.copy(id = BooksWire.NOTE_ID, checklist = true, listKind = BooksWire.KIND,
            revision = (current?.revision ?: 0) + 1, updated = System.currentTimeMillis())
        save(db, merged, session)
        merged
    }
    private fun receipts(db: SQLiteDatabase) = db.execSQL("CREATE TABLE IF NOT EXISTS books_receipt(id TEXT PRIMARY KEY)")
    private fun received(db: SQLiteDatabase, token: String) = db.rawQuery("SELECT 1 FROM books_receipt WHERE id=?", arrayOf(token)).use { it.moveToFirst() }
    private fun receipt(db: SQLiteDatabase, token: String) = db.execSQL("INSERT INTO books_receipt(id) VALUES(?)", arrayOf(token))

    companion object {
        private const val TAG_ID = "readwing-books"
        private val instances = mutableMapOf<String, BooksRepository>()
        fun get(context: Context): BooksRepository = synchronized(instances) {
            instances.getOrPut(context.getDatabasePath("notes.db").absolutePath) {
                BooksRepository(if (context is android.app.Activity) context.applicationContext else context)
            }
        }
    }
}

internal fun Note.rows() = items.map { BooksWire.Row(it.id, it.text, it.checked, it.appMeta(READWING_META)) }
internal fun Note.withRows(rows: List<BooksWire.Row>): Note {
    val existing = items.associateBy { it.id }
    return copy(items = rows.map { row ->
        (existing[row.id] ?: CheckItem(id = row.id)).withAppMeta(READWING_META, row.meta)
            .copy(text = row.text, checked = row.checked, section = false)
    })
}
