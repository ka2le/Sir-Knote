package dev.kalle.aichat

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

internal data class NotesUi(
    val ready: Boolean = false, val notes: List<Note> = emptyList(), val catalog: List<NoteTag> = starterTags,
    val editor: String? = null, val tagging: String? = null, val failed: Map<String, String> = emptyMap(),
    val importing: Set<String> = emptySet(), val error: String? = null,
    val systemPrompt: String = "", val focusNew: String? = null, val creating: Boolean = false,
    val history: NoteHistory = NoteHistory(),
    val lastTagged: String? = null,
    val match: NoteMatch? = null, val returnTo: String? = null, val tagsRequest: String? = null,
    val summariesOnly: Boolean = false,
    val sort: NoteSort = NoteSort.MANUAL, val discovering: Set<String> = emptySet(),
    val defaultStoreOrderId: String? = null,
) {
    val storeOrders get() = StoreOrders(notes, defaultStoreOrderId)
    val openNote get() = notes.find { it.id == editor }
    val undo get() = history.undo
    val redo get() = history.redo
}
internal data class NoteUndo(val label: String, val before: List<Note>, val afterIds: Set<String>, val editKey: String? = null,
                             val overview: Boolean = false, val retagging: Boolean = false, val sort: NoteSort? = null,
                             val tagId: String? = null, val movedId: String? = null)

private data class Save(val change: NoteChange? = null, val tag: NoteTag? = null, val related: List<NoteChange> = emptyList(),
                        val deletedTag: String? = null, val flushed: CompletableDeferred<Unit>? = null)

internal class NotesController(private val context: Context, private val scope: CoroutineScope, private val inference: Inference) {
    private val store = NoteStore(context)
    private val books by lazy { BooksRepository.get(context) }
    private val reading by lazy { ReadingNotesRepository.get(context) }
    private val food = FoodConnection.get(context)
    internal val writerFinished = CompletableDeferred<Unit>()
    internal val isClosing get() = closed
    private val prompts = PromptSettings(context)
    private val overviewPrefs = context.getSharedPreferences("notes_overview", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(NotesUi(summariesOnly = overviewPrefs.getBoolean("summariesOnly", false),
        defaultStoreOrderId = overviewPrefs.getString("defaultStoreOrderId", null),
        sort = NoteSort.entries.find { it.name == overviewPrefs.getString("sort", "") } ?: NoteSort.MANUAL))
    val ui = mutable.asStateFlow()
    private val writes = Channel<Save>(Channel.UNLIMITED)
    private var model: ModelFile? = null
    private var chatBusy = true
    private var preparationAllowed = true
    private var stop: StopRequest? = null
    private var forcedTag: String? = null
    private var keepLinks: Set<String>? = emptySet()
    private var browsing: List<String>? = null
    @Volatile private var closed = false
    private var booksObserver: Job? = null
    private var versionSession = newId()

    init {
        scope.launch {
            ui.first { it.ready }
            reading.state.collect { linked ->
                mutable.update { state ->
                    val ids=linked.map { it.id }.toSet() + state.notes.filter { isSourceNoteKind(it.listKind) }.map { it.id }
                    val changed=state.notes.filter { it.id in ids } != linked
                    state.copy(notes=state.notes.filterNot { it.id in ids } + linked,
                        editor=state.editor?.takeUnless { it in ids && linked.none { n -> n.id == it } },
                        history=if (changed) state.history.withoutContentChanges(ids) else state.history)
                }
            }
        }
        booksObserver = scope.launch {
            ui.first { it.ready }
            books.state.collect { snapshot ->
                mutable.update { state ->
                    val old = state.notes.find { it.id == BooksWire.NOTE_ID }
                    val next = snapshot.note
                    val differentContent = old?.copy(revision = next?.revision ?: 0, updated = next?.updated ?: 0) != next
                    val tag = snapshot.tag?.takeIf { it.name in next?.tags.orEmpty() && state.catalog.none { known -> known.id == it.id } }
                    state.copy(notes = state.notes.filterNot { it.id == BooksWire.NOTE_ID } + listOfNotNull(next),
                        catalog = state.catalog + listOfNotNull(tag),
                        editor = state.editor?.takeUnless { it == BooksWire.NOTE_ID && next == null },
                        history = if (differentContent) state.history.withoutContentChanges(setOf(BooksWire.NOTE_ID)) else state.history)
                }
            }
        }
        // Drain accepted edits, including the final edit when the activity closes.
        CoroutineScope(Dispatchers.IO).launch {
            try {
                food.open(this@NotesController) {
                    val (notes, tags) = store.load()
                    withContext(Dispatchers.Main.immediate) {
                        mutable.update { it.copy(notes = notes, catalog = tags, ready = true,
                            systemPrompt = prompts.system(PromptMode.TAGS, notes, tags)) }
                        schedule()
                    }
                }
                while (true) {
                    val batch = mutableListOf(writes.receiveCatching().getOrNull() ?: break)
                    while (true) {
                        while (true) batch.add(writes.tryReceive().getOrNull() ?: break)
                        try {
                            store.write(batch.flatMap { listOfNotNull(it.change) + it.related }, batch.mapNotNull { it.tag },
                                batch.mapNotNull { it.deletedTag }.toSet())
                            batch.forEach { it.flushed?.complete(Unit) }
                            break
                        } catch (e: Exception) {
                            batch.forEach { it.flushed?.completeExceptionally(e) }
                            report("Could not save notes: ${e.localizedMessage}")
                            if (closed) return@launch
                            delay(2000)
                        }
                    }
                }
            } catch (e: Exception) { report("Could not open notes: ${e.localizedMessage}") }
            finally {
                writes.close()
                while (true) {
                    val pending = writes.tryReceive().getOrNull() ?: break
                    pending.flushed?.completeExceptionally(IllegalStateException("Notes closed before the changes were saved."))
                }
                writerFinished.complete(Unit)
                store.close()
                food.detach(this@NotesController)
            }
        }
    }

    // Called on main, just like local edits. No suspension between validating and queuing.
    internal fun acceptFoodChange(before: Note?, next: Note): Deferred<Unit>? {
        if (closed || find(next.id) != before) return null
        val flushed = CompletableDeferred<Unit>()
        check(writes.trySend(Save(NoteChange(next.id, next), flushed = flushed)).isSuccess)
        mutable.update { state ->
            val notes = if (before == null) listOf(next) + state.notes
                else state.notes.map { if (it.id == next.id) next else it }
            state.copy(notes = notes, history = state.history.without(setOf(next.id)),
                failed = state.failed - next.id, match = state.match.takeUnless { state.editor == next.id })
        }
        if (mutable.value.tagging == next.id) stop?.stop()
        if (next.alwaysContext) refreshPrompt()
        return flushed
    }

    // Linked-note edits commit through the same transaction path as Readwing; ordinary notes retain their queued writer.
    private fun save(request: Save): Map<String, Note?> {
        val grouped = request.copy(change = request.change?.let { if (it.id == mutable.value.editor) it.copy(session = versionSession) else it },
            related = request.related.map { if (it.id == mutable.value.editor) it.copy(session = versionSession) else it })
        val changes = listOfNotNull(grouped.change) + grouped.related
        val linked = changes.filter { it.id == BooksWire.NOTE_ID || it.note?.listKind?.let(::isSourceNoteKind) == true || find(it.id)?.listKind?.let(::isSourceNoteKind) == true }
        val committed = linked.associate { change ->
            val actual = if(change.id == BooksWire.NOTE_ID) books.edit(find(change.id), change.note, change.session) else reading.edit(find(change.id), change.note, change.session)
            mutable.update { state -> state.copy(notes = state.notes.filterNot { it.id == change.id } + listOfNotNull(actual)) }
            change.id to actual
        }
        val linkedIds=linked.map { it.id }.toSet()
        val remaining = grouped.copy(change = grouped.change?.takeUnless { it.id in linkedIds },
            related = grouped.related.filterNot { it.id in linkedIds })
        if (remaining.change != null || remaining.related.isNotEmpty() || remaining.tag != null || remaining.deletedTag != null)
            writes.trySend(remaining)
        return committed
    }

    private fun report(message: String) = mutable.update { it.copy(error = message) }
    fun clearError() = mutable.update { it.copy(error = null) }
    fun collapsedSections(id: String): Set<String> =
        overviewPrefs.getStringSet("collapsed:$id", emptySet()).orEmpty()
    fun saveCollapsedSections(id: String, sections: Set<String>) {
        overviewPrefs.edit().putStringSet("collapsed:$id", sections.ifEmpty { null }).apply()
    }
    fun showsBoxSections(note: Note) = overviewPrefs.getBoolean("boxSections:${note.id}", note.isMovingBoxes)
    fun showBoxSections(id: String, show: Boolean) {
        overviewPrefs.edit().putBoolean("boxSections:$id", show).apply()
    }
    fun showSummaries(visible: Boolean) {
        overviewPrefs.edit().putBoolean("summariesOnly", visible).apply()
        mutable.update { it.copy(summariesOnly = visible) }
    }
    fun sortOverview(sort: NoteSort) {
        overviewPrefs.edit().putString("sort", sort.name).apply()
        mutable.update { it.copy(sort = sort) }
    }
    fun setDefaultStoreOrder(id: String) {
        if (mutable.value.storeOrders.routes.none { it.id == id }) return
        overviewPrefs.edit().putString("defaultStoreOrderId", id).apply()
        mutable.update { it.copy(defaultStoreOrderId = id) }
    }
    fun discoverTags(ids: List<String>) {
        val eligible = mutable.value.notes.filter { it.id in ids && it.hasContent && canTag(it) }.map { it.id }.toSet()
        if (eligible.isEmpty()) return
        mutable.update { it.copy(discovering = it.discovering + eligible, failed = it.failed - eligible) }
        schedule()
    }
    fun image(photo: Photo) = store.image(photo)
    fun checkpointVersions() { versionSession = newId() }
    suspend fun versions(id: String): List<NoteVersion> {
        check(!closed) { "Notes are closed. Reopen the note to load its history." }
        val flushed = CompletableDeferred<Unit>()
        writes.send(Save(flushed = flushed))
        flushed.await()
        return withContext(Dispatchers.IO) { NoteStore(context).use { it.versions(id) } }
    }
    fun editSummary(id: String, value: String) {
        val before = find(id) ?: return
        if (before.summary == value) return
        replace(before.copy(summary = value, summaryRevision = before.revision, summaryManual = true))
        mutable.update { it.copy(history = it.history.record(NoteUndo("Summary edited", listOf(before), setOf(id), "summary:$id:$versionSession"))) }
        if (mutable.value.tagging == id) stop?.stop()
    }
    private fun find(id: String) = mutable.value.notes.find { it.id == id }

    fun refreshPrompt() {
        if (!mutable.value.ready) return
        stop?.stop()
        mutable.update { it.copy(systemPrompt = prompts.system(PromptMode.TAGS, it.notes, it.catalog), failed = emptyMap()) }
        schedule()
    }
    fun focused(id: String) = mutable.update { if (it.focusNew == id) it.copy(focusNew = null) else it }

    fun useRuntime(selected: ModelFile?, busy: Boolean, allowPreparation: Boolean = true) {
        if (selected != model || busy || !allowPreparation) stop?.stop()
        if (selected != model) mutable.update { it.copy(failed = emptyMap()) }
        model = selected
        chatBusy = busy
        preparationAllowed = allowPreparation
        schedule()
    }

    fun useKeepLinks(ids: Set<String>?) {
        if (keepLinks == ids) return
        keepLinks = ids
        mutable.value.tagging?.let(::find)?.takeUnless(::canTag)?.let { stop?.stop() }
        forcedTag?.let(::find)?.takeUnless(::canTag)?.let { forcedTag = null }
        schedule()
    }

    // While Keep links load, preserve tags on lists that might already be linked.
    private fun canTag(note: Note) = note.allowsAutoTag(keepLinks?.contains(note.id) ?: true)
    private fun canPrepare(note: Note) = note.promptTemplate == null &&
        (note.needsSummary || (note.needsTags && canTag(note)) ||
            (note.id in mutable.value.discovering && note.hasContent && canTag(note)))

    fun create(list: Boolean, tagIds: Set<String> = emptySet()) {
        if (!mutable.value.ready) return
        leave()
        stop?.stop()
        val inherited = mutable.value.catalog.filter { it.id in tagIds }.map { it.name }.toSet()
        val note = Note(checklist = list, items = if (list) listOf(CheckItem()) else emptyList(),
            tags = inherited)
        mutable.update { it.copy(notes = listOf(note) + it.notes, editor = note.id, focusNew = note.id, creating = true, history = NoteHistory()) }
        browsing = mutable.value.notes.sortedByDescending { it.updated }.map { it.id }
    }
    fun open(id: String, query: String = "") {
        if (find(id) == null) return
        if (mutable.value.editor != id) { leave(); checkpointVersions() }
        browsing = mutable.value.notes.sortedByDescending { it.updated }.map { it.id }
        stop?.stop() // Opening any note takes priority over background model work.
        // Keep this note's history when reopening it, without exposing actions for another note.
        mutable.update { it.copy(editor = id, focusNew = null, creating = false, history = it.history.forNote(id),
            match = find(id)?.findMatch(query), returnTo = null) }
    }
    fun openBookNote(id: String, comment: String?) {
        open(id)
        if(comment!=null && find(id)?.items?.any { it.id==comment }==true)
            mutable.update { it.copy(match=NoteMatch("item:$comment",0,0)) }
    }
    fun openRoute(id: String) {
        val parent = mutable.value.editor ?: return
        val route = mutable.value.storeOrders.routes.find { it.id == id } ?: return
        if (find(id) == null) {
            val saved = route.copy(updated = System.currentTimeMillis(), revision = 1)
            save(Save(NoteChange(id, saved)))
            mutable.update { it.copy(notes = listOf(saved) + it.notes) }
        }
        open(id)
        mutable.update { it.copy(returnTo = parent) }
    }
    fun back() {
        val parent = mutable.value.returnTo
        if (parent != null && find(parent) != null) open(parent) else leave(returnToGrid = true)
    }
    fun showTags(id: String) {
        if (mutable.value.editor != id) open(id)
        mutable.update { it.copy(tagsRequest = id) }
    }
    fun tagsShown() = mutable.update { it.copy(tagsRequest = null) }
    fun swipeTarget(newer: Boolean): Note? {
        val state = mutable.value
        val order = navigationOrder(browsing, state.notes.sortedByDescending { it.updated }.map { it.id })
        val index = order.indexOf(state.editor)
        return order.getOrNull(index + if (newer) -1 else 1)?.let(::find)
    }
    fun canSwipe(newer: Boolean) = mutable.value.openNote != null &&
        (swipeTarget(newer) != null || (newer && mutable.value.openNote!!.hasContent))
    fun swipe(newer: Boolean) {
        val current = mutable.value.openNote ?: return
        val order = navigationOrder(browsing, mutable.value.notes.sortedByDescending { it.updated }.map { it.id })
        val index = order.indexOf(current.id)
        if (index < 0) return
        val target = order.getOrNull(index + if (newer) -1 else 1)
        if (target == null && !newer) return
        if (target == null) create(current.checklist) else open(target)
        browsing = navigationOrder(order, mutable.value.notes.sortedByDescending { it.updated }.map { it.id })
    }
    fun swapBlank(id: String) {
        val note = find(id) ?: return
        if (note.hasContent || id in mutable.value.importing || note.promptTemplate != null) return
        metadata(id) { it.copy(checklist = !it.checklist, items = if (it.checklist) emptyList() else listOf(CheckItem()),
            listKind = "plain", storeOrderId = null, cardView = false) }
        mutable.update { it.copy(focusNew = id) }
    }
    fun convertNoteType(id: String) {
        val note = find(id) ?: return
        if (!note.canConvert || id in mutable.value.importing) return
        undoable(id, if (note.checklist) "Converted to note" else "Converted to list", placeFiles = true) {
            it.convertNoteType()
        }
    }
    fun createChecklist(tasks: List<String>): String? {
        if (!mutable.value.ready || tasks.isEmpty()) return null
        leave()
        stop?.stop()
        val note = Note(checklist = true, items = tasks.map { CheckItem(text = it) }, revision = 1)
        save(Save(NoteChange(note.id, note, session = versionSession)))
        mutable.update { it.copy(notes = listOf(note) + it.notes, editor = note.id, focusNew = null, history = NoteHistory()) }
        return note.id
    }
    fun createText(text: String, title: String = ""): String? {
        if (!mutable.value.ready || text.isBlank()) return null
        leave()
        stop?.stop()
        val note = Note(checklist = false, title = title, body = text, revision = 1)
        save(Save(NoteChange(note.id, note, session = versionSession)))
        mutable.update { it.copy(notes = listOf(note) + it.notes, editor = note.id, focusNew = null, history = NoteHistory()) }
        return note.id
    }
    fun importSamples() {
        if (!mutable.value.ready) return
        leave()
        val existing = mutable.value.notes.map { it.id }.toSet()
        val samples = suppliedLists().filter { it.id !in existing }
        samples.forEach { save(Save(NoteChange(it.id, it))) }
        mutable.update { it.copy(notes = samples + it.notes,
            history = if (samples.isEmpty()) it.history else it.history.record(NoteUndo("Lists imported", emptyList(), samples.map { n -> n.id }.toSet()))) }
        schedule()
    }
    fun importKeep(content: KeepContent): String {
        check(mutable.value.ready)
        val note = content.applyTo(Note(checklist = content.items != null, revision = 1))
        save(Save(NoteChange(note.id, note)))
        mutable.update { it.copy(notes = listOf(note) + it.notes) }
        schedule()
        return note.id
    }
    fun leave(returnToGrid: Boolean = false) {
        checkpointVersions()
        browsing = null
        val note = mutable.value.openNote ?: return
        val discard = !note.hasContent && note.id !in mutable.value.importing
        if (discard) delete(note.id, offerUndo = false) else mutable.update { it.copy(editor = null, focusNew = null, creating = false,
            match = null, returnTo = null, history = it.history.forOverview(if (returnToGrid) note.id else null)) }
        if (note.alwaysContext) refreshPrompt()
        schedule()
    }

    private fun replace(note: Note, discarded: List<Photo> = emptyList()) {
        val committed = save(Save(NoteChange(note.id, note, discarded)))
        val actual = if (note.id in committed) committed[note.id] else note
        mutable.update { state -> state.copy(notes = state.notes.mapNotNull { if (it.id == note.id) actual else it },
            failed = state.failed - note.id) }
    }
    fun edit(id: String, editKey: String? = null, placeFiles: Boolean = false, transform: (Note) -> Note) {
        val old = find(id) ?: return
        val transformed = transform(old)
        val next = (if (placeFiles) transformed else transformed.rebaseFiles(old)).withUniqueItemIds()
        if (next == old) return
        val undo = NoteUndo("Note edited", listOf(old), setOf(id), editKey)
        if (forcedTag == id) forcedTag = null
        replace(next.copy(revision = old.revision + 1, updated = System.currentTimeMillis()))
        mutable.update { it.copy(history = it.history.record(undo), match = null) }
        if (old.alwaysContext) refreshPrompt()
        if (mutable.value.tagging == id) stop?.stop()
        if (mutable.value.editor != id) schedule()
    }
    fun item(id: String, itemId: String, transform: (CheckItem) -> CheckItem) {
        val note = find(id) ?: return
        val old = note.items.find { it.id == itemId } ?: return
        val changed = transform(old)
        if (changed.text != old.text) note.pasteFoodRows(old, changed.text)?.let { pasted ->
            undoable(id, "Items pasted") { pasted }
            return
        }
        val next = if (changed.section) changed.copy(checked = false) else changed
        val editKey = when {
            next.text != old.text && next.copy(text = old.text) == old -> "item:$id:$itemId"
            next != old && next.copy(timestamp = old.timestamp, timestampDraft = old.timestampDraft) == old -> "timestamp:$id:$itemId"
            else -> null
        }
        edit(id, editKey) { note -> note.copy(items = note.items.map { if (it.id == itemId) next else it }) }
    }
    fun mergeItemUp(id: String, itemId: String): ListItemMerge? {
        val merged = find(id)?.mergeItemUp(itemId) ?: return null
        undoable(id, "Items merged", placeFiles = true) { it.copy(items = merged.items, files = merged.files) }
        return merged
    }
    fun splitItem(id: String, itemId: String, start: Int, end: Int): ListItemSplit? {
        val split = find(id)?.splitItem(itemId, start, end) ?: return null
        undoable(id, "Item split", placeFiles = true) { it.copy(items = split.items, files = split.files) }
        return split
    }
    fun addItem(id: String, after: String? = null, section: Boolean = false): String? {
        val note = find(id) ?: return null
        val index = if (after == null) note.items.size else {
            val anchor = note.items.indexOfFirst { it.id == after }
            if (anchor < 0) return null
            anchor + 1
        }
        val text = if (!section && note.effectiveKind() == "storage") {
            val last = note.items.filterNot { it.section }.mapNotNull { storageBox(it.text)?.label?.takeWhile(Char::isDigit)?.toLongOrNull() }.maxOrNull() ?: 0L
            "${last + 1} - "
        } else ""
        val item = CheckItem(text = text, checked = !section && after != null && note.items[index - 1].checked, section = section,
            timestamp = System.currentTimeMillis().takeIf { !section && note.effectiveKind() == TimestampedList.KIND })
        edit(id) {
            val inserted = it.copy(items = it.items.toMutableList().apply { add(index, item) })
            if (section) inserted.colorNewFoodSections(it.items) else inserted
        }
        return item.id
    }
    fun move(id: String, source: String, target: String, after: Boolean) = edit(id) { note ->
        note.moveChecklistItem(source, target, after)
    }
    fun delete(id: String, offerUndo: Boolean = true) {
        val note = find(id) ?: return
        if (forcedTag == id) forcedTag = null
        // Keep image files until next launch so an immediate undo can restore attachments.
        save(Save(NoteChange(id, null)))
        if (mutable.value.tagging == id) stop?.stop()
        mutable.update { it.copy(notes = it.notes.filterNot { n -> n.id == id }, editor = it.editor?.takeUnless { key -> key == id },
            creating = it.creating && it.editor != id,
            failed = it.failed - id, focusNew = it.focusNew?.takeUnless { key -> key == id },
            history = if (offerUndo) it.history.record(NoteUndo("Note deleted", listOf(note), setOf(id), overview = true))
                else it.history.without(setOf(id))) }
        if (note.alwaysContext) refreshPrompt()
        schedule()
    }
    fun setTags(id: String, names: Set<String>) {
        val note = find(id) ?: return
        if (forcedTag == id) forcedTag = null
        val allowed = mutable.value.catalog.map { it.name }.toSet()
        val next = note.copy(tags = names.intersect(allowed), taggedRevision = note.revision, autoTagEmpty = false)
        if (next == note) return
        replace(next)
        mutable.update { it.copy(history = it.history.record(NoteUndo("Tags changed", listOf(note), setOf(id)))) }
        if (mutable.value.tagging == id) stop?.stop()
    }
    fun toggleTag(id: String, name: String) {
        val note = find(id) ?: return
        setTags(id, if (name in note.tags) note.tags - name else note.tags + name)
    }
    fun tagSelected(ids: Set<String>, tagId: String, add: Boolean) {
        val tag = mutable.value.catalog.find { it.id == tagId } ?: return
        val before = mutable.value.notes.filter { it.id in ids && (tag.name in it.tags) != add }
        if (before.isEmpty()) return
        val changes = before.map { note -> note.copy(
            tags = if (add) note.tags + tag.name else note.tags - tag.name,
            taggedRevision = note.revision, autoTagEmpty = false) }
        if (forcedTag in ids) forcedTag = null
        if (mutable.value.tagging in ids) stop?.stop()
        val committed = save(Save(related = changes.map { NoteChange(it.id, it) }))
        val changed = changes.associate { it.id to if (it.id in committed) committed[it.id] else it }
        mutable.update { state -> state.copy(notes = state.notes.mapNotNull { if (it.id in changed) changed[it.id] else it },
            history = state.history.record(NoteUndo("Selected notes tagged", before, changed.keys, overview = true, tagId = tagId))) }
        if (before.any { it.alwaysContext }) refreshPrompt()
    }
    fun metadata(id: String, transform: (Note) -> Note) {
        val note = find(id) ?: return
        val next = transform(note)
        if (next == note) return
        replace(next)
        if (!canTag(next)) {
            if (forcedTag == id) forcedTag = null
            if (mutable.value.tagging == id) stop?.stop()
        }
        mutable.update { it.copy(history = it.history.record(NoteUndo("Note changed", listOf(note), setOf(id), overview = next.pinned != note.pinned))) }
        if (next.alwaysContext || note.alwaysContext) refreshPrompt()
    }
    fun reorderOverview(id: String, drop: OverviewDrop) {
        val old = mutable.value.notes
        val ordered = if (mutable.value.sort == NoteSort.MANUAL) old else
            old.sortedOverview(mutable.value.sort).mapIndexed { index, note -> note.copy(overviewOrder = index.toLong()) }
        val reordered = ordered.moveOverview(id, drop)
        if (ordered == reordered) return
        val before = old.filter { note -> reordered.find { it.id == note.id } != note }
        if (before.isEmpty()) return
        val ids = before.map { it.id }.toSet()
        save(Save(related = reordered.filter { it.id in ids }.map { NoteChange(it.id, it) }))
        mutable.update { it.copy(notes = reordered,
            history = it.history.record(NoteUndo("Notes reordered", before, ids, overview = true, sort = it.sort, movedId = id))) }
        sortOverview(NoteSort.MANUAL)
    }
    fun undoable(id: String, label: String, placeFiles: Boolean = false, transform: (Note) -> Note) {
        val before = find(id) ?: return
        edit(id, placeFiles = placeFiles, transform = transform)
        if (before != find(id)) mutable.update { it.copy(history = it.history.replaceLatest(NoteUndo(label, listOf(before), setOf(id)))) }
    }
    fun renameShown(titles: Map<String, String>) {
        val before = titles.keys.map { requireNotNull(find(it)) }
        val history = mutable.value.history
        before.forEach { note -> edit(note.id) { it.copy(title = titles.getValue(it.id)) } }
        if (before.any { it.title != titles[it.id] })
            mutable.update { it.copy(history = history.record(NoteUndo("Note titles changed", before, titles.keys))) }
        if (before.any { it.alwaysContext }) refreshPrompt()
    }
    fun sort(id: String, mode: String) = undoable(id, "List sorted") {
        it.copy(items = sortedItems(it, mode, mutable.value.notes))
    }
    fun undo() {
        val undo = mutable.value.undo ?: return
        val redo = restore(undo)
        mutable.update { it.copy(history = it.history.undone(redo)) }
    }
    fun redo() {
        val redo = mutable.value.redo ?: return
        val undo = restore(redo)
        mutable.update { it.copy(history = it.history.redone(undo)) }
    }
    private fun restore(change: NoteUndo): NoteUndo {
        val inverse = change.copy(before = mutable.value.notes.filter { it.id in change.afterIds }, editKey = null,
            sort = change.sort?.let { mutable.value.sort })
        forcedTag = null
        mutable.update { it.copy(discovering = emptySet()) }
        val restored = change.before.mapNotNull { old ->
            if (change.tagId != null) {
                // Undo this membership only: linked content and unrelated metadata may have changed since tagging.
                val current = find(old.id) ?: return@mapNotNull null
                val tag = mutable.value.catalog.find { it.id == change.tagId } ?: return@mapNotNull current
                return@mapNotNull current.copy(tags = if (tag.name in old.tags) current.tags + tag.name else current.tags - tag.name,
                    taggedRevision = current.revision, autoTagEmpty = false)
            }
            val summaryOnly = change.label == "Summary edited"
            val revision = if (summaryOnly) find(old.id)?.revision ?: old.revision else maxOf(old.revision, find(old.id)?.revision ?: 0) + 1
            old.copy(revision = revision, taggedRevision = if (!old.needsTags) revision else old.taggedRevision,
                updated = if (summaryOnly) find(old.id)?.updated ?: old.updated else old.updated,
                summaryRevision = if (!old.needsSummary) revision else old.summaryRevision)
        }
        stop?.stop()
        val affected = if (change.tagId != null) restored.map { it.id }.toSet() else change.afterIds
        affected.forEach { id -> save(Save(NoteChange(id, restored.find { it.id == id }))) }
        mutable.update { it.copy(notes = it.notes.filterNot { n -> n.id in affected } + restored,
            editor = it.editor?.takeUnless { id -> id in change.afterIds && restored.none { note -> note.id == id } },
            failed = it.failed - change.afterIds) }
        refreshPrompt()
        change.sort?.let(::sortOverview)
        return inverse
    }
    fun dismissUndo() = mutable.update { it.copy(history = NoteHistory()) }
    fun retagAll() {
        val before = mutable.value.notes.filter(::canPrepare)
        if (before.isEmpty()) return
        before.forEach { note -> replace(note.copy(revision = note.revision + 1)) }
        mutable.update { it.copy(history = it.history.record(NoteUndo("Retagging requested", before, before.map { n -> n.id }.toSet(), retagging = true)), failed = emptyMap()) }
        schedule()
    }
    fun retagLast() {
        val note = mutable.value.openNote ?: find(mutable.value.lastTagged ?: "")
            ?: mutable.value.notes.filter { it.hasContent }.maxByOrNull { it.updated } ?: return
        if (!canPrepare(note)) return
        stop?.stop()
        forcedTag = note.id
        replace(note.copy(revision = note.revision + 1))
        mutable.update { it.copy(history = it.history.record(NoteUndo("Retagging requested", listOf(note), setOf(note.id), retagging = true)), failed = it.failed - note.id) }
        schedule()
    }
    fun addTag(input: String, color: Long): String? = createTag(input, color, false)
    fun addLooseTag(input: String, color: Long): String? = createTag(input, color, true)
    private fun createTag(input: String, color: Long, loose: Boolean): String? {
        val name = input.trim().take(60)
        if (name.isEmpty()) return null
        mutable.value.catalog.find { it.name.equals(name, ignoreCase = true) }?.let { return it.name }
        val tag = NoteTag(name, color, shorthand = if (loose) name else name.take(8), id = newId(), loose = loose)
        save(Save(tag = tag))
        mutable.update { it.copy(catalog = it.catalog + tag) }
        refreshPrompt()
        return name
    }
    fun describeTag(name: String, description: String) {
        val old = mutable.value.catalog.find { it.name == name } ?: return
        updateTag(old.copy(meaning = description))
    }
    fun deleteTag(id: String) {
        val state = mutable.value
        val tag = state.catalog.find { it.id == id } ?: return
        fun remove(note: Note) = if (tag.name in note.tags) note.copy(tags = note.tags - tag.name) else note
        val changed = state.notes.filter { tag.name in it.tags }.map(::remove)
        save(Save(deletedTag = id, related = changed.map { NoteChange(it.id, it) }))
        mutable.update { it.copy(catalog = it.catalog.filterNot { current -> current.id == id },
            notes = it.notes.map(::remove),
            history = it.history.mapNotes(::remove)) }
        refreshPrompt()
    }
    fun updateTag(tag: NoteTag): Boolean {
        val state = mutable.value
        val old = state.catalog.find { it.id == tag.id } ?: return false
        if (tag.name.isBlank() || state.catalog.any { it.id != tag.id && it.name.equals(tag.name, true) }) return false
        if (tag == old) return true
        fun rename(note: Note) = if (old.name in note.tags) note.copy(tags = note.tags - old.name + tag.name) else note
        val changed = if (old.name != tag.name) state.notes.filter { old.name in it.tags }.map(::rename) else emptyList()
        save(Save(tag = tag, related = changed.map { NoteChange(it.id, it) }))
        mutable.update { it.copy(catalog = it.catalog.map { current -> if (current.id == tag.id) tag else current },
            notes = it.notes.map { note -> if (old.name != tag.name) rename(note) else note },
            history = it.history.mapNotes(::rename)) }
        if (old.name != tag.name || old.meaning != tag.meaning || old.loose != tag.loose) refreshPrompt()
        return true
    }
    fun attach(id: String, uris: List<Uri>) {
        if (uris.isEmpty() || find(id) == null || id in mutable.value.importing) return
        mutable.update { it.copy(importing = it.importing + id) }
        scope.launch {
            val imported = mutableListOf<Photo>()
            try {
                withContext(Dispatchers.IO) { uris.distinct().forEach { ensureActive(); imported += store.importImage(it) } }
                if (find(id) != null) {
                    edit(id) { it.copy(photos = it.photos + imported) }
                    imported.clear()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { report("Could not attach image: ${e.localizedMessage}") }
            finally {
                withContext(NonCancellable + Dispatchers.IO) { imported.forEach { store.image(it).delete() } }
                mutable.update { it.copy(importing = it.importing - id) }
                schedule()
            }
        }
    }
    fun noteFile(file: NoteFile) = NoteFileStore(context).file(file)
    fun attachFiles(id: String, uris: List<Uri>, insertion: FileInsertion?) {
        val note = find(id) ?: return
        if (uris.isEmpty() || id in mutable.value.importing) return
        val target = insertion?.takeIf { note.fieldText(it.field) != null } ?: FileInsertion("body", note.body.length)
        mutable.update { it.copy(importing = it.importing + id) }
        scope.launch {
            val store = NoteFileStore(context)
            val imported = mutableListOf<NoteFile>()
            try {
                withContext(Dispatchers.IO) { uris.forEach { ensureActive(); imported += store.import(it, target) } }
                if (find(id) != null) {
                    undoable(id, "Files attached") { current ->
                        if (insertion == null && current.checklist && !isSourceNoteKind(current.listKind)) {
                            val row = CheckItem(timestamp = System.currentTimeMillis().takeIf { current.listKind == TimestampedList.KIND })
                            current.copy(items = current.items + row, files = current.files + imported.map { it.copy(field = "item:${row.id}", offset = 0) })
                        } else {
                            val text = current.fieldText(target.field)
                            require(text != null) { "The attachment's list item was removed. Select an item and attach again." }
                            current.copy(files = current.files + imported.map { it.copy(offset = target.start.coerceIn(0, text.length)) })
                        }
                    }
                    imported.clear()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { report("Could not attach file: ${e.localizedMessage}") }
            finally {
                withContext(NonCancellable + Dispatchers.IO) { imported.forEach(store::remove) }
                mutable.update { it.copy(importing = it.importing - id) }
            }
        }
    }
    fun retry(id: String) {
        mutable.update { it.copy(failed = it.failed - id) }
        schedule()
    }
    private fun schedule() {
        mutable.update { state -> state.copy(discovering = state.discovering.filter { id ->
            state.notes.any { it.id == id && it.hasContent && canTag(it) }
        }.toSet()) }
        val selected = model ?: return
        val state = mutable.value
        if (!state.ready || closed || chatBusy || !preparationAllowed || stop != null ||
            (state.editor != null && forcedTag == null)) return
        val note = state.notes.sortedByDescending { it.id == forcedTag }.firstOrNull {
            canPrepare(it) && (it.id != state.editor || it.id == forcedTag) && it.id !in state.failed && it.id !in state.importing
        } ?: return
        val request = StopRequest()
        val discovering = note.id in state.discovering
        fun compactRequest(snapshot: NotesUi) =
            if (!selected.gguf && isSpecialistBundle(selected.name) && note.needsTags && canTag(note) && !discovering &&
                note.id !in snapshot.discovering && note.files.isEmpty() && note.photos.isEmpty() &&
                note.noteType in setOf(NoteType.TEXT, NoteType.LIST))
                CompactTags.from(snapshot.catalog, snapshot.notes, note.id)
            else null
        val compact = compactRequest(state)
        var applied = false
        var completedDiscoveries = emptySet<String>()
        val batch = tagBatch(note, state.notes.filter { it.id==note.id || (it.id!=state.editor && it.id !in state.importing && (!discovering || it.id in state.discovering)) })
        val (system, promptEnd) = prompts.prepared(PromptMode.TAGS, state.notes, state.catalog, exclude = note.id)
        stop = request
        mutable.update { it.copy(tagging = note.id) }
        scope.launch {
            try {
                if (forcedTag != note.id) delay(PREPARATION_SETTLE_MS)
                request.check()
                val current = find(note.id)
                if (closed || chatBusy || !preparationAllowed || (mutable.value.editor != null && forcedTag == null) ||
                    selected != model || current?.revision != note.revision ||
                    !canPrepare(current) || (mutable.value.editor == note.id && forcedTag != note.id)) return@launch
                val grammar = if (selected.gguf) noteSuggestionsGrammar(state.catalog,batch.byId.keys.toList()) else null
                suspend fun classify(payload: String, reason: String = "changed note or pending backlog") = inference.generate(selected, emptyList(), payload, request,
                    {}, {}, PromptMode.TAGS, system, grammar, diagnosticReason = reason, promptEnd = promptEnd)
                suspend fun standardSuggestions(): NoteSuggestions {
                    var payload = batch.prompt()
                    val result = try {
                        classify(payload)
                    } catch (e: Exception) {
                        if (request.stopped || e is CancellationException || !isContextLimit(e)) throw e
                        val shorter = batch.prompt(2400)
                        if (shorter == payload) throw e
                        payload = shorter
                        classify(payload, "context-limit retry")
                    }
                    return try {
                        parseNoteSuggestions(result.answer, state.catalog, result.limited).forNote(note)
                    } catch (e: Exception) {
                        if (selected.uri.scheme == "codex" || request.stopped) throw e
                        // One fresh local attempt for an unreadable or truncated reply.
                        val retry = classify(renderPrompt(prompts.get(PromptTemplate.TAG_RETRY), mapOf("request" to payload)), "formatting retry")
                        parseNoteSuggestions(retry.answer, state.catalog, retry.limited).forNote(note)
                    }
                }
                var catalogOnly = compact != null
                val suggestions = if (compact == null) standardSuggestions() else try {
                    val result = inference.generate(selected, emptyList(), compact.prompt(note), request, {}, {},
                        PromptMode.TAGS, compact.system(), diagnosticReason = "catalog tags")
                    NoteSuggestions(compact.parse(result.answer, result.limited), note.summary)
                } catch (e: Exception) {
                    if (request.stopped || e is CancellationException || !isContextLimit(e)) throw e
                    catalogOnly = false
                    standardSuggestions()
                }
                if (model != selected || compact != compactRequest(mutable.value)) return@launch
                val latest = find(note.id)
                if (!request.stopped && latest != null && latest.revision == note.revision &&
                    canPrepare(latest) && (mutable.value.editor != note.id || forcedTag == note.id)) {
                    val updateTags = (latest.needsTags || discovering) && canTag(latest) && latest.tags == note.tags
                    val updateSummary = !catalogOnly && latest.needsSummary && latest.summary == note.summary
                    val currentState = mutable.value
                    val currentCatalog = currentState.catalog
                    val themes = if(updateTags && !catalogOnly) batch.themes(suggestions,currentState.notes) { peer ->
                        canTag(peer) && (peer.id!=currentState.editor || peer.id==note.id && forcedTag==note.id) &&
                            peer.id !in currentState.importing &&
                            (peer.id==note.id || peer.needsTags || peer.autoTagEmpty || peer.id in currentState.discovering)
                    } else emptyList()
                    val qualified = themes.map { it.name }.toSet()
                    val resolved = if(updateTags) resolveSuggestedTags(suggestions.copy(
                        tags=suggestions.tags.intersect(qualified),newTags=suggestions.newTags.intersect(qualified)),currentCatalog)
                        else ResolvedTags(emptySet(),emptyList())
                    val additions = mutableMapOf<String,Set<String>>()
                    if (updateTags && catalogOnly) additions[latest.id] = suggestions.tags
                    themes.forEach { theme ->
                        val name=resolved.names.firstOrNull { it.equals(theme.name,true) } ?: return@forEach
                        theme.notes.forEach { member -> additions[member.id]=additions[member.id].orEmpty()+name }
                    }
                    val targetTags = if(updateTags) latest.tags+additions[latest.id].orEmpty() else latest.tags
                    val targetAfter=latest.copy(tags=targetTags,taggedRevision=if(updateTags) note.revision else latest.taggedRevision,
                        autoTagEmpty=if(updateTags) targetTags.isEmpty() else latest.autoTagEmpty,
                        summary=if(updateSummary) suggestions.summary else latest.summary,
                        summaryRevision=if(updateSummary) note.revision else latest.summaryRevision)
                    val before=mutableListOf(latest)
                    val updates=mutableListOf(targetAfter)
                    additions.filterKeys { it!=latest.id }.forEach { (id,names) ->
                        val peer=currentState.notes.first { it.id==id }
                        if(!peer.tags.containsAll(names)) {
                            before+=peer
                            updates+=peer.copy(tags=peer.tags+names,taggedRevision=peer.revision,autoTagEmpty=false)
                        }
                    }
                    val changed=before.zip(updates).any { (old,next) -> old.tags!=next.tags || old.summary!=next.summary }
                    resolved.created.forEach { save(Save(tag=it)) }
                    val committed=save(Save(related=updates.map { NoteChange(it.id,it) }))
                    val actual=updates.mapNotNull { if(it.id in committed) committed[it.id] else it }
                    mutable.update { state ->
                        val byId=actual.associateBy { it.id }
                        val affected=byId.keys
                        val pending=state.undo
                        val settled=before.map { it.copy(taggedRevision=it.revision,summaryRevision=it.revision,autoTagEmpty=false) }
                        val undo=if(!changed) null else if(pending?.retagging==true && note.id in pending.afterIds) {
                            pending.copy(overview=true,before=pending.before.map { it.copy(taggedRevision=it.revision,summaryRevision=it.revision,autoTagEmpty=false) }+
                                settled.filter { old -> pending.before.none { it.id==old.id } },afterIds=pending.afterIds+affected)
                        } else NoteUndo("Shared tags and summary updated",settled,affected,overview=true)
                        val history=if(undo==null) state.history else if(pending?.retagging==true && note.id in pending.afterIds)
                            state.history.replaceLatest(undo) else state.history.record(undo)
                        val catalog=state.catalog+resolved.created
                        state.copy(notes=state.notes.map { byId[it.id] ?: it },catalog=catalog,
                            systemPrompt=if(resolved.created.isEmpty()) state.systemPrompt else prompts.system(PromptMode.TAGS,state.notes,catalog),
                            failed=state.failed-affected,lastTagged=note.id,history=history)
                    }
                    completedDiscoveries=(themes.flatMap { it.notes }.map { it.id }.toSet()+note.id).intersect(currentState.discovering)
                    applied = true
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (!request.stopped) tagFailed(note.id, e) }
            catch (e: LinkageError) { if (!request.stopped) tagFailed(note.id, e) }
            finally {
                if (forcedTag == note.id && !request.stopped) forcedTag = null
                stop = null
                mutable.update { it.copy(tagging = null, discovering = if (applied) it.discovering - completedDiscoveries else it.discovering) }
                schedule()
            }
        }
    }
    private fun tagFailed(id: String, error: Throwable) = mutable.update {
        it.copy(failed = it.failed + (id to (error.localizedMessage?.take(220) ?: "Tagging failed.")))
    }
    fun close() {
        FloatingNoteService.close(context, this)
        booksObserver?.cancel()
        closed = true
        leave()
        stop?.stop()
        writes.close()
    }
}

internal fun tagPrompt(note: Note, textLimit: Int = 16000, notes: List<Note> = listOf(note)): String =
    tagBatch(note,notes).prompt(textLimit)
