package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EntityNavigationTest {
    @Test fun browsingRetainsOrderWhenAnOlderEntryIsEdited() {
        assertEquals(listOf(3, 2, 1), navigationOrder(null, listOf(3, 2, 1)))
        assertEquals(listOf(3, 2, 1), navigationOrder(listOf(3, 2, 1), listOf(1, 3, 2)))
        assertEquals(listOf(4, 3, 1), navigationOrder(listOf(3, 2, 1), listOf(4, 1, 3)))
    }

    @Test fun entryColorsRoundTripAndLegacyEntriesStayUncolored() {
        for (list in listOf(false, true)) {
            val note = Note(checklist = list, color = 0xFFC5A8F5)
            assertEquals(note, decodeNote(note.id, note.encode()))
            val legacy = JSONObject(note.encode()).apply { remove("color") }
            assertNull(decodeNote(note.id, legacy.toString()).color)
            assertNull(decodeNote(note.id, note.copy(color = null).encode()).color)
        }
    }
}
