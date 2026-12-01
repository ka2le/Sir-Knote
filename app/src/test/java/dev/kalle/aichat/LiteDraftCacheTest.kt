package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class LiteDraftCacheTest {
    @Test fun sendingTheUnchangedSuggestionUsesItsPreparedDecodeState() {
        assertEquals(DraftReuse.READY, draftReuse(true, true, "More ideas?", "More ideas?", intArrayOf(1, 2), intArrayOf(1, 2)))
    }
    @Test fun appendingWordsReusesOnlyAnUnchangedTokenPrefix() {
        assertEquals(DraftReuse.APPEND, draftReuse(true, false, "More", "More ideas", intArrayOf(1, 2), intArrayOf(1, 2, 3)))
        // The text still starts with the old text, but extending the last word
        // changed its BPE token. Continuing that cache would encode the wrong input.
        assertEquals(DraftReuse.RESTORE, draftReuse(true, false, "imple", "implement", intArrayOf(1, 2), intArrayOf(1, 7)))
    }
    @Test fun editingOrExtendingASealedSuggestionRestoresTheConversationCheckpoint() {
        assertEquals(DraftReuse.RESTORE, draftReuse(true, true, "More ideas?", "Different ideas?", intArrayOf(1, 2), intArrayOf(1, 3)))
        assertEquals(DraftReuse.RESTORE, draftReuse(true, true, "More ideas?", "More ideas? And examples.", intArrayOf(1, 2), intArrayOf(1, 2, 4)))
        assertEquals(DraftReuse.RESTORE, draftReuse(false, false, "", "New text", intArrayOf(), intArrayOf(1)))
    }
}
