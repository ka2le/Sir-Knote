package dev.kalle.aichat

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal fun checkBooksConnection(context: Context, check: (String, Boolean) -> Unit) = runBlocking {
    val repository = BooksRepository.get(context)
    val original = listOf(BooksWire.Row("book-a", "Piranesi", true), BooksWire.Row("book-b", "Earthsea"))
    val migrated = repository.connect("install", original)!!
    check("Migration keeps item IDs, checks and order", migrated.rows() == original)
    check("Linked note has a persistent special type and its own tag", migrated.effectiveKind() == BooksWire.KIND && migrated.tags == setOf("Books"))
    check("Repeated connection does not duplicate the migrated list", repository.connect("install", original)!!.rows() == original)
    val customized = repository.edit(migrated, migrated.copy(title = "Next books", color = 0xFF8FBFF7, pinned = true))!!
    val changed = original.map { if (it.id == "book-b") it.copy(text = "A Wizard of Earthsea") else it }
    val remote = repository.apply("rename", original, changed)!!
    check("Readwing edits preserve Sir Knote title, color, tag and pin", remote.title == customized.title && remote.color == customized.color && remote.pinned && remote.tags == customized.tags)
    val stale = remote
    val marked = repository.edit(remote, remote.copy(items = remote.items.map { if (it.id == "book-b") it.copy(checked = true) else it }))!!
    val edited = repository.apply("stale-text", stale.rows(), stale.rows().map { if (it.id == "book-b") it.copy(text = "Earthsea cycle") else it })!!
    check("Stale text edits preserve a concurrent checkbox change", edited.items.last().checked && edited.items.last().text == "Earthsea cycle")
    check("Successful operation replay does not undo newer changes", repository.apply("rename", original, changed) == edited)

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val controller = NotesController(context, scope, Inference(context))
    try {
        withTimeout(6000) { controller.ui.first { it.ready && it.notes.any { n -> n.id == BooksWire.NOTE_ID } } }
        withContext(Dispatchers.Main) {
            controller.open(BooksWire.NOTE_ID)
            controller.item(BooksWire.NOTE_ID, "book-b") { it.copy(text = "Edited in Sir Knote") }
        }
        check("Existing Sir Knote controller writes to the provider's source", repository.read()!!.items.last().text == "Edited in Sir Knote")
        val current = repository.read()!!
        val extra = BooksWire.Row("reader-added", "The Dispossessed")
        repository.apply("external-add", current.rows(), current.rows() + extra)
        withTimeout(6000) { controller.ui.first { it.openNote?.items?.any { row -> row.id == extra.id } == true } }
        check("An open Sir Knote editor receives external additions", controller.ui.value.openNote!!.items.any { it.id == extra.id })
        withContext(Dispatchers.Main) { controller.metadata(BooksWire.NOTE_ID) { it.copy(pinned = false, color = 0xFFFFCA79) } }
        check("Metadata changes retain externally added rows", repository.read()!!.items.any { it.id == extra.id } && !repository.read()!!.pinned)
        withContext(Dispatchers.Main) {
            controller.item(BooksWire.NOTE_ID, "book-b") { it.copy(checked = false) }
            controller.undo()
        }
        check("Sir Knote Undo uses the same shared writer", repository.read()!!.items.first { it.id == "book-b" }.checked)
        val beforeDelete = repository.read()!!
        repository.edit(beforeDelete, null)
        repository.apply("stale-after-delete", beforeDelete.rows(), beforeDelete.rows().map { it.copy(text = it.text + "!") })
        check("A stale editor does not resurrect a deleted list", repository.read() == null)
        check("Migration is remembered even after list deletion", repository.connect("install", original) == null)
        repository.apply("new-after-delete", beforeDelete.rows(), beforeDelete.rows() + BooksWire.Row("new", "New book"))
        check("Adding after deletion creates only the new occurrence", repository.read()!!.items.map { it.id } == listOf("new"))
        check("Special type survives stored-note decoding", NoteStore(context).use { it.load().first.single { n -> n.id == BooksWire.NOTE_ID }.listKind } == BooksWire.KIND)
    } finally { withContext(Dispatchers.Main) { controller.close() }; scope.cancel() }
}
