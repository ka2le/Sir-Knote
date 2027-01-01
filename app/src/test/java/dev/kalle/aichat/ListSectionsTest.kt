package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ListSectionsTest {
    @Test fun onlyCheckedDuplicatesGetAVisibleSectionCueAndMovingRecomputesIt() {
        val left = CheckItem(section = true, text = "Left")
        val right = CheckItem(section = true, text = "Right")
        val a = CheckItem(text = "Tape", checked = true)
        val b = CheckItem(text = " tape ", checked = true)
        val c = CheckItem(text = "Keys", checked = true)
        val rows = listOf(left, a, right, b, c)
        assertEquals(mapOf(a.id to DuplicateItemLabel("Left", "Left"), b.id to DuplicateItemLabel("Right", "Right")),
            rows.duplicateItemLabels())
        assertEquals("Left", listOf(right, b, left, a).duplicateItemLabels()[a.id]?.checkedSection)
        assertEquals("Right", listOf(left, b, right, a).duplicateItemLabels()[a.id]?.checkedSection)
        val oneChecked = listOf(left, a, right, b.copy(checked = false)).duplicateItemLabels()
        assertEquals(DuplicateItemLabel("Left", "Left"), oneChecked[a.id])
        assertEquals(DuplicateItemLabel("Right", null), oneChecked[b.id])
        assertNull(listOf(left, a, b.copy(checked = false)).duplicateItemLabels().getValue(a.id).checkedSection)
        val oneSection = listOf(left, a, b).duplicateItemLabels()
        assertEquals(DuplicateItemLabel("Left · 1", "Left · 1"), oneSection[a.id])
        assertEquals(DuplicateItemLabel("Left · 2", "Left · 2"), oneSection[b.id])
        assertNull(listOf(a, b).duplicateItemLabels()[a.id]?.checkedSection)
    }

    @Test fun checkedCueFollowsCrossSectionNameCollisionsThroughCheckingAndRenaming() {
        val stage = CheckItem(section = true, text = "Stage")
        val desk = CheckItem(section = true, text = "Desk")
        val tape = CheckItem(text = "Black tape", checked = true)
        val spare = CheckItem(text = "Black tape")
        val clamps = CheckItem(text = "Clamps", checked = true)
        fun cues(first: CheckItem, second: CheckItem): List<String> {
            val rows = listOf(stage, first, clamps, desk, second)
            val labels = rows.duplicateItemLabels()
            return rows.visibleSectionRows(setOf(stage.id, desk.id)).visible.mapNotNull { labels[it.id]?.checkedSection }
        }
        assertEquals(listOf("Stage"), cues(tape, spare))
        assertEquals(listOf("Stage", "Desk"), cues(tape, spare.copy(checked = true)))
        assertEquals(listOf("Stage"), cues(tape, spare))
        assertEquals(emptyList<String>(), cues(tape, spare.copy(text = "Paper")))
        assertEquals(listOf("Stage"), cues(tape, spare))
        assertEquals(emptyList<String>(), cues(tape.copy(checked = false), spare))
        assertEquals(emptyList<String>(), cues(tape.copy(text = ""), spare.copy(text = " ")))
    }

    @Test fun checkedBlanksStaySeparateFromProgressUntilNamedOrGivenAnAttachment() {
        val ribbon = CheckItem(text = "Ribbon", checked = true)
        val blank = CheckItem(checked = true)
        val other = CheckItem()
        val list = Note(checklist = true, items = listOf(CheckItem(section = true, text = "Crafts"),
            ribbon, CheckItem(text = "Glue"), blank, other))
        fun heading(note: Note) = note.checkedHeading(note.items.filter { it.checked })
        assertEquals(2, list.items.count(list::countsTowardProgress))
        assertEquals("Checked  ·  1 + 1 blank", heading(list))
        assertEquals("Checked  ·  1 + 1 blank", heading(list.withFieldText("item:${blank.id}", " \t")))
        val named = list.withFieldText("item:${blank.id}", "Thread")
        assertEquals(3, named.items.count(named::countsTowardProgress))
        assertEquals("Checked  ·  2", heading(named))
        assertEquals("Checked  ·  1 + 1 blank", heading(named.withFieldText("item:${blank.id}", "")))
        assertEquals("Checked  ·  1", heading(list.copy(items = list.items - blank)))
        assertEquals("Checked  ·  1 + 2 blanks", heading(list.copy(items = list.items.map {
            if (it.id == other.id) it.copy(checked = true) else it
        })))
        assertEquals("Checked  ·  0 + 1 blank", list.checkedHeading(listOf(blank)))
        val file = NoteFile(newId(), "thread.pdf", "application/pdf", field = "item:${blank.id}")
        assertEquals("Checked  ·  2", heading(list.copy(files = listOf(file))))
    }

    @Test fun ambiguousSectionNamesAndLooseRowsStayDistinct() {
        val rows = listOf(CheckItem(text = "Tape", checked = true), CheckItem(text = "Bay", section = true),
            CheckItem(text = "Tape", checked = true), CheckItem(text = "Bay", section = true),
            CheckItem(text = "Tape", checked = true), CheckItem(section = true), CheckItem(text = "Tape", checked = true))
        val labels = rows.duplicateItemLabels()
        assertEquals(listOf("No section", "Bay · 1", "Bay · 2", "Untitled section · 3"),
            rows.mapNotNull { labels[it.id]?.checkedSection })
    }

    private val green = 0xFF91DBADL
    private val blue = 0xFF8FBFF7L

    @Test fun draggingBetweenSectionsPreservesAllChildrenInBothDirections() {
        val loose = CheckItem(text = "Loose")
        val a = CheckItem(section = true, text = "Same", sectionColor = green)
        val b = CheckItem(section = true, text = "Same", sectionColor = blue)
        val c = CheckItem(section = true)
        val first = listOf(a, CheckItem(text = "A"), CheckItem(text = "Done", checked = true))
        val second = listOf(b, CheckItem(text = "B"), CheckItem(text = "Hidden"))
        val last = listOf(c, CheckItem(text = "C"), CheckItem(text = "Done", checked = true))
        val note = Note(checklist = true, items = listOf(loose) + first + second + last)
        val visible = note.items.visibleSectionRows(setOf(a.id, c.id)).visible - second.last()
        val afterA = visible.sectionDrop(c.id, DropSlot(a.id, true))!!
        val beforeB = visible.sectionDrop(c.id, DropSlot(second[1].id, false))!!
        assertEquals(DropSlot(a.id, true), afterA)
        assertEquals(DropSlot(b.id, false), beforeB)
        val moved = note.moveChecklistItem(c.id, afterA.id, afterA.after)
        assertEquals(listOf(loose) + first + last + second, moved.items)
        assertEquals(moved, note.moveChecklistItem(c.id, beforeB.id, beforeB.after))
        assertEquals(note, moved.moveChecklistItem(c.id, second[1].id, true))
        assertEquals(note.items.sectionColors(), moved.items.sectionColors())
        assertEquals(moved, decodeNote(moved.id, moved.encode()))
    }

    @Test fun emptySectionCannotSplitAnotherSectionOrClaimLooseRows() {
        val loose = CheckItem(text = "Loose")
        val empty = CheckItem(section = true)
        val heading = CheckItem(section = true)
        val child = CheckItem(text = "First")
        val other = CheckItem(text = "Second")
        val note = Note(checklist = true, items = listOf(loose, empty, heading, child, other))
        assertNull(note.items.sectionDrop(empty.id, DropSlot(loose.id, true)))
        assertNull(note.items.sectionDrop(heading.id, DropSlot(child.id, false)))
        assertEquals(note, note.moveChecklistItem(heading.id, loose.id, false))
        assertEquals(note, note.moveChecklistItem(heading.id, child.id, true))
        assertEquals(DropSlot(other.id, true), note.items.sectionDrop(empty.id, DropSlot(child.id, true)))
        assertEquals(listOf(loose, heading, child, other, empty), note.moveChecklistItem(empty.id, child.id, true).items)
        assertEquals(listOf(loose, empty, child, heading, other), note.moveChecklistItem(child.id, heading.id, false).items)
    }

    @Test fun collapseIsIndependentByIdAndLeavesCheckedRowsAndHeadingsVisible() {
        val before = CheckItem(text = "Before")
        val first = CheckItem(section = true, text = "Same")
        val second = CheckItem(section = true, text = "Same")
        val empty = CheckItem(section = true)
        val a = CheckItem(text = "A")
        val b = CheckItem(text = "B")
        val done = CheckItem(text = "Done", checked = true)
        val rows = listOf(before, first, a, done, empty, second, b)
        assertEquals(SectionRows(listOf(before, first, done, empty, second, b), mapOf(first.id to 1)),
            rows.visibleSectionRows(setOf(first.id)))
        assertEquals(SectionRows(listOf(before, first, a, done, empty, second), mapOf(empty.id to 0, second.id to 1)),
            rows.visibleSectionRows(setOf(empty.id, second.id)))
        assertEquals(SectionRows(listOf(before, first, done, empty, second), mapOf(first.id to 1, second.id to 1)),
            rows.visibleSectionRows(setOf(first.id, second.id)))
        assertEquals(SectionRows(rows, emptyMap()), rows.visibleSectionRows(emptySet()))
        assertEquals(SectionRows(rows - first, emptyMap()), (rows - first).visibleSectionRows(setOf(first.id)))
    }

    @Test fun hiddenCountsFollowMatchingRowsAndSectionMoves() {
        val first = CheckItem(section = true)
        val last = CheckItem(section = true)
        val a = CheckItem(text = "A")
        val b = CheckItem(text = "B")
        val collapsed = setOf(first.id, last.id)
        val rows = listOf(first, a, b, last)
        assertEquals(mapOf(first.id to 2, last.id to 0), rows.visibleSectionRows(collapsed).hiddenCounts)
        assertEquals(mapOf(first.id to 1, last.id to 0), (rows - b).visibleSectionRows(collapsed).hiddenCounts)
        assertEquals(mapOf(first.id to 0, last.id to 2),
            listOf(first, last, a, b).visibleSectionRows(collapsed).hiddenCounts)
    }

    @Test fun revealFindsTheSectionOfAnItemHeadingOrEndInsertion() {
        val before = CheckItem()
        val first = CheckItem(section = true)
        val row = CheckItem()
        val last = CheckItem(section = true)
        val rows = listOf(before, first, row, last)
        assertNull(rows.sectionAt(before.id))
        assertNull(rows.sectionAt("missing"))
        assertEquals(first.id, rows.sectionAt(first.id))
        assertEquals(first.id, rows.sectionAt(row.id))
        assertEquals(last.id, rows.sectionAt(null))
    }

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
        legacy.getJSONArray("items").getJSONObject(1).remove("colorBelow")
        assertEquals(note, decodeNote(note.id, legacy.toString()))
        assertTrue(Note(checklist = true, items = listOf(CheckItem(section = true))).hasContent)
    }

    @Test fun sortingDoesNotMoveItemsAcrossSectionBoundaries() {
        val rows = listOf(CheckItem(text = "Z"), CheckItem(text = "A"), CheckItem(section = true, text = "B", sectionColor = green),
            CheckItem(text = "D", checked = true), CheckItem(text = "C"), CheckItem(section = true), CheckItem(text = "F"))
        val note = Note(checklist = true, items = rows)
        assertEquals(listOf(rows[1], rows[0], rows[2], rows[3], rows[4], rows[5], rows[6]), sortedItems(note, "alpha", emptyList()))
    }

    @Test fun shoppingSortSkipsEveryManualSection() {
        val rows = listOf(CheckItem(section = true, text = "Dinner", sectionColor = blue, colorBelow = true),
            CheckItem(text = "Milk"), CheckItem(text = "Completed", checked = true), CheckItem(text = "Apples"),
            CheckItem(section = true, text = "Tomorrow"), CheckItem(text = "Milk"), CheckItem(text = "Apples"))
        val shop = Note(checklist = true, listKind = "shopping", items = rows)
        val route = Note(checklist = true, items = listOf(CheckItem(text = "Fruit"), CheckItem(text = "Dairy")))
        val sort = ShoppingSort(shop, route)
        assertEquals(emptySet<String>(), sort.products.keys)
        assertEquals(emptyMap<String, String>(), sort.parse("").fields)
    }

    @Test fun onlyOpenBaseProductsReachEitherModelAndOnlyThoseSlotsMove() {
        val rows = listOf(CheckItem(text="Milk"), CheckItem(text="Hidden", checked=true),
            CheckItem(text=""), CheckItem(text="Pear"), CheckItem(text="Milk"),
            CheckItem(text="Other", section=true), CheckItem(text="Secret"))
        val shop = Note(checklist=true, items=rows)
        val route = Note(checklist=true, items=listOf(CheckItem(text="Fruit"), CheckItem(text="Dairy")))
        val legacy = ShoppingSort(shop, route)
        val request = legacy.prompt(PromptTemplate.SORT_REQUEST.system)
        assertEquals(false, listOf("Hidden", "Other", "Secret").any { request.contains(it) })
        val expected = listOf(rows[3], rows[1], rows[2], rows[0], rows[4], rows[5], rows[6])
        val labels = """{"item_1":"Dairy","item_4":"Fruit","item_5":"Dairy"}"""
        assertEquals(expected, shop.applyFields(legacy.parse(labels).fields).items)
        val v2 = ShoppingSort(shop, route, compact=true)
        assertEquals("1 \"Milk\"\n2 \"Pear\"\n3 \"Milk\"", v2.prompt(""))
        val sorted = shop.applyFields(v2.parse("2,1,3").fields)
        assertEquals(expected, sorted.items)
        assertEquals("1,2,3", v2.rebase("2,1,3", sorted))
        for (bad in listOf("", "2,3", "2,2,1", "1,3,4", "0,1,2", "[2,1,3]", "2,1,3,4", labels)) {
            assertEquals(true, runCatching { v2.parse(bad) }.isFailure)
        }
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
