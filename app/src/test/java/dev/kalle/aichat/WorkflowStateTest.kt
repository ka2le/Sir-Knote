package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class WorkflowStateTest {
    @Test fun instructionDraftsSurviveReopenAndRestartWithoutCrossingScopes() {
        var saved = "{}"
        val drafts = ActionDrafts { saved = it }
        val a = ActionPage.NoteEditor("a")
        val b = ActionPage.NoteEditor("b")
        drafts.put(a, "Rewrite only the final sentence")
        drafts.put(b, "Keep every item")
        val restored = ActionDrafts(saved)
        assertEquals("Rewrite only the final sentence", restored.get(a))
        assertEquals("Keep every item", restored.get(b))
        assertEquals("", restored.get(ActionPage.NoteEditor("a", true)))
        drafts.put(a, "")
        assertEquals("", ActionDrafts(saved).get(a))
    }
    @Test fun overviewDraftScopeIsOrderIndependentButNotMembershipIndependent() {
        val drafts = ActionDrafts()
        drafts.put(ActionPage.Notes(listOf("b", "a")), "Rename these")
        assertEquals("Rename these", drafts.get(ActionPage.Notes(listOf("a", "b"))))
        assertEquals("", drafts.get(ActionPage.Notes(listOf("a"))))
    }
    @Test fun searchLocatesDeepTextAndSpecificCheckedDuplicateRow() {
        val text = "Intro\n".repeat(80) + "Needle at the end"
        assertEquals(NoteMatch("body", text.indexOf("Needle"), text.indexOf("Needle") + 6),
            Note(checklist = false, body = text).findMatch("needle"))
        val note = Note(checklist = true, items = listOf(CheckItem(id = "one", text = "Milk"),
            CheckItem(id = "two", text = "Oat milk", checked = true)))
        assertEquals(NoteMatch("item:two", 0, 3), note.findMatch("oat"))
        assertNull(note.findMatch("  "))
    }
    @Test fun missingAndEmptyRoutesHaveDistinctRepairs() {
        val list = Note(id = "shopping", checklist = true, listKind = "shopping")
        val missing = runCatching { StoreOrders(emptyList()).forSort(list.copy(storeOrderId = "deleted")) }.exceptionOrNull()!!
        assertEquals(NoteRepair.STORE_ORDER, missing.noteRepair())
        val route = Note(id = "route", checklist = true, title = "My route", listKind = "store_order")
        assertEquals(NoteRepair.ROUTE, runCatching { StoreOrders(listOf(route)).forSort(list) }.exceptionOrNull()!!.noteRepair())
        assertNull(IllegalStateException("The model cited a missing or ambiguous store section").noteRepair())
    }
    @Test fun malformedDraftStorageIsRecoverableAndHistoryIsBounded() {
        var saved = ""
        val drafts = ActionDrafts("bad json") { saved = it }
        repeat(40) { drafts.put(ActionPage.NoteEditor("$it"), "Draft $it") }
        assertEquals("", drafts.get(ActionPage.NoteEditor("0")))
        assertEquals("Draft 39", ActionDrafts(saved).get(ActionPage.NoteEditor("39")))
        val restarted = ActionDrafts(saved)
        restarted.put(ActionPage.NoteEditor("40"), "New draft")
        assertEquals("", restarted.get(ActionPage.NoteEditor("8")))
        assertEquals("Draft 9", restarted.get(ActionPage.NoteEditor("9")))
    }
}
