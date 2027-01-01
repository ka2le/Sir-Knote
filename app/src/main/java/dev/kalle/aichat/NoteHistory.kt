package dev.kalle.aichat

internal data class OverviewRecovery(val label: String, val result: String, val targets: Set<String>)

// The inverse of a deletion has an empty snapshot. Resolve its name before
// applying Redo, while the restored note is still in the notebook.
internal fun NoteUndo.overviewRecovery(state: NotesUi, redo: Boolean): OverviewRecovery {
    val target = movedId ?: afterIds.singleOrNull()
    val snapshot = before.singleOrNull { it.id == target }
    val name = (state.notes.find { it.id == target } ?: snapshot)?.displayHeading ?: ui("@1 notes", afterIds.size)
    val tag = tagId?.let { id -> state.catalog.find { it.id == id } }
    val (action, result) = when {
        sort != null -> "Move".ui() to ui("Moved @1", name)
        label == "Note deleted" -> "Delete".ui() to ui(if (redo) "Deleted @1" else "Restored @1", name)
        label == "Note changed" && snapshot != null -> {
            val pinning = snapshot.pinned == redo
            (if (pinning) "Pin" else "Unpin").ui() to ui(if (snapshot.pinned) "Pinned @1" else "Unpinned @1", name)
        }
        tag != null -> {
            val adding = tag.name in before.first().tags
            ui(if (adding == redo) "Add tag @1" else "Remove tag @1", tag.name) to
                ui(if (adding) "Added @1 to @2" else "Removed @1 from @2", tag.name, name)
        }
        else -> label.ui() to ui(if (redo) "Redone · @1 · @2" else "Undone · @1 · @2", label.ui(), name)
    }
    val direction = if (redo) "Redo".ui() else "Undo".ui()
    return OverviewRecovery("$direction · $action · $name", result, movedId?.let { setOf(it) } ?: afterIds)
}

internal data class NoteHistory(
    val undoSteps: List<NoteUndo> = emptyList(),
    val redoSteps: List<NoteUndo> = emptyList(),
    // Kept only until an editor action branches the history. Never expose these
    // other notes' actions as text-editor Undo or Redo.
    private val returnHistory: NoteHistory? = null,
) {
    val undo get() = undoSteps.lastOrNull()
    val redo get() = redoSteps.lastOrNull()

    fun record(action: NoteUndo): NoteHistory {
        // Typing can continue one action, but an edit after Undo always branches.
        val coalesce = redoSteps.isEmpty() && action.editKey != null && undo?.editKey == action.editKey
        return NoteHistory(if (coalesce) undoSteps else undoSteps + action)
    }
    fun replaceLatest(action: NoteUndo) = copy(undoSteps = undoSteps.dropLast(1) + action)
    fun undone(inverse: NoteUndo) = NoteHistory(undoSteps.dropLast(1), redoSteps + inverse)
    fun redone(inverse: NoteUndo) = NoteHistory(undoSteps + inverse, redoSteps.dropLast(1))
    fun without(ids: Set<String>): NoteHistory = copy(
        undoSteps = undoSteps.filterNot { it.afterIds.any(ids::contains) },
        redoSteps = redoSteps.filterNot { it.afterIds.any(ids::contains) },
        returnHistory = returnHistory?.without(ids))
    fun withoutContentChanges(ids: Set<String>): NoteHistory = copy(
        undoSteps = undoSteps.filterNot { it.tagId == null && it.afterIds.any(ids::contains) },
        redoSteps = redoSteps.filterNot { it.tagId == null && it.afterIds.any(ids::contains) },
        returnHistory = returnHistory?.withoutContentChanges(ids))
    fun forNote(id: String): NoteHistory {
        val scoped = NoteHistory(undoSteps.filter { it.afterIds == setOf(id) }, redoSteps.filter { it.afterIds == setOf(id) })
        if (scoped == this) return this
        // Only carry already reachable overview actions. Filtering out intervening
        // edits could otherwise revive an old snapshot over newer content.
        val returning = returnHistory ?: if (undo?.overview == true || redo?.overview == true)
            NoteHistory(undoSteps.takeLastWhile { it.overview }, redoSteps.takeLastWhile { it.overview }) else null
        return scoped.copy(returnHistory = returning)
    }
    fun forOverview(endTypingFor: String? = null): NoteHistory {
        returnHistory?.let { return it }
        val latest = undo ?: return this
        if (endTypingFor == null || latest.editKey == null || latest.afterIds.singleOrNull() != endTypingFor) return this
        // Close just this typing group. Keep its snapshot and both stacks for the next visit.
        return replaceLatest(latest.copy(editKey = null))
    }
    fun mapNotes(transform: (Note) -> Note): NoteHistory = copy(
        undoSteps = undoSteps.map { it.copy(before = it.before.map(transform)) },
        redoSteps = redoSteps.map { it.copy(before = it.before.map(transform)) },
        returnHistory = returnHistory?.mapNotes(transform))
}
