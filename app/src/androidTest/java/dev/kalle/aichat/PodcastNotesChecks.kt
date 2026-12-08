package dev.kalle.aichat

import android.content.Context
import android.os.Bundle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal fun checkPodcastNotes(context: Context, check: (String, Boolean) -> Unit) = runBlocking {
    val repository = ReadingNotesRepository.get(context)
    fun call(method: String, podcast: String = "show-a", extras: Bundle = Bundle()) = repository.podcastCall(method, extras.apply {
        putString("podcast", podcast); putString("title", "Podcast title")
    })
    fun rows() = PodcastNotesWire.decode(call("notesRead").getString("items", "[]"))
    fun apply(token: String, before: List<PodcastNotesWire.Entry>, after: List<PodcastNotesWire.Entry>) = call("notesApply", extras = Bundle().apply {
        putString("token", token); putString("before", PodcastNotesWire.encode(before)); putString("after", PodcastNotesWire.encode(after))
    })
    val a = PodcastNotesWire.Entry("a", "First thought", PodcastNotesWire.Position("episode-12", "A title", 92_345, 12, 2))
    val b = a.copy(id = "b", position = a.position.copy(episodeId = "episode-13", episodeNumber = 13, published = 100))
    check("Reading an unlinked podcast creates no empty list", call("notesRead").getString("note") == null)
    val id = apply("first", emptyList(), listOf(a)).getString("note")!!
    apply("first", emptyList(), listOf(a))
    check("Retry receipts prevent duplicate comments and lists", rows() == listOf(a) && call("notesEnsure").getString("note") == id)
    val original = NoteStore(context).use { it.load().first.single { n -> n.id == id } }
    val custom = repository.edit(original, original.copy(title = "My renamed podcast", pinned = true, color = 0xFF8FBFF7, tags = setOf("Idea")))!!
    apply("second", listOf(a), listOf(a, b))
    val updated = NoteStore(context).use { it.load().first.single { n -> n.id == id } }
    check("All episodes share one list without changing its metadata", updated.items.size == 2 && updated.title == custom.title && updated.pinned && updated.color == custom.color && updated.tags == custom.tags)
    check("Other podcasts have separate lists", call("notesEnsure", "show-b").getString("note") != id)
    check("Podcast source identity and positions round-trip", updated.podcastId == "show-a" && updated.noteType == NoteType.PODCAST && updated.items.first().podcastPosition == a.position)
    repository.edit(updated, updated.copy(items = updated.items.filterNot { it.id == "a" }))
    apply("stale", listOf(a, b), listOf(a.copy(text = "Stale typing"), b))
    check("Stale typing cannot restore a deleted comment", rows() == listOf(b))
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val controller = NotesController(context, scope, Inference(context))
    try {
        withTimeout(6000) { controller.ui.first { it.ready && it.notes.any { n -> n.id == id } } }
        withContext(Dispatchers.Main) { controller.openBookNote(id, "b"); controller.item(id, "b") { it.copy(text = "Edited in Sir Knote") } }
        check("Sir Knote edits commit through the shared transaction owner", rows().single().text == "Edited in Sir Knote")
        val now = rows(); val c = a.copy(id = "c", text = "New thought from Buds")
        apply("third", now, now + c)
        withTimeout(6000) { controller.ui.first { it.openNote?.items?.any { row -> row.id == "c" } == true } }
        check("The open list receives Buds additions without reopening", controller.ui.value.openNote!!.items.size == 2)
        check("Editing keeps the exact episode anchor", rows().single { it.id == "b" }.position == b.position)
    } finally { withContext(Dispatchers.Main) { controller.close() }; scope.cancel() }
}
