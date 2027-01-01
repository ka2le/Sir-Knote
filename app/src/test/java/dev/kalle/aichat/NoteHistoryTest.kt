package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class NoteHistoryTest {
    @Test fun overviewRecoverySurvivesReadingOtherNotesButNotAConflictingEdit() {
        val deletion = action("Note deleted").copy(overview = true)
        val pin = action("Note changed").copy(overview = true)
        val original = NoteHistory(undoSteps = listOf(pin, deletion), redoSteps = listOf(pin))
        val reading = original.forNote("other")
        assertNull(reading.undo)
        assertNull(reading.redo)
        assertEquals(original, reading.forOverview())
        assertEquals(original, reading.forOverview().forNote("third").forOverview())
        assertNull(reading.without(setOf("note")).forOverview().undo)
        assertNull(reading.withoutContentChanges(setOf("note")).forOverview().redo)
        val edit = action("edited", "title")
        assertEquals(NoteHistory(listOf(edit)), reading.record(edit).forOverview())
        assertNull(original.record(edit).forNote("other").forOverview().undo)
    }

    @Test fun visitingDoesNotTurnOldTypingIntoOverviewUndoOrResurrectOldSnapshots() {
        val old = action("Note changed").copy(overview = true)
        val edit = action("new content", "text")
        val latest = action("Note deleted").copy(overview = true, afterIds = setOf("deleted"))
        val visiting = NoteHistory().record(old).record(edit).record(latest).forNote("note")
        assertEquals(edit, visiting.undo)
        assertEquals(listOf(latest), visiting.forOverview().undoSteps)
        assertEquals(old, visiting.undone(edit).forOverview().undo)
        assertEquals("renamed", visiting.mapNotes { it.copy(title = "renamed") }.forOverview().undo?.before?.single()?.title)
    }

    @Test fun labelsIdentifyActualPinDirectionAndDeletionEvenWithAnEmptyRedoSnapshot() {
        val note = Note(id = "dock", checklist = false, title = "Dock @1")
        val pin = NoteUndo("Note changed", listOf(note), setOf(note.id), overview = true)
        val pinned = note.copy(pinned = true)
        assertEquals(OverviewRecovery("Undo · Pin · Dock @1", "Unpinned Dock @1", setOf(note.id)),
            pin.overviewRecovery(NotesUi(notes = listOf(pinned)), false))
        assertEquals("Redo · Pin · Dock @1", pin.copy(before = listOf(pinned)).overviewRecovery(NotesUi(notes = listOf(note)), true).label)
        assertEquals("Redo · Unpin · Dock @1", pin.overviewRecovery(NotesUi(notes = listOf(pinned)), true).label)
        val deleted = pin.copy(label = "Note deleted")
        assertEquals("Restored Dock @1", deleted.overviewRecovery(NotesUi(), false).result)
        assertEquals("Deleted Dock @1", deleted.copy(before = emptyList()).overviewRecovery(NotesUi(notes = listOf(note)), true).result)
    }

    @Test fun linkedContentInvalidatesSnapshotsButKeepsMembershipUndo() {
        val content = action("content")
        val membership = action("tags").copy(tagId = "work-id", overview = true)
        val history = NoteHistory(undoSteps = listOf(content, membership), redoSteps = listOf(membership, content))
            .withoutContentChanges(setOf("note"))
        assertEquals(listOf(membership), history.undoSteps)
        assertEquals(listOf(membership), history.redoSteps)
        assertTrue(history.without(setOf("note")).undoSteps.isEmpty())
    }
    private fun action(label: String, key: String? = null) = NoteUndo(label,
        listOf(Note(id = "note", checklist = false, body = label)), setOf("note"), key)

    @Test fun multipleUndoAndRedoStepsKeepTheirOrderInBothDirections() {
        val a = action("a"); val b = action("b"); val c = action("c")
        val redoC = action("redo c"); val redoB = action("redo b")
        var history = NoteHistory().record(a).record(b).record(c)
        history = history.undone(redoC).undone(redoB)
        assertEquals(listOf(a), history.undoSteps)
        assertEquals(listOf(redoC, redoB), history.redoSteps)
        history = history.redone(b)
        assertEquals(listOf(a, b), history.undoSteps)
        assertEquals(redoC, history.redo)
        history = history.undone(redoB).redone(b).redone(c)
        assertEquals(listOf(a, b, c), history.undoSteps)
        assertNull(history.redo)
    }

    @Test fun editingAfterUndoDropsOnlyTheRedoBranch() {
        val a = action("a"); val b = action("b"); val c = action("c")
        val branch = action("new branch")
        val history = NoteHistory().record(a).record(b).record(c)
            .undone(action("redo c")).undone(action("redo b")).record(branch)
        assertEquals(listOf(a, branch), history.undoSteps)
        assertTrue(history.redoSteps.isEmpty())
    }

    @Test fun consecutiveTypingGroupsButTypingAfterUndoMakesANewAction() {
        val first = action("first typing", "body")
        val history = NoteHistory().record(first).record(action("more typing", "body"))
        assertEquals(listOf(first), history.undoSteps)
        val undone = history.record(action("checkbox")).undone(action("redo checkbox"))
        val branch = action("typing on branch", "body")
        assertEquals(listOf(first, branch), undone.record(branch).undoSteps)
        assertNull(undone.record(branch).redo)
    }

    private fun NoteHistory.reopen() = forOverview(endTypingFor = "note").forNote("note")

    @Test fun reopenedTypingUndoesAndRedoesOneVisitAtATime() {
        val initial = action("Tins", "body:note")
        val period = action("Tins.", "body:note")
        val mistake = action("Tins.x")
        val edited = NoteHistory().record(initial).reopen().record(period)
        assertEquals("Tins.", edited.undo!!.before.single().body)
        val once = edited.undone(mistake)
        assertEquals("Tins", once.undo!!.before.single().body)
        val twice = once.undone(period.copy(editKey = null))
        assertNull(twice.undo)
        assertEquals("Tins.", twice.redo!!.before.single().body)
        val forward = twice.redone(initial.copy(editKey = null))
        assertEquals("Tins.x", forward.redo!!.before.single().body)
        assertNull(forward.redone(period.copy(editKey = null)).redo)
    }

    @Test fun deletingAndRetypingTheSameSentenceAcrossVisitsKeepsTheCleanSnapshot() {
        val original = action("Bring tea. Ignore this.", "body:note")
        val clean = action("Bring tea.", "body:note")
        val retyped = NoteHistory().record(original).reopen()
            .record(clean).record(action("Bring tea. Ignore", "body:note"))
        assertEquals(listOf("Bring tea. Ignore this.", "Bring tea."),
            retyped.undoSteps.map { it.before.single().body })
    }

    @Test fun leavingWithoutEditingAddsNoStepAndKeepsRedoAndOtherNotesIntact() {
        val first = action("first", "title:note")
        val typing = NoteHistory().record(first)
        assertSame(typing, typing.forOverview(endTypingFor = "other"))
        assertSame(typing, typing.forOverview())
        val opened = typing.reopen()
        assertEquals(1, opened.undoSteps.size)
        assertEquals(opened, opened.reopen())
        val undone = opened.undone(action("new title"))
        assertEquals(undone, undone.reopen())
    }

    @Test fun compoundActionsReplaceTheirSingleRecordedStep() {
        val older = action("older")
        val combined = action("Items merged")
        val history = NoteHistory().record(older).record(action("generic edit")).replaceLatest(combined)
        assertEquals(listOf(older, combined), history.undoSteps)
        assertTrue(history.without(setOf("note")).undoSteps.isEmpty())
        assertEquals(listOf(older, combined), history.forNote("note").undoSteps)
        assertTrue(history.forNote("other").undoSteps.isEmpty())
    }
}
