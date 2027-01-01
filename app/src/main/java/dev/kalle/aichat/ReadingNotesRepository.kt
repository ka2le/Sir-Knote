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
        buildList { while(c.moveToNext()) { val n = decodeNote(c.getString(0),c.getString(1)); if(isSourceNoteKind(n.listKind)) add(n) } }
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
            db.execSQL("CREATE TABLE IF NOT EXISTS podcast_row_files(podcast TEXT NOT NULL,comment TEXT NOT NULL,data TEXT NOT NULL,PRIMARY KEY(podcast,comment))")
            block(db).also { db.setTransactionSuccessful() }
        } finally { db.endTransaction() }
        val next=load()
        if(mutable.value != next) {
            mutable.value=next
            context.contentResolver.notifyChange(Uri.parse(BookNotesWire.URI),null,0)
            context.contentResolver.notifyChange(Uri.parse(PodcastNotesWire.URI),null,0)
        }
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
        require(method in setOf("notesCandidates","notesRead","notesApply","notesApplyChecked","notesLink","notesEnsure")) { "Unknown reading note operation" }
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
            putInt("version",1); putBoolean("checkedText",true); putString("title",title); putString("items","[]")
        }
        var note=ensure(db,book,title)
        var conflict = false
        if(method == "notesApply" || method == "notesApplyChecked") {
            val token="$book:${requireNotNull(input.getString("token"))}"
            val seen=db.rawQuery("SELECT 1 FROM reading_receipt WHERE id=?",arrayOf(token)).use { it.moveToFirst() }
            val rejected = "conflict:$token"
            conflict = db.rawQuery("SELECT 1 FROM reading_receipt WHERE id=?",arrayOf(rejected)).use { it.moveToFirst() }
            if(!seen && !conflict) {
                val before = BookNotesWire.decode(input.getString("before","[]"))
                val after = BookNotesWire.decode(input.getString("after","[]"))
                val current = note.entries()
                val old = before.associateBy { it.id }
                val remote = current.associateBy { it.id }
                conflict = method == "notesApplyChecked" && after.any { row ->
                    val prior = old[row.id]
                    (prior == null || prior.text != row.text) && remote[row.id]?.text != prior?.text
                }
                if (conflict) {
                    db.execSQL("INSERT INTO reading_receipt(id) VALUES(?)",arrayOf(rejected))
                } else {
                    val rows=BookNotesWire.merge(current,before,after)
                    note=note.withEntries(rows).rebaseFiles(note).copy(revision=note.revision+1,updated=System.currentTimeMillis())
                    save(db,note); db.execSQL("INSERT INTO reading_receipt(id) VALUES(?)",arrayOf(token))
                }
            }
        }
        require(method in setOf("notesRead","notesApply","notesApplyChecked","notesLink","notesEnsure")) { "Unknown reading note operation" }
        Bundle().apply { putInt("version",1); putBoolean("checkedText",true); putBoolean("conflict",conflict); putString("note",note.id); putString("title",note.heading); putString("items",BookNotesWire.encode(note.entries())) }
    }
    fun podcastCall(method: String, input: Bundle): Bundle = transaction { db ->
        require(method in setOf("notesRead", "notesApply", "notesEnsure", "notesClipStatus", "notesClipCommit")) { "Unknown podcast note operation" }
        val podcast = requireNotNull(input.getString("podcast"))
        require(podcast.isNotBlank() && podcast.length <= 256)
        val title = input.getString("title", "Podcast notes").take(10_000)
        // A separate namespace keeps podcast and book identities independent.
        val key = "podcast:$podcast"
        val id = mapping(db, key) ?: "buds-podcast-$podcast"
        var note = read(db, id)
        if (method == "notesClipStatus" || method == "notesClipCommit") {
            val comment = requireNotNull(input.getString("comment"))
            require(comment.isNotBlank() && comment.length <= 256)
            val token = "$key:clip:$comment"
            val seen = db.rawQuery("SELECT 1 FROM reading_receipt WHERE id=?", arrayOf(token)).use { it.moveToFirst() }
            val row = note?.items?.find { it.id == comment && it.podcastPosition != null }
            if (method == "notesClipCommit" && !seen) {
                require(note != null && note.podcastId == podcast && row != null) { "This podcast note was removed" }
                val files = NoteFileStore(context)
                val source = files.incoming(podcast, comment)
                require(source.isFile && source.length() in 1..NoteFileStore.MAX_BYTES) { "The podcast audio clip is incomplete" }
                val extractor = android.media.MediaExtractor()
                try {
                    extractor.setDataSource(source.absolutePath)
                    require((0 until extractor.trackCount).any { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }) { "The podcast clip has no audio" }
                } finally { extractor.release() }
                val file = source.inputStream().use { files.import(it, input.getString("filename", "podcast-clip.m4a"), "audio/mp4",
                    FileInsertion("item:$comment", row.text.length), java.util.UUID.nameUUIDFromBytes(token.toByteArray()).toString()) }
                note = rememberPodcastFiles(db, note, note.copy(files = note.files.filterNot { it.id == file.id } + file, revision = note.revision + 1, updated = System.currentTimeMillis()))
                save(db, note)
                db.execSQL("INSERT INTO reading_receipt(id) VALUES(?)", arrayOf(token))
                source.delete()
            }
            return@transaction Bundle().apply {
                putInt("version", 1); putBoolean("done", seen || method == "notesClipCommit"); putBoolean("exists", row != null)
            }
        }
        if (note == null && method == "notesRead") return@transaction Bundle().apply {
            putInt("version", 1); putString("items", "[]")
        }
        if (note == null) {
            note = Note(id = id, checklist = true, title = title, listKind = PodcastNotesWire.KIND, podcastId = podcast)
            save(db, note)
            db.execSQL("INSERT OR REPLACE INTO reading_link(book,note) VALUES(?,?)", arrayOf(key, id))
        }
        require(note.listKind == PodcastNotesWire.KIND && note.podcastId == podcast) { "Podcast list identity changed" }
        if (method == "notesApply") {
            val receipt = requireNotNull(input.getString("token"))
            require(receipt.isNotBlank() && receipt.length <= 256)
            val token = "$key:$receipt"
            val seen = db.rawQuery("SELECT 1 FROM reading_receipt WHERE id=?", arrayOf(token)).use { it.moveToFirst() }
            if (!seen) {
                val rows = PodcastNotesWire.merge(note.podcastEntries(), PodcastNotesWire.decode(input.getString("before", "[]")),
                    PodcastNotesWire.decode(input.getString("after", "[]")))
                note = rememberPodcastFiles(db, note, note.withPodcastEntries(rows).rebaseFiles(note).copy(revision = note.revision + 1, updated = System.currentTimeMillis()))
                save(db, note)
                db.execSQL("INSERT INTO reading_receipt(id) VALUES(?)", arrayOf(token))
            }
        }
        Bundle().apply {
            putInt("version", 1); putString("note", note.id); putString("title", note.heading)
            putString("items", PodcastNotesWire.encode(note.podcastEntries()))
        }
    }
    fun requirePodcastComment(podcast: String, comment: String) = transaction { db ->
        require(podcast.isNotBlank() && podcast.length <= 256 && comment.isNotBlank() && comment.length <= 256)
        val note = mapping(db, "podcast:$podcast")?.let { read(db, it) }
        require(note?.podcastId == podcast && note.items.any { it.id == comment && it.podcastPosition != null }) { "This podcast note was removed" }
    }
    private fun rememberPodcastFiles(db: SQLiteDatabase, before: Note, after: Note): Note {
        val podcast = after.podcastId ?: return after
        if (after.listKind != PodcastNotesWire.KIND) return after
        val oldIds = before.items.map { it.id }.toSet()
        val ids = after.items.map { it.id }.toSet()
        // A row's explicit deletion retains its complete object for Undo. Removing a file
        // while the row remains replaces this archive, so a later row Undo cannot revive it.
        before.items.forEach { row ->
            val files = (if (row.id in ids) after else before).files.filter { it.field == "item:${row.id}" }
            val previousFiles = before.files.filter { it.field == "item:${row.id}" }
            if (files.isEmpty() && previousFiles.isEmpty() || row.id in ids && files == previousFiles) return@forEach
            db.execSQL("INSERT OR REPLACE INTO podcast_row_files(podcast,comment,data) VALUES(?,?,?)",
                arrayOf(podcast, row.id, JSONArray(files.map { it.json() }).toString()))
        }
        val restored = after.items.filter { it.id !in oldIds }.flatMap { row ->
            db.rawQuery("SELECT data FROM podcast_row_files WHERE podcast=? AND comment=?", arrayOf(podcast,row.id)).use { cursor ->
                if (!cursor.moveToFirst()) emptyList() else noteFiles(JSONArray(cursor.getString(0)))
                    .filter { NoteFileStore(context).file(it).isFile }.map { it.copy(field = "item:${row.id}", offset = it.offset.coerceIn(0,row.text.length)) }
            }
        }
        return after.copy(files = after.files + restored.filter { file -> after.files.none { it.id == file.id } })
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
        val merged=desired.copy(readingBookId=base.readingBookId,podcastId=base.podcastId,listKind=base.listKind,checklist=true,
            items=if(base.listKind == PodcastNotesWire.KIND)
                base.withPodcastEntries(PodcastNotesWire.merge(base.podcastEntries(),before?.podcastEntries().orEmpty(),desired.podcastEntries())).items
                else base.withEntries(BookNotesWire.merge(base.entries(),before?.entries().orEmpty(),desired.entries())).items,
            pinned=if(before?.pinned != desired.pinned) desired.pinned else base.pinned,
            color=if(before?.color != desired.color) desired.color else base.color,
            photos=if(before?.photos != desired.photos) desired.photos else base.photos,
            files=mergeNoteFiles(base.files,before?.files.orEmpty(),desired.files),
            alwaysContext=if(before?.alwaysContext != desired.alwaysContext) desired.alwaysContext else base.alwaysContext,
            cardView=if(before?.cardView != desired.cardView) desired.cardView else base.cardView,
            overviewOrder=if(before?.overviewOrder != desired.overviewOrder) desired.overviewOrder else base.overviewOrder,
            body=if(before?.body != desired.body) desired.body else base.body,
            title=if(before?.title != desired.title) desired.title else base.title,
            tags=(base.tags - (before?.tags.orEmpty() - desired.tags)) + (desired.tags - before?.tags.orEmpty()),
            revision=base.revision+1,updated=System.currentTimeMillis())
        val known = (before?.files.orEmpty() + desired.files).map { it.id }.toSet()
        val rebased = merged.copy(files = merged.files.mapNotNull { file ->
            val text = merged.fieldText(file.field) ?: return@mapNotNull null
            if (file.id in known) file.copy(offset = file.offset.coerceIn(0, text.length))
            else file.copy(offset = rebaseFileOffset(file.offset, base.fieldText(file.field).orEmpty(), text))
        })
        val complete = rememberPodcastFiles(db,base,rebased)
        save(db,complete,session); complete
    }
    companion object {
        private val instances=mutableMapOf<String,ReadingNotesRepository>()
        fun get(context: Context): ReadingNotesRepository = synchronized(instances) {
            instances.getOrPut(context.getDatabasePath("notes.db").absolutePath) { ReadingNotesRepository(if(context is android.app.Activity) context.applicationContext else context) }
        }
    }
}
internal fun Note.entries() = items.map { BookNotesWire.Entry(it.id, it.text, it.passage, it.appMeta(READWING_META)) }
internal fun Note.withEntries(rows: List<BookNotesWire.Entry>): Note {
    val existing = items.associateBy { it.id }
    return copy(items = rows.map { row ->
        (existing[row.id] ?: CheckItem(id = row.id)).withAppMeta(READWING_META, row.meta)
            .copy(text = row.text, passage = row.passage)
    })
}
