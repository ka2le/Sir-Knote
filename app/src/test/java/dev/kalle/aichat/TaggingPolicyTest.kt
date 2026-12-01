package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class TaggingPolicyTest {
    @Test fun specialListsNeverReceiveAutomaticTags() {
        for (kind in listOf("shopping", "storage", "store_order")) {
            for (tags in listOf(emptySet(), setOf("Food"))) {
                val note = Note(checklist = true, listKind = kind, tags = tags, revision = 2)
                assertFalse(note.allowsAutoTag(synced = false))
                assertFalse(note.allowsAutoTag(synced = true))
            }
        }
        assertFalse(Note(checklist = false, promptTemplate = PromptTemplate.CHAT).allowsAutoTag(false))
    }

    @Test fun syncedGeneralListsKeepTheirTagsAfterContentChanges() {
        val note = Note(checklist = true, tags = setOf("Organisation"), revision = 1, taggedRevision = 1)
        val edited = note.copy(items = listOf(CheckItem(text = "Milk")), revision = 2)
        assertFalse(edited.needsTags)
        assertFalse(edited.allowsAutoTag(synced = true))
        assertTrue(edited.allowsAutoTag(synced = false))
    }

    @Test fun untaggedSyncedListsCanReceiveTheirFirstTag() {
        val note = Note(checklist = true, items = listOf(CheckItem(text = "Milk")), revision = 1)
        assertTrue(note.allowsAutoTag(synced = true))
        assertFalse(note.copy(tags = setOf("Food")).allowsAutoTag(synced = true))
    }

    @Test fun ordinaryNotesAndLocalListsRemainEligible() {
        val text = Note(checklist = false, title = "Shopping ideas", tags = setOf("Idea"))
        assertTrue(text.allowsAutoTag(synced = false))
        assertTrue(text.allowsAutoTag(synced = true))
        assertTrue(text.copy(checklist = true).allowsAutoTag(synced = false))
    }
}
