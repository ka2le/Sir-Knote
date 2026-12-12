package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class NoteConversionTest {
    @Test fun linesBecomeSeparateUncheckedItemsWithoutTrimmingOrDeduplicating() {
        val note = Note(checklist = false, title = "Shopping", body = " Milk \r\n\r\nEggs\rMilk\n",
            tags = setOf("Food"), pinned = true, color = 123)
        val list = note.convertNoteType()
        assertTrue(list.checklist)
        assertEquals(listOf(" Milk ", "", "Eggs", "Milk", ""), list.items.map { it.text })
        assertEquals(list.items.size, list.items.map { it.id }.toSet().size)
        assertTrue(list.items.none { it.checked || it.section })
        assertEquals(note.copy(checklist = true, body = "", items = list.items), list)
        assertEquals(" Milk \n\nEggs\nMilk\n", list.convertNoteType().body)
    }

    @Test fun listKeepsItemOrderAndSectionTextAsPlainLines() {
        val note = Note(checklist = true, title = "Tasks", listKind = "shopping", cardView = true,
            storeOrderId = "route", items = listOf(CheckItem(text = "Done", checked = true),
                CheckItem(text = "Today", section = true), CheckItem(text = ""), CheckItem(text = "Next")))
        val text = note.convertNoteType()
        assertFalse(text.checklist)
        assertEquals("Done\nToday\n\nNext", text.body)
        assertTrue(text.items.isEmpty())
        assertEquals("plain", text.listKind)
        assertNull(text.storeOrderId)
        assertFalse(text.cardView)
        assertEquals(text, decodeNote(text.id, text.encode()))
    }

    @Test fun inlineAttachmentsFollowTheirLinesAndReturnToTheirBodyOffsets() {
        val body = "First\n\nLast 🥛\n"
        val files = listOf(0, 5, 6, 9, body.length).map { offset ->
            NoteFile(newId(), "clip.m4a", "audio/mp4", offset = offset)
        }
        val note = Note(checklist = false, body = body, files = files, photos = listOf(Photo("photo", "Picture")))
        val list = note.convertNoteType()
        assertEquals(listOf(0, 0, 1, 2, 3), list.files.map { f -> list.items.indexOfFirst { "item:${it.id}" == f.field } })
        assertEquals(listOf(0, 5, 0, 2, 0), list.files.map { it.offset })
        assertEquals(note, list.convertNoteType())
    }

    @Test fun emptyNotesAndListsConvertAndAnExistingListBodyIsRetained() {
        val empty = Note(checklist = false)
        assertEquals(listOf(""), empty.convertNoteType().items.map { it.text })
        assertEquals(empty, empty.convertNoteType().convertNoteType())
        assertEquals("", Note(checklist = true).convertNoteType().body)
        assertEquals("Introduction\nItem", Note(checklist = true, body = "Introduction",
            items = listOf(CheckItem(text = "Item"))).convertNoteType().body)
    }

    @Test fun sourceNotesCannotBeConverted() {
        for (kind in listOf(BooksWire.KIND, BookNotesWire.KIND, PodcastNotesWire.KIND)) {
            val note = Note(checklist = true, listKind = kind)
            assertFalse(note.canConvert)
            assertEquals(note, note.convertNoteType())
        }
    }
}
