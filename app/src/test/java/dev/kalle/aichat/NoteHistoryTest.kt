package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class NoteHistoryTest {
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
