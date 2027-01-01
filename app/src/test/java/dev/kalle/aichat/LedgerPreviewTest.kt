package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class LedgerPreviewTest {
    @Test fun onlyVisibleOpenRowsUsePreviewLines() {
        val cable = "Spare cable for torch"
        val note = Note(checklist = true, items = listOf(CheckItem(text = "Gear", section = true),
            CheckItem(text = "Bag", checked = true), CheckItem(text = cable), CheckItem(id = "blank", text = " ")))
        assertEquals(listOf(cable), note.openRows())
        assertEquals(listOf(cable, "Map"), note.copy(items = note.items + CheckItem(text = "Map")).openRows())
        val file = NoteFile("map", "map.pdf", "application/pdf", field = "item:blank")
        assertEquals(listOf(cable, "map.pdf"), note.copy(files = listOf(file)).openRows())
    }

    @Test fun tallNeighborLendsOnlyUnusedSpaceAndNeverChangesNaturalHeight() {
        fun space(beside: Int?) = LedgerSpace(text = 41, reserved = 59, minimum = 0, beside = beside)
        val tall = space(162)
        assertEquals(100, tall.natural)
        assertEquals(162, tall.height)
        assertEquals(103, tall.textLimit)
        for (next in listOf(space(100), space(76), space(null))) {
            assertEquals(100, next.natural)
            assertEquals(100, next.height)
            assertEquals(41, next.textLimit)
        }
    }
}
