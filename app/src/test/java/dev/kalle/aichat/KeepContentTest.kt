package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KeepContentTest {
    @Test fun existingTextBaselinesStillRead() {
        val content = KeepContent.read(JSONObject("""{"title":"Old note","body":"Saved text"}"""))
        assertNull(content.items)
        assertEquals("Saved text", content.body)
    }
    @Test fun sectionsRetainLocalColoursWhenRemoteTitlesChange() {
        val local = Note(checklist = true, items = listOf(CheckItem(id = "section", text = "Frozen", section = true,
            sectionColor = 0xFF91DBAD, colorBelow = true), CheckItem(id = "item", text = "Peas", checked = true)))
        val remote = KeepContent("Shopping", "", listOf(KeepItem("section", "Vegetables", false, true), KeepItem("item", "Peas", true)))
        val updated = remote.applyTo(local)
        assertEquals("Vegetables", updated.items[0].text)
        assertTrue(updated.items[0].section)
        assertEquals(local.items[0].sectionColor, updated.items[0].sectionColor)
        assertTrue(updated.items[0].colorBelow)
        assertTrue(remote.applyTo(Note(checklist = true)).items[0].colorBelow)
        assertFalse(remote.applyTo(local.copy(items = local.items.map { it.copy(colorBelow = false) })).items[0].colorBelow)
        assertTrue(updated.items[1].checked)
        assertEquals(remote, KeepContent.read(remote.json()))
    }
    @Test fun itemConvertedToSectionInKeepColorsItsChildrenByDefault() {
        val local = Note(checklist = true, items = listOf(CheckItem(id = "s", text = "Frozen")))
        val remote = KeepContent("Shopping", "", listOf(KeepItem("s", "Frozen", false, true), KeepItem("i", "Peas", false)))
        val rows = remote.applyTo(local).items
        assertEquals(CheckItem(id = "s", text = "Frozen", section = true), rows.first())
        assertEquals(0xFF91DBADL, listOf(rows.first().copy(sectionColor = 0xFF91DBADL), rows.last()).sectionColors()["i"])
    }
    @Test fun sectionListsPreserveCheckedItemPositions() {
        val local = Note(checklist = true, items = listOf(CheckItem(id = "s", section = true),
            CheckItem(id = "checked", text = "Done", checked = true), CheckItem(id = "todo", text = "Next")))
        assertEquals(listOf("s", "checked", "todo"), local.keepContent().items!!.map { it.id })
        assertEquals(listOf("todo", "checked"), local.copy(items = local.items.drop(1)).keepContent().items!!.map { it.id })
    }
    @Test fun assignedKeepIdsPreserveEditorIdentityAndColour() {
        val local = Note(checklist = true, items = listOf(CheckItem(id = "local-row", text = "Frozen", section = true,
            sectionColor = 0xFF91DBAD, colorBelow = true)))
        val ids = mapOf("local-row" to "keep-row")
        val remote = KeepContent("Shopping", "", listOf(KeepItem("keep-row", "Cold food", false, true)))
        val updated = remote.applyTo(local, ids)
        assertEquals("local-row", updated.items.single().id)
        assertEquals(local.items.single().sectionColor, updated.items.single().sectionColor)
        assertEquals(remote, updated.keepContent(ids))
    }
}
