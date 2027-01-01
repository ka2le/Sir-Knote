package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class NoteSearchTest {
    @Test fun previewUsesTheMatchingLineWithItsOriginalCaseAndNumber() {
        val note = Note(checklist = false, body = "Other instructions\n".repeat(50) + "Spare key 43\nSpare key 51")
        val excerpt = requireNotNull(note.searchExcerpt("  SPARE key "))
        assertEquals("Spare key 43", excerpt.text)
        assertEquals("Spare key", excerpt.text.substring(excerpt.start, excerpt.end))
        assertFalse(excerpt.title)
        assertNull(note.searchExcerpt("  "))
        assertNull(note.searchExcerpt("missing"))
    }

    @Test fun checkedDuplicateJumpsToTheSameItemAsThePreview() {
        val note = Note(checklist = true, items = listOf(CheckItem(id = "a", text = "Tape"),
            CheckItem(id = "b", text = "Tape wide", checked = true)))
        assertEquals(SearchExcerpt("Tape wide", 5, 9, false, itemChecked = true), note.searchExcerpt("WIDE"))
        assertEquals(NoteMatch("item:b", 5, 9), note.findMatch("wide"))
        assertEquals(false, note.searchExcerpt("Tape")?.itemChecked)
        assertEquals(NoteMatch("item:a", 0, 4), note.findMatch("Tape"))
    }

    @Test fun markTracksOnlyTheDisplayedChecklistOccurrenceAcrossEditsAndUndo() {
        val first = CheckItem(id = "a", text = "Clamps", checked = true)
        val checked = Note(checklist = true, items = listOf(first, CheckItem(id = "b", text = "Clamps")))
        val open = checked.copy(items = listOf(first.copy(checked = false), checked.items.last()))
        for (note in listOf(checked, open, checked)) {
            assertEquals(note.items.first().checked, note.searchExcerpt("clamps")?.itemChecked)
            assertEquals(NoteMatch("item:a", 0, 6), note.findMatch("clamps"))
        }
    }

    @Test fun titleBodySectionAndSourceEntriesNeverLookLikeErrands() {
        val item = CheckItem(text = "Gate")
        val list = Note(checklist = true, items = listOf(item))
        for (note in listOf(list.copy(title = "Gate"), Note(checklist = false, body = "Gate"),
            list.copy(items = listOf(item.copy(section = true), item)),
            list.copy(listKind = BookNotesWire.KIND), list.copy(listKind = PodcastNotesWire.KIND))) {
            assertNull(requireNotNull(note.searchExcerpt("gate")).itemChecked)
        }
    }

    @Test fun narrowTitleAndLongParagraphKeepTheMatchNearTheStart() {
        val text = "Similar note with a long prefix ".repeat(20) + "East entrance"
        for (note in listOf(Note(checklist = false, title = text), Note(checklist = false, body = text))) {
            val excerpt = requireNotNull(note.searchExcerpt("east"))
            assertEquals(note.title.isNotEmpty(), excerpt.title)
            assertTrue(excerpt.start < 15)
            assertEquals("East", excerpt.text.substring(excerpt.start, excerpt.end))
            assertTrue(excerpt.text.endsWith("entrance"))
        }
    }

    @Test fun matchesInMetadataAlsoGetExcerpts() {
        val note = Note(checklist = false, summary = "Meet early", tags = setOf("Work"),
            files = listOf(NoteFile("file-id", "schedule.pdf", "application/pdf")))
        for (query in listOf("earLy", "work", "pdf")) {
            assertTrue(note.matches(query))
            val hit = requireNotNull(note.searchExcerpt(query))
            assertNull(hit.itemChecked)
            assertTrue(hit.text.substring(hit.start, hit.end).equals(query, ignoreCase = true))
        }
    }
}
