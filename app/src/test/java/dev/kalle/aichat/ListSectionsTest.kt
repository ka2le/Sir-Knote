package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ListSectionsTest {
    private val green = 0xFF91DBADL
    private val blue = 0xFF8FBFF7L

    @Test fun colorsFollowBoundariesIncludingUnnamedAndUncoloredSections() {
        val rows = listOf(CheckItem(text = "Before"),
            CheckItem(section = true, text = "First", sectionColor = green, colorBelow = true),
            CheckItem(text = "Checked", checked = true), CheckItem(text = "Unchecked"),
            CheckItem(section = true, sectionColor = blue, colorBelow = false), CheckItem(text = "No inherited color"),
            CheckItem(section = true), CheckItem(text = "Also no color"))
        assertEquals(mapOf(rows[1].id to green, rows[2].id to green, rows[3].id to green, rows[4].id to blue), rows.sectionColors())
        val moved = listOf(rows[0], rows[1], rows[2], rows[4], rows[3])
        assertFalse(moved.sectionColors().containsKey(rows[3].id))
        assertTrue((rows - rows[4]).sectionColors().containsKey(rows[5].id))
    }

    @Test fun sectionsAndLegacyRowsSurviveStorageRoundTrips() {
        val note = Note(checklist = true, items = listOf(CheckItem(text = "Old", checked = true),
            CheckItem(section = true, text = "Cold food", sectionColor = blue), CheckItem(section = true, colorBelow = false)))
        assertTrue(note.items[1].colorBelow)
        assertFalse(note.items[2].colorBelow)
        assertEquals(note, decodeNote(note.id, note.encode()))
        val legacy = JSONObject(note.encode()).apply { getJSONArray("items").getJSONObject(0).apply {
            remove("section"); remove("sectionColor"); remove("colorBelow")
        } }
        assertEquals(note.items[0], decodeNote(note.id, legacy.toString()).items[0])
        assertTrue(Note(checklist = true, items = listOf(CheckItem(section = true))).hasContent)
    }

    @Test fun sortingDoesNotMoveItemsAcrossSectionBoundaries() {
        val rows = listOf(CheckItem(text = "Z"), CheckItem(text = "A"), CheckItem(section = true, text = "B", sectionColor = green),
            CheckItem(text = "D", checked = true), CheckItem(text = "C"), CheckItem(section = true), CheckItem(text = "F"))
        val note = Note(checklist = true, items = rows)
        assertEquals(listOf(rows[1], rows[0], rows[2], rows[3], rows[4], rows[5], rows[6]), sortedItems(note, "alpha", emptyList()))
    }

    @Test fun shoppingSortKeepsDividersAndTheirProductsTogether() {
        val rows = listOf(CheckItem(section = true, text = "Dinner", sectionColor = blue, colorBelow = true),
            CheckItem(text = "Milk"), CheckItem(text = "Completed", checked = true), CheckItem(text = "Apples"),
            CheckItem(section = true, text = "Tomorrow"), CheckItem(text = "Milk"), CheckItem(text = "Apples"))
        val shop = Note(checklist = true, listKind = "shopping", items = rows)
        val route = Note(checklist = true, items = listOf(CheckItem(text = "Fruit"), CheckItem(text = "Dairy")))
        val sort = ShoppingSort(shop, route)
        assertEquals(setOf("item_2", "item_4", "item_6", "item_7"), sort.products.keys)
        val sorted = shop.applyFields(sort.parse("""{"item_2":"Dairy","item_4":"Fruit","item_6":"Dairy","item_7":"Fruit"}""").fields)
        assertEquals(listOf(rows[0], rows[3], rows[2], rows[1], rows[4], rows[6], rows[5]), sorted.items)
        assertEquals(rows.sectionColors(), sorted.items.sectionColors())
    }

    @Test fun sectionsStayDistinctInCopyContextAndAiEdits() {
        val row = CheckItem(section = true, text = "Frozen", sectionColor = blue, colorBelow = true)
        val note = Note(checklist = true, items = listOf(row, CheckItem(text = "Peas", checked = true)))
        assertEquals("── Frozen ──\n[x] Peas", note.playgroundText())
        assertTrue(note.contextDocument().getJSONArray("items").getJSONObject(0).getBoolean("section"))
        assertFalse(note.actionDocument(false).fields.containsKey("checked_1"))
        val edited = note.applyFields(mapOf("item_1" to "Cold food", "checked_1" to "true"))
        assertEquals(row.copy(text = "Cold food"), edited.items[0])
    }
}
