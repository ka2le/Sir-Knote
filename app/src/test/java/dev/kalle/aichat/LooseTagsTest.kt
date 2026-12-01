package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class LooseTagsTest {
    @Test fun newSubjectsCoexistWithMultipleConfiguredTagsAndReuseNames() {
        val suggestions = parseNoteSuggestions("""{"tags":["Game","Idea"],"new_tags":[" Harry Potter ","harry potter"],"summary":"Harry Potter · A new game idea"}""", starterTags)
        assertEquals(setOf("Game", "Idea"), suggestions.tags)
        assertEquals(setOf("Harry Potter"), suggestions.newTags)
        val first = resolveSuggestedTags(suggestions, starterTags)
        assertEquals(setOf("Game", "Idea", "Harry Potter"), first.names)
        assertTrue(first.created.single().loose)
        val second = resolveSuggestedTags(suggestions.copy(newTags = setOf("harry potter", "game")), starterTags + first.created)
        assertTrue(second.created.isEmpty())
        assertEquals(first.names, second.names)
    }

    @Test fun removedCatalogTagsAreNotRecreatedByStaleResults() {
        val result = resolveSuggestedTags(NoteSuggestions(setOf("Work"), "Work · An idea"), starterTags.filterNot { it.name == "Work" })
        assertTrue(result.names.isEmpty())
        assertTrue(result.created.isEmpty())
    }

    @Test fun malformedOrCutOffDiscoveryCannotPartlyApply() {
        for (proposal in listOf("null", "42", "[42]", "[\"\"]", "[\"${"a".repeat(61)}\"]")) {
            assertTrue(proposal, runCatching { parseNoteSuggestions("""{"tags":[],"new_tags":$proposal,"summary":"Book · An idea"}""", starterTags) }.isFailure)
        }
        assertTrue(runCatching { parseNoteSuggestions("""{"tags":[],"new_tags":["Harry Potter"],"summary":"Book · An idea"}""", starterTags, true) }.isFailure)
        assertTrue(parseNoteSuggestions("""{"tags":[],"summary":"Book · An idea"}""", starterTags).newTags.isEmpty())
    }

    @Test fun sortingKeepsPinsAndManualOrderIntact() {
        val a = Note(id = "a", checklist = false, title = "Zebra", updated = 10, overviewOrder = 0)
        val b = Note(id = "b", checklist = false, title = "apple", updated = 20, overviewOrder = 1)
        val p = Note(id = "pin", checklist = false, title = "Pinned", pinned = true, updated = 1)
        val notes = listOf(a, b, p)
        assertEquals(listOf(p, a, b), notes.sortedOverview(NoteSort.MANUAL))
        assertEquals(listOf(p, b, a), notes.sortedOverview(NoteSort.NEWEST))
        assertEquals(listOf(p, a, b), notes.sortedOverview(NoteSort.OLDEST))
        assertEquals(listOf(p, b, a), notes.sortedOverview(NoteSort.TITLE))
        assertEquals(0L, a.overviewOrder)
    }
}
