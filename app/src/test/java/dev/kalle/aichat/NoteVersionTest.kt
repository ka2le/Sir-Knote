package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class NoteVersionTest {
    @Test fun diffRetainsContextAndShowsRemovedBeforeAddedLines() {
        assertEquals(listOf(VersionLine("Title"), VersionLine("old", -1), VersionLine("new", 1), VersionLine("end")),
            versionDiff("Title\nold\nend", "Title\nnew\nend"))
    }
    @Test fun diffHandlesEmptyAndRepeatedLines() {
        assertEquals("a\na\nb", versionDiff("a\nb", "a\na\nb").filter { it.change >= 0 }.joinToString("\n") { it.text })
        assertEquals("a\nb", versionDiff("a\nb", "a\na\nb").filter { it.change <= 0 }.joinToString("\n") { it.text })
        assertTrue(versionDiff("", "text").any { it.text == "text" && it.change == 1 })
    }
    @Test fun bookkeepingDoesNotCreateChangesButSummaryAndMetadataDo() {
        val note = Note(id = "test", checklist = false, body = "hello")
        assertEquals(note.versionContent(), note.copy(revision = 22, taggedRevision = 22, summaryRevision = 22,
            autoTagEmpty = true, updated = 123, overviewOrder = 8).versionContent())
        assertNotEquals(note.versionContent(), note.copy(summary = "new summary").versionContent())
        assertNotEquals(note.versionContent(), note.copy(tags = setOf("Idea")).versionContent())
        assertNotEquals(note.versionContent(), note.copy(pinned = true).versionContent())
    }
    @Test fun checklistDiffIncludesChecksOrderSectionsAndSummary() {
        val note = Note(id = "list", checklist = true, items = listOf(CheckItem(id = "a", text = "Milk"),
            CheckItem(id = "b", text = "Bread")), summary = "Groceries")
        val edited = note.copy(items = note.items.reversed().map { it.copy(checked = true) }, summary = "Shopping")
        val diff = versionDiff(note.versionText(), edited.versionText())
        assertTrue(diff.any { it.change == -1 && it.text == "☐ Milk" })
        assertTrue(diff.any { it.change == 1 && it.text == "☑ Milk" })
        assertTrue(diff.any { it.change == 1 && it.text == "AI summary: Shopping" })
    }
    @Test fun intentionallyEmptySummaryStaysEmptyAcrossLaterContentEditsAndReload() {
        val note = Note(id = "manual", checklist = false, body = "Some text", revision = 4,
            summary = "", summaryRevision = 4, summaryManual = true)
        assertFalse(note.copy(revision = 5, body = "More text").needsSummary)
        assertTrue(decodeNote(note.id, note.encode()).summaryManual)
        val before = note.copy(summary = "Generated", summaryManual = false)
        val linked = before.applySuggestionUpdate(before, note)!!
        assertEquals(before.revision, linked.revision)
        assertEquals(before.updated, linked.updated)
        assertTrue(linked.summaryManual)
    }
    @Test fun bodyTextCannotBeMistakenForMetadataInTheComparison() {
        val note = Note(id = "metadata-text", checklist = false, body = "Colour: 123\nStore order: literal text", color = 123)
        val lines = note.versionLines()
        assertNull(lines.first { it.text == "Colour: 123" }.field)
        assertEquals(VersionField.COLOUR, lines.last { it.text == "Colour: 123" }.field)
        assertNull(lines.first { it.text == "Store order: literal text" }.field)
        assertEquals(note.body.lines(), versionDiff(note.versionLines(), note.copy(body = "Changed").versionLines())
            .filter { it.change == -1 }.map { it.text })
    }
}
