package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RowMetadataTest {
    private val fields = """{"nested":{"flag":true,"other":[1,null,{"label":"秘密"}]},"archived":false}"""
    private fun reopen(note: Note) = decodeNote(note.id, note.encode(), live = true)
    private fun read(note: Note) = JSONObject(FoodWire.handle("read", JSONObject().put("id", note.id),
        listOf(note)).response).getJSONObject("list")
    private fun apply(note: Note, request: JSONObject) = FoodWire.handle("apply", request, listOf(note))
    private fun assertNested(meta: JSONObject, flag: Boolean) {
        val nested = meta.getJSONObject("nested")
        assertEquals(flag, nested.getBoolean("flag"))
        assertTrue(nested.getJSONArray("other").isNull(1))
        assertEquals("秘密", nested.getJSONArray("other").getJSONObject(2).getString("label"))
    }

    @Test fun providerPatchesFollowTheIdThroughMovesConflictsAndLegacyEdits() {
        val row = CheckItem(text = "Soup", meta = """{"private":"not shared"}""")
        val original = Note(checklist = true, listKind = "meals", items = listOf(row, CheckItem(text = row.text)))
        val request = read(original)
        val rows = request.getJSONArray("rows")
        rows.getJSONObject(0).put("meta", JSONObject(fields).put("disabled", true))
        val saved = reopen(apply(original, request).save!!)
        val stale = JSONObject(apply(saved, request).response)
        assertEquals("conflict", stale.getString("error"))
        assertFalse(stale.toString().contains("not shared"))
        val edit = stale.getJSONObject("list")
        val current = edit.getJSONArray("rows")
        val first = current.getJSONObject(0)
        assertNested(first.getJSONObject("meta"), true)
        first.put("meta", JSONObject("""{"nested":{"flag":false},"archived":null}"""))
        edit.put("rows", JSONArray(listOf(current.getJSONObject(1), first)))
        val moved = reopen(apply(saved, edit).save!!)
        val legacy = read(moved)
        val line = legacy.getJSONArray("rows").getJSONObject(1)
        line.remove("meta")
        line.put("text", "Stew").put("checked", true)
        val renamed = reopen(apply(moved, legacy).save!!)
        assertTrue(renamed.items.first().meta.isEmpty())
        assertEquals(row.id, renamed.items.last().id)
        assertEquals("not shared", JSONObject(renamed.items.last().meta).getString("private"))
        val meta = read(renamed).getJSONArray("rows").getJSONObject(1).getJSONObject("meta")
        assertNested(meta, false)
        assertTrue(meta.has("archived") && meta.isNull("archived"))
        assertTrue(meta.getBoolean("disabled"))
        assertNull(apply(renamed, read(renamed)).save)
    }

    @Test fun pantryAndShoppingRespectRowPermissionsAndLimits() {
        for (kind in listOf("pantry", "shopping")) {
            val note = Note(checklist = true, listKind = kind)
            val data = read(note)
            val line = JSONObject().put("id", "x").put("checked", false).put("section", false).put("text", "Tea")
            data.getJSONArray("rows").put(line)
            line.put("meta", JSONArray())
            assertThrows(IllegalArgumentException::class.java) { apply(note, data) }
            line.put("meta", JSONObject().put("big", "a".repeat(FoodWire.MAX_CHARS)))
            assertNull(apply(note, data).save)
            line.put("meta", JSONObject(fields))
            val saved = reopen(apply(note, data).save!!)
            val edit = read(saved)
            val meta = edit.getJSONArray("rows").getJSONObject(0).getJSONObject("meta")
            assertNested(meta, true)
            meta.put("archived", true)
            if (kind == "shopping") assertThrows(IllegalArgumentException::class.java) { apply(saved, edit) }
            else assertNotNull(apply(saved, edit).save)
        }
    }

    @Test fun localEditsDeepPasteAndKeepPreservePrivateFieldsWithoutRenderingThem() {
        val row = CheckItem(text = "Tea", meta = fields)
        val note = Note(checklist = true, items = listOf(row, CheckItem(text = "Coffee")))
        val sorted = reopen(note.copy(items = sortedItems(note, "alpha", emptyList())))
        assertEquals(row.id, sorted.items.last().id)
        val patch = sorted.copy(items = listOf(row.copy(meta = """{"nested":{"flag":false}}""")))
        val pasted = sorted.previewDeepPaste(patch.deepCopy(emptyList())).after
        val copy = Note(checklist = true).previewDeepPaste(pasted.deepCopy(listOf(NoteVersion(1, 1, sorted)))).after
        val mapped = mapOf(row.id to "remote")
        val remote = copy.keepContent(mapped)
        val edited = remote.copy(items = listOf(KeepItem("remote", "Black tea", true))).applyTo(copy, mapped)
        assertNested(JSONObject(edited.items.single().meta), false)
        assertFalse(edited.matches("秘密"))
        for (text in listOf(edited.playgroundText(), edited.versionText(), edited.contextDocument().toString(),
            edited.keepContent().json().toString())) assertFalse(text.contains("秘密"))
        assertTrue(edited.copy(items = listOf(row.copy(text = ""))).hasContent)
        val legacy = Note(checklist = true, items = listOf(CheckItem(text = "Milk")))
        assertFalse(JSONObject(legacy.encode()).getJSONArray("items").getJSONObject(0).has("meta"))
        assertEquals(legacy, reopen(legacy))
    }

    @Test fun splitAndMergePreserveIdentityFilesAndOneCopyOfMetadata() {
        val row = CheckItem(text = "Black tea", meta = fields)
        val file = NoteFile(newId(), "tea.png", "image/png", "item:${row.id}", 3, 10)
        val note = Note(checklist = true, items = listOf(row), files = listOf(file))
        for (index in listOf(0, 5)) {
            val split = note.splitItem(row.id, index, index)!!
            assertEquals(row.id, split.items.single { it.meta == fields }.id)
            val merged = note.copy(items = split.items, files = split.files).mergeItemUp(split.items.last().id)!!
            assertEquals(note.items, merged.items)
            assertEquals(note.files, merged.files)
        }
    }

    @Test fun readwingPreservesConcurrentFieldsAndLegacyTextEdits() {
        val first = BooksWire.Row("a", "Book", meta = fields)
        val current = first.copy(meta = JSONObject(fields).put("archived", true).toString())
        val after = first.copy(meta = """{"nested":{"flag":false},"archived":false}""")
        val merged = BooksWire.merge(listOf(current), listOf(first), BooksWire.decode(BooksWire.encode(listOf(after))))
        val linked = reopen(Note(checklist = true, listKind = BooksWire.KIND).withRows(merged))
        val meta = JSONObject(linked.rows().single().meta)
        assertTrue(meta.getBoolean("archived"))
        assertNested(meta, false)
        val old = BookNotesWire.Entry("id", "Comment")
        val added = BookNotesWire.decode(BookNotesWire.encode(listOf(old.copy(meta = fields))))
        val edited = BookNotesWire.merge(added, listOf(old), listOf(old.copy(text = "Edited")))
        val note = reopen(Note(checklist = true, listKind = BookNotesWire.KIND).withEntries(edited))
        assertNested(JSONObject(note.entries().single().meta), true)
    }

    @Test fun podcastEditsKeepUnsharedFieldsAndAnchors() {
        val row = CheckItem(text = "Thought", meta = """{"private":42}""",
            podcastPosition = PodcastNotesWire.Position("episode", "Title", 100))
        val note = Note(checklist = true, listKind = PodcastNotesWire.KIND, items = listOf(row))
        val before = note.podcastEntries()
        val after = PodcastNotesWire.decode(PodcastNotesWire.encode(listOf(before.single().copy(meta = fields))))
        val linked = reopen(note.withPodcastEntries(PodcastNotesWire.merge(before, before, after)))
        val edited = linked.withPodcastEntries(PodcastNotesWire.merge(linked.podcastEntries(), before,
            listOf(before.single().copy(text = "Edited"))))
        assertEquals(42, JSONObject(edited.items.single().meta).getInt("private"))
        assertEquals(row.podcastPosition, edited.items.single().podcastPosition)
        assertFalse(PodcastNotesWire.encode(edited.podcastEntries()).contains("private"))
        assertNested(JSONObject(edited.podcastEntries().single().meta), true)
    }
}
