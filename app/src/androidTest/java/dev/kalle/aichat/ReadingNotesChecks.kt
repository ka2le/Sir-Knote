package dev.kalle.aichat

import android.content.Context
import android.os.Bundle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray

internal fun checkReadingNotes(context: Context, check: (String,Boolean)->Unit) = runBlocking {
    val repository=ReadingNotesRepository.get(context)
    fun call(method: String, book: String="book-a",extra: Bundle=Bundle()): Bundle {
        extra.putString("book",book); extra.putString("title","The book"); return repository.call(method,extra)
    }
    fun rows(book: String="book-a")=BookNotesWire.decode(call("notesRead",book).getString("items","[]"))
    val p=BookNotesWire.Passage(1,40,49,"the quote",12,38.2)
    val a=BookNotesWire.Entry("a","One thought",p)
    fun apply(token: String,before: List<BookNotesWire.Entry>,after: List<BookNotesWire.Entry>) = call("notesApply",extra=Bundle().apply {
        putString("token",token); putString("before",BookNotesWire.encode(before)); putString("after",BookNotesWire.encode(after))
    })
    check("Reading a book without comments does not create an empty note",call("notesRead").getString("note")==null)
    val noteId=apply("first",emptyList(),listOf(a)).getString("note")!!
    check("First thought creates and links one note",call("notesRead").getString("note")==noteId && rows()==listOf(a))
    apply("first",emptyList(),listOf(a))
    check("Retries create neither a second note nor a second comment",rows()==listOf(a))
    val current=NoteStore(context).use { it.load().first.single { it.id==noteId } }
    val customized=repository.edit(current,current.copy(title="My thoughts",pinned=true,color=0xFF8FBFF7,tags=setOf("Idea")))!!
    val b=a.copy(id="b",text="A second thought")
    apply("second",listOf(a),listOf(a,b))
    val refreshed=NoteStore(context).use { it.load().first.single { it.id==noteId } }
    check("Reader comments preserve Sir Knote metadata",refreshed.title==customized.title && refreshed.pinned && refreshed.color==customized.color && refreshed.tags==customized.tags)
    repository.edit(refreshed,refreshed.copy(items=refreshed.items.filterNot { it.id=="a" }))
    apply("stale",listOf(a,b),listOf(a.copy(text="stale"),b))
    check("A stale reader edit does not revive a deleted thought",rows().map { it.id }==listOf("b"))
    val plain=Note(checklist=false,title="Existing note",body="Keep this text",tags=setOf("Idea"),pinned=true,color=0xFFFFCA79)
    NoteStore(context).use { it.write(listOf(NoteChange(plain.id,plain)),emptyList()) }
    val candidates=JSONArray(call("notesCandidates").getString("candidates"))
    check("Chooser exposes an existing text note",(0 until candidates.length()).any { candidates.getJSONObject(it).getString("id")==plain.id })
    call("notesLink",extra=Bundle().apply { putString("note",plain.id) })
    val linked=NoteStore(context).use { it.load().first.single { it.id==plain.id } }
    check("Linking keeps body, title, tags, pin and colour",linked.body==plain.body && linked.title==plain.title && linked.tags==plain.tags && linked.pinned && linked.color==plain.color)
    check("Linking carries comments and anchors into the chosen note",linked.items.single().passage==p && linked.items.single().text==b.text && rows()==listOf(b))
    val detached=NoteStore(context).use { it.load().first.single { it.id==noteId } }
    check("Previous note remains available as an unlinked copy",detached.readingBookId==null)
    val rejected=runCatching { call("notesLink","book-b",Bundle().apply { putString("note",plain.id) }) }.isFailure
    check("One note cannot be linked to two different books",rejected)
    check("Book type and passage survive stored-note decoding",linked.noteType==NoteType.BOOK && linked.effectiveKind()==BookNotesWire.KIND && linked.readingBookId=="book-a")
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    val controller=NotesController(context,scope,Inference(context))
    try {
        withTimeout(6000) { controller.ui.first { it.ready && it.notes.any { n->n.id==plain.id } } }
        withContext(Dispatchers.Main) { controller.openBookNote(plain.id,"b"); controller.item(plain.id,"b") { it.copy(text="Changed in Sir Knote") } }
        check("Ordinary editor writes through the transaction owner",rows().single().text=="Changed in Sir Knote")
        val undo = Bundle().apply {
            putString("token","stale-recovery")
            putString("before",BookNotesWire.encode(listOf(b)))
            putString("after",BookNotesWire.encode(listOf(b.copy(text="Recovered"))))
        }
        check("Checked recovery preserves a later companion edit and its passage",
            call("notesApplyChecked",extra=undo).getBoolean("conflict") &&
                rows().single() == b.copy(text="Changed in Sir Knote"))
        apply("return-to-original",rows(),listOf(b))
        check("Rejected recovery stays rejected when its expected text returns",
            call("notesApplyChecked",extra=undo).getBoolean("conflict") && rows()==listOf(b))
        val now=rows(); val c=a.copy(id="c",text="New remote thought")
        apply("third",now,now+c)
        withTimeout(6000) { controller.ui.first { it.openNote?.items?.any { row->row.id=="c" }==true } }
        check("An open editor receives a new reader comment",controller.ui.value.openNote!!.items.any { it.id=="c" })
    } finally { withContext(Dispatchers.Main) { controller.close() }; scope.cancel() }
}
