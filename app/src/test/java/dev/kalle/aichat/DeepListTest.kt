package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DeepListTest {
    private val first = CheckItem(text = "Frukt", section = true, sectionColor = 4294967295L, colorBelow = false)
    private val apple = CheckItem(text = "Äpple", checked = true, checkedAt = 1234567890123L)
    private val original = Note(checklist = true, title = "Vecka", listKind = "shopping",
        items = listOf(CheckItem(text = "Loose"), first, apple, CheckItem(text = "Äpple")))
    @Test fun foodPasteColorsOnlyNewImplicitDividers() {
        val data = """{"food":1,"meals":{"sections":[
            {"id":"a","text":"Family","items":[{"id":"b","text":"Soup"}]},
            {"id":"c","text":"New","items":[],"sectionColor":null},
            {"id":"d","text":"Later","items":[],"colorBelow":false}
        ]}}"""
        val result = Note(checklist = true).previewDeepPaste(data).after
        assertEquals(mapOf("a" to YOLK, "b" to YOLK), result.items.sectionColors())
        val cleared = result.copy(items = result.items.map { it.copy(sectionColor = null) })
        assertEquals(cleared, cleared.previewDeepPaste(data).after)
        assertEquals(cleared.items, Note(checklist = true).previewDeepPaste(cleared.deepCopy(emptyList())).after.items)
    }
    @Test fun historyKeepsTimeOrderAndOnlyThisList() {
        val older = original.copy(items = listOf(first, apple.copy(checked = false, checkedAt = 0)))
        val records = listOf(NoteVersion(4, 444, original), NoteVersion(3, 333, older),
            NoteVersion(1, 111, older.copy(id = "another")))
        val text = original.deepCopy(records)
        val root = JSONObject(text)
        val versions = root.getJSONArray("versions")
        assertEquals(2, versions.length())
        assertEquals(333L, versions.getJSONObject(1).getLong("savedAt"))
        assertEquals(5, root.getJSONArray("versionRows").length())
        val order = versions.getJSONObject(1).getJSONArray("order")
        assertFalse(root.getJSONArray("versionRows").getJSONObject(order.getInt(1)).getBoolean("checked"))
        assertEquals(original, original.previewDeepPaste(text).after)
        val blank = Note(checklist = true, items = listOf(CheckItem()))
        assertEquals(original.copy(id = blank.id, updated = blank.updated), blank.previewDeepPaste(text).after)
    }
    @Test fun renameCheckAndMoveByIdPreserveOthers() {
        val next = original.copy(items = listOf(apple.copy(text = "Päron"), first.copy(text = "Grönt")))
        val pasted = original.previewDeepPaste(next.deepCopy(emptyList())).after
        assertEquals(4, pasted.items.size)
        assertEquals(apple.id, pasted.items.first().id)
        assertEquals(apple.checkedAt, pasted.items.first().checkedAt)
        assertEquals("Grönt", pasted.items[2].text)
        assertEquals(pasted, pasted.previewDeepPaste(next.deepCopy(emptyList())).after)
    }
    @Test fun compatibleWithFoodListsAndCombinedObjects() {
        for (kind in foodListLabels.keys) {
            val empty = Note(checklist = true).chooseListKind(kind)
            val filled = empty.copy(items = empty.items + CheckItem(text = "Ägg"))
            val data = JSONObject(filled.deepCopy(emptyList()))
            assertEquals(1, data.getInt("food"))
            data.remove("knote")
            val target = Note(checklist = true).chooseListKind(kind)
            val result = target.previewDeepPaste(data.toString()).after
            assertEquals(filled.items, result.items)
            assertEquals(target.id, result.id)
            val combined = JSONObject().put("food", 1).put(kind, data)
                .put(if (kind == "meals") "pantry" else "meals", JSONObject())
            assertEquals(result, target.previewDeepPaste(combined.toString()).after)
        }
    }
    @Test fun rejectsWrongKindMalformedAndConflictingIds() {
        val copy = original.deepCopy(emptyList())
        val duplicate = original.copy(items = listOf(first, first)).deepCopy(emptyList())
        val bad = original.copy(items = listOf(apple.copy(id = first.id))).deepCopy(emptyList())
        val meal = Note(checklist = true).chooseListKind("meals")
        for (value in listOf("foo", copy + copy, copy.dropLast(5), duplicate, bad, meal.deepCopy(emptyList())))
            assertTrue(runCatching { original.previewDeepPaste(value) }.isFailure)
        assertFalse(Note(checklist = false).supportsDeepList)
    }
}
