package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class ListTypeTagsTest {
    @Test fun everyListTypeHasASearchableTagIncludingExistingAndLinkedLists() {
        val expected = mapOf("plain" to "General", "shopping" to "Shopping", "store_order" to "Store order",
            "storage" to "Storage", TimestampedList.KIND to "Time stamped", BooksWire.KIND to "Books to get",
            BookNotesWire.KIND to "Book notes", PodcastNotesWire.KIND to "Podcast")
        for ((kind, name) in expected) {
            val note = Note(checklist = true, title = "Unrelated title", listKind = kind, tags = setOf("Work"),
                revision = 7, taggedRevision = 3, updated = 123)
            val restored = decodeNote(note.id, note.encode())
            assertEquals(note, restored)
            assertEquals(name, restored.listTypeTag?.name)
            assertTrue(restored.matches(name))
            assertEquals(setOf("Work", name), restored.displayTags(starterTags).map { it.name }.toSet())
            assertEquals(setOf("Work"), restored.tags)
        }
        assertNull(Note(checklist = false).listTypeTag)
        assertNull(Note(checklist = false, listKind = "shopping").listTypeTag)
        assertNull(Note(checklist = true, promptTemplate = PromptTemplate.TAGS).listTypeTag)
    }

    @Test fun typeChangesAndUndoSwitchOnlyTheAutomaticTag() {
        val before = Note(checklist = true, listKind = "shopping", tags = setOf("Food"))
        val changed = before.copy(listKind = "storage")
        val catalog = starterTags.withListTypeTags()
        assertTrue(before.matchesTagFilters(catalog, listOf("list-type:shopping", "Food")))
        assertFalse(changed.matchesTagFilters(catalog, listOf("list-type:shopping")))
        assertTrue(changed.matchesTagFilters(catalog, listOf("list-type:storage", "Food")))
        assertFalse(changed.matchesTagFilters(catalog, listOf("list-type:storage", "Work")))
        val undone = changed.copy(listKind = before.listKind)
        assertEquals(before.displayTags(catalog), undone.displayTags(catalog))
        assertEquals(before.tags, changed.tags)
        assertFalse(changed.copy(checklist = false).hasTag(listTypeTags.getValue("storage")))
    }

    @Test fun existingTagIdentityColourAndManualAssignmentsAreReusedWithoutDuplicates() {
        val existing = NoteTag("podcast", 0xFF123456, id = "existing-podcast", loose = true)
        val catalog = (starterTags + existing).withListTypeTags()
        assertEquals(listOf(existing), catalog.filter { it.name.equals("Podcast", true) })
        assertEquals(catalog, catalog.withListTypeTags())
        val podcast = Note(checklist = true, listKind = PodcastNotesWire.KIND)
        val manual = Note(checklist = false, tags = setOf("podcast"))
        assertTrue(podcast.matchesTagFilters(catalog, listOf(existing.id)))
        assertTrue(manual.matchesTagFilters(catalog, listOf(existing.id)))
        assertEquals(listOf(existing), podcast.displayTags(catalog))
        assertEquals(2, listOf(podcast, manual).count { it.hasTag(existing) })
        assertTrue(manual.copy(tags = emptySet()).displayTags(catalog).isEmpty())
    }
}
