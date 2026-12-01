package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class ListItemSplitTest {
    @Test fun middleSplitKeepsLeftTextAndMovesTheSuffixToANewOccurrence() {
        val original = CheckItem(text = "Milk and bread", checked = true)
        val tail = CheckItem(text = "Eggs")
        val result = Note(checklist = true, items = listOf(original, tail)).splitItem(original.id, 5, 5)!!
        assertEquals(original.copy(text = "Milk "), result.items[0])
        assertEquals("and bread", result.items[1].text)
        assertTrue(result.items[1].checked)
        assertNotEquals(original.id, result.items[1].id)
        assertEquals(tail, result.items[2])
        assertEquals(result.items[1].id, result.target)
        assertEquals(0, result.cursor)
    }

    @Test fun beginningEndAndSelectionHaveNormalEnterBehavior() {
        val row = CheckItem(text = "abcdef")
        val note = Note(checklist = true, items = listOf(row))
        assertEquals(listOf("", "abcdef"), note.splitItem(row.id, 0, 0)!!.items.map { it.text })
        assertEquals(listOf("abcdef", ""), note.splitItem(row.id, 6, 6)!!.items.map { it.text })
        assertEquals(listOf("ab", "ef"), note.splitItem(row.id, 4, 2)!!.items.map { it.text })
    }

    @Test fun storageSplitAssignsANewBoxNumberAndKeepsTheSuffix() {
        val row = CheckItem(text = "1 - Toys and books")
        val other = CheckItem(text = "7 - Clothes")
        val result = Note(checklist = true, listKind = "storage", items = listOf(row, other)).splitItem(row.id, 9, 9)!!
        assertEquals(listOf("1 - Toys ", "8 - and books", "7 - Clothes"), result.items.map { it.text })
        assertEquals(4, result.cursor)
    }

    @Test fun headingsAreNotSplitAndUnicodeSuffixesStayIntact() {
        val heading = CheckItem(text = "Heading", section = true)
        val row = CheckItem(text = "Tea ☕ and 🥛")
        val note = Note(checklist = true, items = listOf(heading, row))
        assertNull(note.splitItem(heading.id, 3, 3))
        assertEquals(listOf("Heading", "Tea ☕ ", "and 🥛"), note.splitItem(row.id, 6, 6)!!.items.map { it.text })
    }
}
