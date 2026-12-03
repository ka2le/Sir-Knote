package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TimestampedListTest {
    @Test fun metadataRoundTripsAndOldRowsStillDecode() {
        val row = TimestampedList.edit(CheckItem(text = "An entry"), "2026-12-02 14:35")
        val note = Note(checklist = true, listKind = TimestampedList.KIND, items = listOf(row))
        assertEquals(note, decodeNote(note.id, note.encode()))
        assertEquals(TimestampedList.KIND, decodeNote(note.id, note.encode()).effectiveKind())
        val legacy = JSONObject(note.encode()).apply {
            put("kind", "plain")
            getJSONArray("items").getJSONObject(0).apply { remove("timestamp"); remove("timestampDraft") }
        }
        assertNull(decodeNote(note.id, legacy.toString()).items.single().timestamp)
    }

    @Test fun invalidDraftPersistsWithoutLosingLastValidTimeAndCanBeRepaired() {
        val row = TimestampedList.edit(CheckItem(), "2026-12-02 14:35")
        val invalid = TimestampedList.edit(row, "2026-02-30 14:35")
        assertEquals(row.timestamp, invalid.timestamp)
        assertEquals("2026-02-30 14:35", TimestampedList.display(invalid))
        val note = Note(checklist = true, items = listOf(invalid))
        assertEquals(invalid, decodeNote(note.id, note.encode()).items.single())
        val repaired = TimestampedList.edit(invalid, "2026-02-28 09:07")
        assertNull(repaired.timestampDraft)
        assertEquals("2026-02-28 09:07", TimestampedList.display(repaired))
        assertNotEquals(row.timestamp, repaired.timestamp)
        assertNotNull(TimestampedList.edit(row, "2026-12-02 24:00").timestampDraft)
    }

    @Test fun selectingTypeStampsRowsOnceAndKeepsExistingMetadataAndSections() {
        val row = CheckItem(text = "Existing", timestamp = 42)
        val blank = CheckItem(text = "Needs a time")
        val section = CheckItem(section = true)
        val note = Note(checklist = true, items = listOf(row, blank, section)).withListKind(TimestampedList.KIND, 100)
        assertEquals(listOf(42L, 100L, null), note.items.map { it.timestamp })
        assertEquals(note.items, note.withListKind("plain").withListKind(TimestampedList.KIND, 200).items)
    }

    @Test fun timeSortIsStableOldestFirstWithInvalidTimesLastAndSectionBoundariesPreserved() {
        val late = CheckItem(text = "Late", timestamp = 30)
        val early = CheckItem(text = "Early", timestamp = 10)
        val same = CheckItem(text = "Same", timestamp = 10, checked = true)
        val invalid = late.copy(id = "draft", timestampDraft = "unfinished")
        val missing = CheckItem(text = "No time")
        val section = CheckItem(section = true, text = "Next")
        val laterSection = CheckItem(timestamp = 1)
        val note = Note(checklist = true, listKind = TimestampedList.KIND,
            items = listOf(late, invalid, early, same, missing, section, laterSection))
        assertEquals(listOf(early, same, late, invalid, missing, section, laterSection), sortedItems(note, "time", emptyList()))
    }

    @Test fun enterGetsCurrentTimeWithoutCopyingOrChangingTheOriginalTimestamp() {
        val source = CheckItem(text = "First second", timestamp = 42)
        val now = System.currentTimeMillis()
        val split = Note(checklist = true, listKind = TimestampedList.KIND, items = listOf(source)).splitItem(source.id, 6, 6)!!
        assertEquals(42L, split.items[0].timestamp)
        assertEquals("second", split.items[1].text)
        assertTrue(split.items[1].timestamp!! in now..System.currentTimeMillis())
        assertEquals(0, split.cursor)
    }

    @Test fun keepUpdatesPreserveLocalTimesAndStampOnlyNewOrdinaryRows() {
        val row = CheckItem(id = "existing", text = "Before", timestamp = 42)
        val note = Note(checklist = true, listKind = TimestampedList.KIND, items = listOf(row))
        val now = System.currentTimeMillis()
        val merged = KeepContent("Title", "", listOf(KeepItem("existing", "After", true),
            KeepItem("new", "New row", false), KeepItem("section", "Heading", false, true))).applyTo(note)
        assertEquals(42L, merged.items[0].timestamp)
        assertTrue(merged.items[1].timestamp!! in now..System.currentTimeMillis())
        assertNull(merged.items[2].timestamp)
    }

    @Test fun pageAdditionsGetATimeAndCopyIncludesTheTimestamp() {
        val now = System.currentTimeMillis()
        val note = Note(checklist = true, listKind = TimestampedList.KIND).applyFields(mapOf("add_items" to "A new entry"))
        assertTrue(note.items.single().timestamp!! in now..System.currentTimeMillis())
        assertTrue(note.playgroundText().contains("${TimestampedList.display(note.items.single())} · A new entry"))
    }
}
