package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class ListItemIdentityTest {
    @Test fun repeatedIdentitiesPreserveEveryRowAndItsMetadata() {
        val original = CheckItem(id = "linked", text = "Milk", checked = true)
        val section = CheckItem(id = "section", text = "Frozen", section = true, sectionColor = 42, colorBelow = false)
        val note = Note(checklist = true, listKind = "shopping", title = "Shopping", revision = 12, updated = 34,
            items = listOf(original, section, original, original.copy(text = "Bread"), section))
        val repaired = note.withUniqueItemIds()
        assertEquals(note.items.size, repaired.items.map { it.id }.toSet().size)
        assertEquals(note, repaired.copy(items = repaired.items.zip(note.items) { next, old -> next.copy(id = old.id) }))
        assertEquals(original, repaired.items[0])
        assertEquals(section, repaired.items[1])
        assertEquals(repaired, repaired.withUniqueItemIds())
        assertEquals(repaired, decodeNote(repaired.id, repaired.encode()))
        val content = repaired.keepContent(mapOf("linked" to "keep-linked"))
        assertEquals(repaired.items.size, content.items!!.map { it.id }.toSet().size)
    }

    @Test fun repeatedTextWithDistinctIdentitiesStaysUntouched() {
        val note = Note(checklist = true, items = listOf(CheckItem(text = "Milk"), CheckItem(text = "Milk")))
        assertSame(note, note.withUniqueItemIds())
        val text = Note(checklist = false)
        assertSame(text, text.withUniqueItemIds())
    }
}
