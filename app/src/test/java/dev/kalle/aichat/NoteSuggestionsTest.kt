package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NoteSuggestionsTest {
    @Test fun tagsAndSummaryAreOneCompleteResult() {
        val result = parseNoteSuggestions("""{"tags":["App"],"summary":"Sir Knote · Convert notes into lists"}""", starterTags)
        assertEquals(setOf("App"), result.tags)
        assertEquals("Sir Knote · Convert notes into lists", result.summary)
        assertTrue(parseNoteSuggestions("""{"tags":[],"summary":"Philosophical reflection · Building is the play"}""", starterTags).tags.isEmpty())
        for (reply in listOf("[\"App\"]", """{"tags":["App"]}""", """{"tags":[],"summary":" "}""",
            """{"tags":[],"summary":42}""", """{"tags":[],"summary":"..."}""", """{"tags":["App"],"summary":"unfinished""")) {
            assertTrue(reply, runCatching { parseNoteSuggestions(reply, starterTags) }.isFailure)
        }
        assertTrue(runCatching { parseNoteSuggestions("""{"tags":[],"summary":"Complete looking"}""", starterTags, limited = true) }.isFailure)
    }

    @Test fun elevenWordsAreKeptInFullAndTwelveAreShortenedOnlyForDisplay() {
        val eleven = "Sir Knote · one two three four five six seven eight nine"
        assertEquals(eleven, summaryForOverview(eleven))
        val twelve = "$eleven ten"
        assertEquals("$eleven…", summaryForOverview(twelve))
        val note = Note(checklist = false, body = "Original", summary = twelve, revision = 4, summaryRevision = 4)
        assertEquals(twelve, decodeNote(note.id, note.encode()).summary)
        assertEquals("$eleven…", note.overviewSummary)
    }

    @Test fun legacyNotesQueueTheirFirstSummaryWithoutChangingExistingContent() {
        val old = Note(checklist = true, title = "", items = listOf(CheckItem(text = "Milk")), tags = setOf("Food"), revision = 3, taggedRevision = 3)
        val json = JSONObject(old.encode()).apply { remove("summary"); remove("summaryRev") }
        val loaded = decodeNote(old.id, json.toString())
        assertEquals(old, loaded)
        assertTrue(loaded.needsSummary)
        assertFalse(loaded.needsTags)
        val settled = loaded.copy(summary = "Shopping · Milk", summaryRevision = 3)
        assertFalse(settled.needsSummary)
        assertFalse(settled.copy(revision = 4).needsSummary)
        assertTrue(settled.matches("Shopping"))
    }

    @Test fun linkedSuggestionUpdatesKeepContentRevisionDateAndConcurrentMetadata() {
        val before = Note(checklist = true, title = "Books", listKind = BooksWire.KIND, revision = 5, updated = 99,
            tags = setOf("Books"), items = listOf(CheckItem(text = "Children of Time")))
        val desired = before.copy(summary = "Books · Children of Time to get", summaryRevision = 5)
        val current = before.copy(pinned = true)
        val updated = current.applySuggestionUpdate(before, desired)!!
        assertEquals(desired.summary, updated.summary)
        assertEquals(5L, updated.summaryRevision)
        assertEquals(5L, updated.revision)
        assertEquals(99L, updated.updated)
        assertEquals(before.tags, updated.tags)
        assertTrue(updated.pinned)
        val edited = current.copy(revision = 6, items = emptyList())
        assertEquals(edited, edited.applySuggestionUpdate(before, desired))
        assertNull(current.applySuggestionUpdate(before, desired.copy(body = "A content edit")))
    }

    @Test fun emptyTagCatalogStillAllowsASummaryGrammar() {
        val grammar = noteSuggestionsGrammar(emptyList())
        assertTrue(grammar.contains("tags ::= \"[]\""))
        assertTrue(grammar.contains("summary"))
        assertTrue(grammar.contains("ws ::="))
    }

    @Test fun customTagInstructionsKeepTheirMeaningWithTheCombinedResponseContract() {
        val templates = PromptTemplate.entries.associateWith { it.system } +
            (PromptTemplate.TAGS to "{{shared}}\nPrefer Work for work projects.\n{{tag_catalog}}\nReturn only a tag array.")
        val prompt = assembleSystemPrompt(PromptMode.TAGS, templates, emptyList())
        assertTrue(prompt.contains("Prefer Work for work projects."))
        assertTrue(prompt.contains("Required response for this operation:"))
        assertTrue(prompt.contains("\"summary\":\"context · core point\""))
        assertTrue(prompt.contains("Never invent names or facts."))
    }

    @Test fun theHostAppIsNotInventedAsTheNotesContext() {
        val blund = Note(checklist = false, body = "The undo button in Blund needs to sit beside back and forward.",
            summary = "Sir Knote · Give Undo a dedicated button", summaryRevision = 0)
        assertFalse(blund.needsSummary)
        assertFalse(summaryContextSupported(blund, blund.summary))
        assertTrue(runCatching { NoteSuggestions(emptySet(), blund.summary).forNote(blund) }.isFailure)
        assertEquals("Blund · Give Undo a dedicated button", NoteSuggestions(emptySet(), "Blund · Give Undo a dedicated button").forNote(blund).summary)
        assertTrue(summaryContextSupported(blund.copy(body = "Sir knote notes should convert to lists"), "Sir Knote · Convert notes into lists"))
    }

    @Test fun summariesKeepTheContextBeforeTheCorePoint() {
        val note = Note(checklist = false, body = "Test the ElevenLabs free tier")
        assertFalse(summaryPatternSupported("Time to test ElevenLabs"))
        assertFalse(summaryPatternSupported("ElevenLabs ·"))
        assertFalse(summaryPatternSupported("ElevenLabs · Test · Free tier"))
        assertTrue(runCatching { NoteSuggestions(emptySet(), "Time to test ElevenLabs").forNote(note) }.isFailure)
        assertEquals("ElevenLabs · Test free tier", NoteSuggestions(emptySet(), "ElevenLabs · Test free tier").forNote(note).summary)
        assertFalse(note.copy(summaryRevision = note.revision).needsSummary)
    }

    @Test fun existingTagsAndSummariesIndependentlySurviveEditsAndLegacyFormats() {
        val note = Note(checklist = false, body = "Edited note", revision = 10, taggedRevision = 1,
            summaryRevision = 1)
        assertTrue(note.needsTags)
        assertTrue(note.needsSummary)
        val tagged = note.copy(tags = setOf("Work"))
        assertFalse(tagged.needsTags)
        assertTrue(tagged.needsSummary)
        val summarized = note.copy(summary = "An older summary without the current separator")
        assertTrue(summarized.needsTags)
        assertFalse(summarized.needsSummary)
        val complete = tagged.copy(summary = summarized.summary)
        val restored = decodeNote(complete.id, complete.encode())
        assertFalse(restored.needsTags)
        assertFalse(restored.needsSummary)
        assertFalse(note.copy(body = "").needsTags)
        assertFalse(note.copy(body = "").needsSummary)
    }

    @Test fun linkedTagOnlySuggestionsKeepTheExistingSummaryRevisionAndContentDate() {
        val before = Note(checklist = true, title = "Books", listKind = BooksWire.KIND, revision = 5, updated = 99,
            summary = "An existing summary", summaryRevision = 2)
        val desired = before.copy(tags = setOf("Work"), taggedRevision = 5)
        val current = before.copy(pinned = true)
        val updated = current.applySuggestionUpdate(before, desired)!!
        assertEquals(setOf("Work"), updated.tags)
        assertEquals(5L, updated.taggedRevision)
        assertEquals(before.summary, updated.summary)
        assertEquals(2L, updated.summaryRevision)
        assertEquals(5L, updated.revision)
        assertEquals(99L, updated.updated)
        assertTrue(updated.pinned)
    }
}
