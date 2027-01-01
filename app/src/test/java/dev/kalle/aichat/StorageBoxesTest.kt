package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class StorageBoxesTest {
    private fun storage(vararg rows: CheckItem) = Note(checklist = true, listKind = "storage", items = rows.toList())
    private fun Note.reopen() = decodeNote(id, encode(), live = true)
    private fun CheckItem.children() = boxContents()!!.items

    @Test fun suppliedCardsProjectLosslesslyWithIndependentDuplicateBoxes() {
        val note = suppliedLists().single { it.listKind == "storage" }
        val sections = StorageSections(note, expanded = true)
        val projected = sections.visible(note.items, emptySet()).visible
        val headings = projected.filter { it.section }
        assertEquals(37, headings.size)
        assertEquals(note, note.prepareMovingBoxes())
        assertEquals(note.items.map { it.id }, headings.map { it.id })
        assertEquals(projected.size, projected.map { it.id }.distinct().size)
        assertEquals(note.items, StorageSections(note, expanded = false).visible(note.items, emptySet()).visible)
        assertEquals(note, note.reopen())

        val sevens = headings.filter { it.text == "7" }
        assertEquals(2, sevens.size)
        val folded = sections.visible(note.items, setOf(sevens.first().id))
        val hidden = sections.boxes.getValue(sevens.first().id).items
        assertEquals(mapOf(sevens.first().id to hidden.size), folded.hiddenCounts)
        assertEquals(projected - hidden.toSet(), folded.visible)

        fun contents(label: String) = sections.boxes.getValue(headings.single { it.text == label }.id).items.map { it.text }
        assertEquals("böcker", contents("79 (gammal låda)").first())
        assertEquals(5, contents("25").size)
        assertTrue(contents("25").last().endsWith("(red, blue)"))
        assertEquals(listOf("lamp", "desk, med mera"), contents("35").takeLast(2))
        assertEquals("tröjor, stl, 98 och 104", contents("32").first())
        assertEquals("stl 80 tröjor", contents("32")[2])
        assertEquals("kläder, 92, 98", contents("34")[1])
        assertTrue("candles" in contents("21"))
        assertEquals(4, contents("2").size)
        for (box in sections.boxes.values) {
            assertTrue(box.items.all { it.text.isNotBlank() })
            assertEquals(box.source.text, box.withItems(box.items.map { it.copy(checked = true) }).text)
            for (part in box.parts) {
                assertEquals(box.source.id, sections.owner(part.row.id))
                assertEquals(part.row.text, box.source.text.substring(part.start, part.end))
            }
        }
    }

    @Test fun childColorsFollowTheirBoxUnlessTheUserOptsOutOrClearsTheSwatch() {
        val note = suppliedLists().single { it.listKind == "storage" }
        val sections = StorageSections(note, expanded = true)
        val cards = StorageSections(note, expanded = false)
        for ((id, box) in sections.boxes) {
            val color = sections.colors.getValue(id)
            assertEquals(note.storageThemeColor(sections.themes[id]), color)
            assertEquals(color, cards.colors[id])
            assertTrue(box.items.all { sections.colors[it.id] == color })
        }
        val row = note.items.first()
        val header = sections.headings.getValue(row.id)
        fun recolor(style: CheckItem) = StorageSections(
            note.copy(items = listOf(row.withBoxStyle(style))).reopen(), expanded = true)
        val headingOnly = recolor(header.copy(colorBelow = false))
        assertEquals(mapOf(row.id to header.sectionColor), headingOnly.colors)
        assertFalse(headingOnly.headings.getValue(row.id).colorBelow)
        assertTrue(recolor(header.copy(sectionColor = null)).colors.isEmpty())
    }

    @Test fun blankNumberRemainsAnEditableBoxAfterReopeningInEitherView() {
        val card = CheckItem(text = "23 - Tape, keys")
        val edited = storage(card).editBox(card.id) { listOf(it.first().copy(checked = true), it.last()) }.items.single()
        val draft = storage(edited.withCardText(" - Tape, keys")).reopen()
        assertEquals(StorageBox("", "Tape, keys"), StorageSections(draft, false).boxes.getValue(card.id).box)
        assertEquals("", StorageSections(draft, true).headings.getValue(card.id).text)
        val changed = draft.items.single().withCardText("16 - Tape, keys")
        assertEquals("16", changed.boxContents()!!.box.label)
        assertEquals(edited.children(), changed.children())
        assertEquals(StorageBox("", ""), storageBox(" - "))
        val annotated = storageBox(" (gammal låda) - böcker")!!
        assertEquals(StorageBox(" (gammal låda)", "böcker"), annotated)
        assertEquals(StorageBox("16 (gammal låda)", "böcker"), storageBox("16${annotated.label} - ${annotated.contents}"))
        assertNull(storageBox("- Loose item"))
        assertNull(storageBox("Tape - keys"))
    }

    @Test fun childEditsKeepDraftsCommasChecksAndOriginalCardSeparators() {
        val card = CheckItem(text = "16 – Tape,,  keys,")
        val draft = storage(card).editBox(card.id) {
            listOf(it.first().copy(text = "Tape, wide", checked = true), it.last().copy(text = ""))
        }.reopen()
        val row = draft.items.single()
        assertEquals("16 – Tape, wide,,  ,", row.text)
        assertEquals(listOf("Tape, wide", ""), row.children().map { it.text })
        assertEquals(card.children().map { it.id }, row.children().map { it.id })
        assertFalse(row.checked)
        assertTrue(row.children().first().checked)
        val done = draft.editBox(card.id) { listOf(it.first(), it.last().copy(text = "Lamp", checked = true)) }
            .reopen().items.single()
        assertTrue(done.checked)
        assertTrue(done.checkBoxContents(false).children().none { it.checked })
        assertTrue(row.checkBoxContents(true).children().all { it.checked })
    }

    @Test fun editingAnotherItemOnACardKeepsACommaInsideAnExplicitChild() {
        val card = CheckItem(text = "16 - Tape, Lamp")
        val before = storage(card).editBox(card.id) {
            listOf(it.first().copy(text = "Tape, wide", checked = true), it.last())
        }.reopen().items.single()
        val after = storage(before.withCardText("16 - Tape, wide, Desk lamp")).reopen().items.single()
        assertEquals(listOf(before.children().first(), before.children().last().copy(text = "Desk lamp")), after.children())
        val appended = after.withCardText(after.text + ", Keys")
        assertEquals(after.children(), appended.children().take(2))
        assertEquals("Keys", appended.children().last().text)
        val inserted = appended.withCardText("16 - Boots, Tape, wide, Desk lamp, Keys")
        assertEquals(appended.children(), inserted.children().drop(1))
    }

    @Test fun editingACardKeepsRepeatedCheckedOccurrencesDistinct() {
        val card = CheckItem(text = "4 - Tape, Tape, Lamp")
        val before = storage(card).editBox(card.id) { rows ->
            rows.mapIndexed { i, row -> row.copy(checked = i == 1) }
        }.items.single()
        val updated = storage(before.withCardText("4 - Keys, Tape, Tape, Lamp")).reopen().items.single()
        assertEquals("Keys", updated.children().first().text)
        assertEquals(before.children(), updated.children().drop(1))
        assertEquals(4, updated.children().map { it.id }.distinct().size)
    }

    @Test fun movingAnItemAcrossAndWithinBoxesPreservesItsCheckAndFile() {
        val a = CheckItem(text = "7 - Tape, Lamp")
        val b = CheckItem(text = "7 - Keys")
        val file = NoteFile(newId(), "lamp.jpg", "image/jpeg", "item:${a.id}", a.text.indexOf("Lamp") + 2)
        val note = storage(a, b).copy(files = listOf(file)).editBox(a.id) {
            listOf(it.first(), it.last().copy(checked = true))
        }
        val lamp = note.items.first().children().last()
        val moved = note.moveBoxItem(a.id, lamp.id, b.id, b.children().single().id, after = true).reopen()
        assertEquals(listOf("7 - Tape", "7 - Keys, Lamp"), moved.items.map { it.text })
        val first = moved.moveBoxItem(b.id, lamp.id, b.id, b.id, after = false).reopen()
        assertEquals("7 - Lamp, Keys", first.items.last().text)
        assertEquals(lamp, first.items.last().children().first())
        assertEquals(file.copy(field = "item:${b.id}", offset = "7 - La".length), first.files.single())
        val emptied = first.editBox(a.id) { listOf(it.single().copy(checked = true)) }.deleteCheckedContents().reopen()
        assertEquals("7 - ", emptied.items.first().text)
        assertTrue(emptied.items.first().children().isEmpty())
        assertEquals("7 - Keys", emptied.items.last().text)
        assertTrue(emptied.files.isEmpty())
    }
}
