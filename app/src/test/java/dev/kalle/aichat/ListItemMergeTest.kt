package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class ListItemMergeTest {
    @Test fun joinsExactlyAtTheBoundaryAndRetainsThePreviousIdentity() {
        val first = CheckItem(text = "First ")
        val second = CheckItem(text = "second\nline")
        val tail = CheckItem(text = "tail")
        val result = Note(checklist = true, items = listOf(first, second, tail)).mergeItemUp(second.id)!!
        assertEquals(listOf(first.copy(text = "First second\nline"), tail), result.items)
        assertEquals(first.id, result.target)
        assertEquals(6, result.cursor)
    }

    @Test fun emptyRowsAndDuplicateTextKeepTheirOccurrenceIdentity() {
        val first = CheckItem(text = "same")
        val second = CheckItem(text = "same")
        val blank = CheckItem()
        val note = Note(checklist = true, items = listOf(first, second, blank))
        assertEquals(listOf(first, second), note.mergeItemUp(blank.id)!!.items)
        assertEquals(listOf(first.copy(text = "samesame"), blank), note.mergeItemUp(second.id)!!.items)
        val emptyFirst = first.copy(text = "")
        val result = note.copy(items = listOf(emptyFirst, second)).mergeItemUp(second.id)!!
        assertEquals(0, result.cursor)
        assertEquals(listOf(emptyFirst.copy(text = "same")), result.items)
    }

    @Test fun firstRowsAndSectionHeadingsAreBoundaries() {
        val first = CheckItem(text = "First")
        val section = CheckItem(text = "Heading", section = true, colorBelow = true)
        val next = CheckItem(text = "Next")
        val note = Note(checklist = true, items = listOf(first, section, next))
        assertNull(note.mergeItemUp(first.id))
        assertNull(note.mergeItemUp(section.id))
        assertNull(note.mergeItemUp(next.id))
        assertNull(note.mergeItemUp("missing"))
    }

    @Test fun displayedGroupsDoNotMergeOpenAndCheckedItems() {
        val done = CheckItem(text = "Done ", checked = true)
        val open = CheckItem(text = "Open ")
        val secondDone = CheckItem(text = "finished", checked = true)
        val secondOpen = CheckItem(text = "pending")
        val note = Note(checklist = true, items = listOf(done, open, secondDone, secondOpen))
        assertNull(note.mergeItemUp(done.id))
        assertNull(note.mergeItemUp(open.id))
        assertEquals(listOf(done.copy(text = "Done finished"), open, secondOpen), note.mergeItemUp(secondDone.id)!!.items)
        assertEquals(listOf(done, open.copy(text = "Open pending"), secondDone), note.mergeItemUp(secondOpen.id)!!.items)
    }
}
