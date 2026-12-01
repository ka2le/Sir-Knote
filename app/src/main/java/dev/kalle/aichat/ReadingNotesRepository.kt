package dev.kalle.aichat

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One transaction owner for reader operations and edits in Sir Knote. */
internal class ReadingNotesRepository private constructor(private val context: Context) {
    private val store = NoteStore(context)
    private val gate = Any()
    private val mutable = MutableStateFlow(load())
    val state = mutable.asStateFlow()
    private fun load() = store.readableDatabase.rawQuery("SELECT id,data FROM note", null).use { c ->
        buildList { while(c.moveToNext()) { val n = decodeNote(c.getString(0),c.getString(1)); if(n.listKind == BookNotesWire.KIND) add(n) } }
    }
    private fun read(db: SQLiteDatabase, id: String): Note? = db.rawQuery("SELECT data FROM note WHERE id=?", arrayOf(id)).use {
        if (it.moveToFirst()) decodeNote(id,it.getString(0)) else null
    }
    private fun save(db: SQLiteDatabase, n: Note, session: String = newId()) {
        recordNoteVersion(db, read(db, n.id), n, session)
        db.execSQL("INSERT OR REPLACE INTO note(id,data) VALUES(?,?)",arrayOf(n.id,n.encode()))
    }
    private fun mapping(db: SQLiteDatabase, book: String): String? = db.rawQuery("SELECT note FROM reading_link WHERE book=?",arrayOf(book)).use {
        if(it.moveToFirst()) it.getString(0) else null
    }
    private fun <T> transaction(block: (SQLiteDatabase) -> T): T = synchronized(gate) {
        val db=store.writableDatabase
        db.beginTransaction()
        val result=try {
            db.execSQL("CREATE TABLE IF NOT EXISTS reading_link(book TEXT PRIMARY KEY,note TEXT NOT NULL UNIQUE)")
            db.execSQL("CREATE TABLE IF NOT EXISTS reading_receipt(id TEXT PRIMARY KEY)")
            block(db).also { db.setTransactionSuccessful() }
        } finally { db.endTransaction() }
        val next=load()
        if(mutable.value != next) { mutable.value=next; context.contentResolver.notifyChange(Uri.parse(BookNotesWire.URI),null,0) }
        result
    }
    private fun ensure(db: SQLiteDatabase, book: String, title: String): Note {
        val id=mapping(db,book) ?: "readwing-book-$book"
        read(db,id)?.let { return it }
        return Note(id=id,checklist=true,title=title,listKind=BookNotesWire.KIND,readingBookId=book).also {
            save(db,it); db.execSQL("INSERT OR REPLACE INTO reading_link(book,note) VALUES(?,?)",arrayOf(book,id))
        }
    }
    fun call(method: String, input: Bundle): Bundle = transaction { db ->
        val book=requireNotNull(input.getString("book")); require(book.isNotBlank() && book.length <= 256)
        val title=input.getString("title","Book notes")
        require(method in setOf("notesCandidates","notesRead","notesApply","notesLink","notesEnsure")) { "Unknown reading note operation" }
        if(method == "notesCandidates") {
            val candidates=db.rawQuery("SELECT id,data FROM note",null).use { c -> buildList {
                while(c.moveToNext()) {
                    val n=decodeNote(c.getString(0),c.getString(1))
                    if(n.promptTemplate == null && n.id != BooksWire.NOTE_ID && (n.listKind == BookNotesWire.KIND || (!n.checklist && n.listKind == "plain")) &&
                        (n.readingBookId == null || n.readingBookId == book)) add(JSONObject().put("id",n.id).put("title",n.heading))
                }
            } }
            return@transaction Bundle().apply { putInt("version",1); putString("candidates",JSONArray(candidates).toString()) }
        }
        if(method == "notesLink") {
            val id=requireNotNull(input.getString("note")); val target=requireNotNull(read(db,id)) { "This note was removed" }
            require(target.id != BooksWire.NOTE_ID && (target.listKind == BookNotesWire.KIND || (!target.checklist && target.listKind == "plain")) &&
                (target.readingBookId == null || target.readingBookId == book)) { "Choose a note that is not linked to another book" }
            val previous=mapping(db,book)?.let { read(db,it) }
            val migrated=BookNotesWire.merge(target.entries(), emptyList(), previous?.entries().orEmpty())
            save(db,target.withEntries(migrated).copy(checklist=true,listKind=BookNotesWire.KIND,readingBookId=book,
                revision=target.revision+1,updated=System.currentTimeMillis()))
            if(previous != null && previous.id != id) save(db,previous.copy(readingBookId=null))
            db.execSQL("INSERT OR REPLACE INTO reading_link(book,note) VALUES(?,?)",arrayOf(book,id))
        }
        if(method=="notesRead" && mapping(db,book)?.let { read(db,it) }==null) return@transaction Bundle().apply {
            putInt("version",1); putString("title",title); putString("items","[]")
        }
        var note=ensure(db,book,title)
        if(method == "notesApply") {
            val token="$book:${requireNotNull(input.getString("token"))}"
            val seen=db.rawQuery("SELECT 1 FROM reading_receipt WHERE id=?",arrayOf(token)).use { it.moveToFirst() }
            if(!seen) {
                val rows=BookNotesWire.merge(note.entries(),BookNotesWire.decode(input.getString("before","[]")),BookNotesWire.decode(input.getString("after","[]")))
                note=note.withEntries(rows).copy(revision=note.revision+1,updated=System.currentTimeMillis())
                save(db,note); db.execSQL("INSERT INTO reading_receipt(id) VALUES(?)",arrayOf(token))
            }
        }
        require(method in setOf("notesRead","notesApply","notesLink","notesEnsure")) { "Unknown reading note operation" }
        Bundle().apply { putInt("version",1); putString("note",note.id); putString("title",note.heading); putString("items",BookNotesWire.encode(note.entries())) }
    }
    fun edit(before: Note?, desired: Note?, session: String = newId()): Note? = transaction { db ->
        val id=desired?.id ?: requireNotNull(before).id
        val current=read(db,id)
        if(current != null && before != null && desired != null) current.applySuggestionUpdate(before,desired)?.let {
            save(db,it,session); return@transaction it
        }
        if(desired == null) { db.delete("note","id=?",arrayOf(id)); return@transaction null }
        if(current == null && before != null) return@transaction null
        val base=current ?: desired
        val merged=desired.copy(readingBookId=base.readingBookId,listKind=BookNotesWire.KIND,checklist=true,
            items=base.withEntries(BookNotesWire.merge(base.entries(),before?.entries().orEmpty(),desired.entries())).items,
            pinned=if(before?.pinned != desired.pinned) desired.pinned else base.pinned,
            color=if(before?.color != desired.color) desired.color else base.color,
            photos=if(before?.photos != desired.photos) desired.photos else base.photos,
            alwaysContext=if(before?.alwaysContext != desired.alwaysContext) desired.alwaysContext else base.alwaysContext,
            cardView=if(before?.cardView != desired.cardView) desired.cardView else base.cardView,
            overviewOrder=if(before?.overviewOrder != desired.overviewOrder) desired.overviewOrder else base.overviewOrder,
            body=if(before?.body != desired.body) desired.body else base.body,
            title=if(before?.title != desired.title) desired.title else base.title,
            tags=(base.tags - (before?.tags.orEmpty() - desired.tags)) + (desired.tags - before?.tags.orEmpty()),
            revision=base.revision+1,updated=System.currentTimeMillis())
        save(db,merged,session); merged
    }
    companion object {
        private val instances=mutableMapOf<String,ReadingNotesRepository>()
        fun get(context: Context): ReadingNotesRepository = synchronized(instances) {
            instances.getOrPut(context.getDatabasePath("notes.db").absolutePath) { ReadingNotesRepository(if(context is android.app.Activity) context.applicationContext else context) }
        }
    }
}
internal fun Note.entries() = items.map { BookNotesWire.Entry(it.id,it.text,it.passage) }
private fun Note.withEntries(rows: List<BookNotesWire.Entry>) = copy(items=rows.map { CheckItem(id=it.id,text=it.text,passage=it.passage) })
