package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class OverviewOrderTest {
    private fun note(id: String, updated: Long, pinned: Boolean = false) =
        Note(id = id, checklist = id == "list", body = id, updated = updated, pinned = pinned)
    private val notes = listOf(note("a", 40), note("list", 30), note("c", 20), note("p", 10, true))
    private fun List<Note>.ids() = overviewOrder().map { it.id }

    @Test fun existingNotesKeepPinnedThenRecentOrder() {
        assertEquals(listOf("p", "a", "list", "c"), notes.ids())
        val json = notes.first().encode()
        val legacy = org.json.JSONObject(json).apply { remove("overviewOrder") }.toString()
        assertNull(decodeNote("a", legacy).overviewOrder)
    }

    @Test fun reorderPersistsWithoutChangingContentsOrEditDates() {
        val reordered = notes.moveOverview("c", OverviewDrop("a", false, false))
        assertEquals(listOf("p", "c", "a", "list"), reordered.ids())
        assertEquals(reordered.ids(), reordered.map { decodeNote(it.id, it.encode()) }.ids())
        notes.forEach { original ->
            assertEquals(original, reordered.first { it.id == original.id }.copy(overviewOrder = null))
        }
        val edited = reordered.map { if (it.id == "a") it.copy(updated = 999) else it }
        assertEquals(reordered.ids(), edited.ids())
        assertEquals(listOf("p", "new", "c", "a", "list"), (edited + note("new", 1000)).ids())
    }

    @Test fun movingAcrossDividerPinsAndUnpinsAndHandlesEmptyRemainder() {
        val pinned = notes.moveOverview("list", OverviewDrop("p", false, true))
        assertEquals(listOf("list", "p", "a", "c"), pinned.ids())
        assertTrue(pinned.first { it.id == "list" }.pinned)
        val unpinned = pinned.moveOverview("p", OverviewDrop(null, false, false))
        assertEquals(listOf("list", "p", "a", "c"), unpinned.ids())
        assertFalse(unpinned.first { it.id == "p" }.pinned)
        val allPinned = listOf(note("a", 20, true), note("b", 10, true))
            .moveOverview("b", OverviewDrop(null, false, false))
        assertFalse(allPinned.first { it.id == "b" }.pinned)
    }

    @Test fun filteredMoveKeepsHiddenEntriesAndNoOpDoesNotAssignRanks() {
        val moved = notes.moveOverview("c", OverviewDrop("a", true, false))
        assertEquals(listOf("p", "a", "c", "list"), moved.ids())
        assertEquals(notes, notes.moveOverview("a", OverviewDrop("a", true, false)))
        assertEquals(notes, notes.moveOverview("list", OverviewDrop("a", true, false)))
        assertEquals(notes, notes.moveOverview("a", OverviewDrop("missing", true, false)))
    }
}
