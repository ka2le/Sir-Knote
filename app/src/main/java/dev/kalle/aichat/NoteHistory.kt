package dev.kalle.aichat

internal data class NoteHistory(
    val undoSteps: List<NoteUndo> = emptyList(),
    val redoSteps: List<NoteUndo> = emptyList(),
) {
    val undo get() = undoSteps.lastOrNull()
    val redo get() = redoSteps.lastOrNull()

    fun record(action: NoteUndo): NoteHistory {
        // Typing can continue one action, but an edit after Undo always branches.
        val coalesce = redoSteps.isEmpty() && action.editKey != null && undo?.editKey == action.editKey
        return NoteHistory(if (coalesce) undoSteps else undoSteps + action)
    }
    fun replaceLatest(action: NoteUndo) = copy(undoSteps = undoSteps.dropLast(1) + action)
    fun undone(inverse: NoteUndo) = copy(undoSteps = undoSteps.dropLast(1), redoSteps = redoSteps + inverse)
    fun redone(inverse: NoteUndo) = copy(undoSteps = undoSteps + inverse, redoSteps = redoSteps.dropLast(1))
    fun without(ids: Set<String>) = copy(
        undoSteps = undoSteps.filterNot { it.afterIds.any(ids::contains) },
        redoSteps = redoSteps.filterNot { it.afterIds.any(ids::contains) })
    fun withoutContentChanges(ids: Set<String>) = copy(
        undoSteps = undoSteps.filterNot { it.tagId == null && it.afterIds.any(ids::contains) },
        redoSteps = redoSteps.filterNot { it.tagId == null && it.afterIds.any(ids::contains) })
    fun forNote(id: String) = copy(undoSteps = undoSteps.filter { it.afterIds == setOf(id) },
        redoSteps = redoSteps.filter { it.afterIds == setOf(id) })
    fun mapNotes(transform: (Note) -> Note) = copy(
        undoSteps = undoSteps.map { it.copy(before = it.before.map(transform)) },
        redoSteps = redoSteps.map { it.copy(before = it.before.map(transform)) })
}
