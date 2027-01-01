package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FoodWireTest {
    private fun call(method: String, request: JSONObject, vararg notes: Note) =
        FoodWire.handle(method, request, notes.toList())

    private fun create(kind: String) = call("create", JSONObject().put("kind", kind)).save!!
    private fun read(note: Note) = JSONObject(call("read", JSONObject().put("id", note.id), note).response).getJSONObject("list")
    private fun reopen(note: Note) = decodeNote(note.id, note.encode())
    private fun row(name: String) = JSONObject().put("id", newId()).put("text", name)
        .put("checked", false).put("section", false)

    @Test fun hiddenMetadataSurvivesLegacyClientsDeepPasteAndReopening() {
        val meal = CheckItem(text = "Lax", meta = """{"custom":{"values":[1,true]}}""")
        val note = create("meals").copy(items = listOf(meal))
        val data = read(note)
        val fields = data.getJSONArray("rows").getJSONObject(0).getJSONObject("meta")
        assertFalse(fields.has("custom"))
        fields.put("disabled", true)
        val saved = reopen(call("apply", data, note).save!!)
        val split = saved.splitItem(meal.id, 0, 0)!!
        assertEquals(saved.items.single(), split.items.last())
        assertEquals(saved.items, saved.copy(items = split.items).mergeItemUp(meal.id)!!.items)
        assertNull(saved.copy(items = listOf(CheckItem(text = "Other")) + saved.items).mergeItemUp(meal.id))
        val legacy = read(saved)
        val line = legacy.getJSONArray("rows").getJSONObject(0)
        assertTrue(line.getJSONObject("meta").getBoolean("disabled"))
        line.remove("meta")
        line.put("text", "Salmon")
        val renamed = call("apply", legacy, saved).save!!
        val pasted = Note(checklist = true).previewDeepPaste(renamed.deepCopy(emptyList())).after
        val row = pasted.items.single()
        assertEquals("Salmon", row.text)
        assertTrue(JSONObject(row.meta).getBoolean("disabled"))
        assertTrue(JSONObject(row.meta).getJSONObject("custom").getJSONArray("values").getBoolean(1))
        val restore = read(renamed)
        restore.getJSONArray("rows").getJSONObject(0).getJSONObject("meta").put("disabled", false)
        val restored = call("apply", restore, renamed).save!!
        assertFalse(JSONObject(restored.items.single().meta).getBoolean("disabled"))
    }

    @Test fun replacementSectionsColorTheirOwnRowsAndRespectLaterOverrides() {
        for (kind in foodListLabels.keys) {
            val template = create(kind)
            val data = read(template)
            val rows = JSONArray()
            for (heading in template.items) {
                rows.put(row(heading.text).put("section", true).put("role", heading.pantryRole))
                rows.put(row("Toast"))
            }
            val imported = call("apply", data.put("rows", rows), template).save!!
            val colors = imported.items.sectionColors()
            assertEquals(template.items.size, colors.values.distinct().size)
            assertEquals(imported.items.size, colors.size)
            imported.items.chunked(2).forEachIndexed { index, (heading, item) ->
                assertEquals(template.items[index].sectionColor, colors[item.id])
                assertEquals(colors[heading.id], colors[item.id])
            }
            val chosen = imported.copy(items = imported.items.toMutableList().apply {
                this[0] = first().copy(sectionColor = null)
                this[2] = this[2].copy(colorBelow = false, sectionColor = 0xff91dbad)
            })
            val moved = chosen.moveChecklistItem(chosen.items[2].id, chosen.items.first().id, false)
            val request = read(moved)
            val update = request.getJSONArray("rows")
            assertFalse(update.getJSONObject(0).getBoolean("colorBelow"))
            assertTrue(update.getJSONObject(2).isNull("sectionColor"))
            update.getJSONObject(0).put("text", "Changed").put("colorBelow", true)
            update.put(row("More").put("section", true)).put(row("Soup"))
            val result = call("apply", request, moved).save!!
            assertEquals(moved.items.first().copy(text = "Changed"), result.items.first())
            assertNull(result.items[2].sectionColor)
            assertNotNull(result.items.sectionColors()[result.items.last().id])
            assertEquals(result, decodeNote(result.id, result.encode(), live = true))
        }
    }

    @Test fun onlyUntouchedLegacyFoodTemplatesUpgradeAndOnlyOnLiveReads() {
        val note = create("pantry").let { n -> n.copy(items = n.items.map { it.copy(sectionColor = null) }) }
        fun legacy(n: Note) = JSONObject(n.encode()).apply { remove("foodColorsVersion") }.toString()
        assertEquals(note, decodeNote(note.id, legacy(note)))
        assertEquals(note, decodeNote(note.id, note.encode(), live = true))
        val upgraded = decodeNote(note.id, legacy(note), live = true)
        assertEquals(listOf(CUCUMBER, CARROT, YOLK), upgraded.items.map { it.sectionColor })
        val custom = note.copy(items = listOf(note.items.first().copy(colorBelow = false)) + note.items.drop(1))
        assertEquals(custom, decodeNote(note.id, legacy(custom), live = true))
    }

    @Test fun explicitChoiceSeedsOnlyTheTwoRequestedTemplates() {
        val meals = create("meals")
        assertEquals(listOf("Family", "Person 1", "Person 2", "Ideas to try"), meals.items.map { it.text })
        val pantry = create("pantry")
        assertEquals(listOf("Usually at home", "Often bought", "Recipe extras"), pantry.items.map { it.text })
        assertEquals(listOf("usually", "often", "extras"), pantry.items.map { it.pantryRole })
        assertTrue(pantry.items.all { it.section })
        assertTrue(meals.items.all { it.section })
        assertTrue(create("shopping").items.isEmpty())
        assertEquals(pantry, reopen(pantry))
        assertEquals(meals, reopen(meals))
        assertFalse(pantry.allowsAutoTag(false))
        val draft = Note(checklist = true, items = listOf(CheckItem()))
        assertEquals("Meals", draft.chooseListKind("meals").title)
        assertEquals(3, draft.chooseListKind("pantry").items.size)
        val old = Note(checklist = true, title = "Dinners", items = listOf(CheckItem(text = "Curry")))
        assertEquals(old.items.first(), old.chooseListKind("meals").items[1])
        assertEquals(old.items.first(), old.chooseListKind("pantry").items.first())
        assertEquals("Dinners", old.chooseListKind("meals").title)
    }

    @Test fun olderMealListsGainOneStableSectionOnlyOnLiveReads() {
        val old = create("meals").let { it.copy(items = it.items.dropLast(1) + CheckItem(text = "Pho")) }
        val json = JSONObject(old.encode()).apply { remove("mealSectionsVersion") }.toString()
        assertEquals(old, decodeNote(old.id, json))
        val list = decodeNote(old.id, json, live = true)
        assertEquals(list, decodeNote(old.id, json, live = true))
        assertEquals(old.items, list.items.dropLast(1))
        assertEquals("Ideas to try", list.items.last().text)
        assertEquals(old, decodeNote(old.id, old.encode(), live = true))
        val custom = old.copy(items = old.items + CheckItem(section = true, text = "Att testa"))
        assertEquals(custom, custom.withIdeasSection())
    }

    @Test fun pasteInNewFoodRowPreservesSectionAndIndividualIds() {
        for (kind in listOf("meals", "pantry")) {
            val row = CheckItem()
            val note = create(kind).let { it.copy(items = it.items.take(1) + row + it.items.drop(1)) }
            val pasted = note.pasteFoodRows(row, " Äpple\r\n\nPäron\nÄpple\n")!!
            assertEquals(row.id, pasted.items[1].id)
            assertEquals(listOf("Äpple", "Päron", "Äpple"), pasted.items.subList(1, 4).map { it.text })
            assertEquals(pasted.items.size, pasted.items.distinctBy { it.id }.size)
            assertEquals(note.items.drop(2), pasted.items.drop(4))
            assertNull(pasted.pasteFoodRows(pasted.items[1], "A\nB"))
            assertNull(note.copy(listKind = "shopping").pasteFoodRows(row, "A\nB"))
            assertEquals(pasted, reopen(pasted))
            assertEquals(pasted.items.size, read(pasted).getJSONArray("rows").length())
        }
    }

    @Test fun catalogAndReadScopeNeverIncludeOtherNotesOrPrivateDetails() {
        val unrelated = Note(checklist = false, title = "Personal")
        val plain = Note(checklist = true, title = "List", items = listOf(CheckItem(text = "Top secret")))
        val ordinary = create("meals").copy(body = "Personal", tags = setOf("Secret"),
            summary = "Private summary", photos = listOf(Photo("photo", "private.png")))
        val result = call("catalog", JSONObject(), unrelated, ordinary, plain, create("pantry"), create("shopping"))
        assertNull(result.save)
        val catalog = JSONObject(result.response).getJSONArray("lists")
        assertEquals(3, catalog.length())
        for (i in 0 until catalog.length()) {
            assertEquals(setOf("title", "kind", "id"), catalog.getJSONObject(i).keys().asSequence().toSet())
        }
        assertFalse(result.response.contains("Personal"))
        assertFalse(result.response.contains("Secret"))
        val snapshot = read(ordinary)
        assertEquals(setOf("id", "kind", "title", "rows", "revision"), snapshot.keys().asSequence().toSet())
        assertFalse(snapshot.toString().contains("Personal"))
        for (n in listOf(unrelated, plain, ordinary.copy(checklist = false), ordinary.copy(listKind = "storage"))) {
            val request = JSONObject().put("id", n.id)
            assertEquals("missing", JSONObject(call("read", request, n).response).getString("error"))
            assertNull(call("apply", request, n).save)
        }
        assertThrows(IllegalArgumentException::class.java) { create("store_order") }
    }

    @Test fun stableIdentitiesPreserveRecipesAndHiddenMetadataOnRenameAndMove() {
        val recipe = """{"v":4,"unknown":{"text":"Öl & 茶 🥗\n⅓ cup"}}"""
        val original = create("meals")
        val first = original.items.first().copy(sectionColor = 0xff91dbad, colorBelow = false)
        val one = CheckItem(text = "Äppelpaj", recipe = recipe)
        val two = CheckItem(text = one.text)
        val before = original.copy(items = listOf(first, one, two) + original.items.drop(1),
            pinned = true, body = "Unshared", tags = setOf("Private", "Other"), color = 0xff91dbad)
        val request = read(before)
        val rows = request.getJSONArray("rows")
        val secondHeading = rows.getJSONObject(4).put("text", "Éva")
        request.put("rows", JSONArray(listOf(rows.getJSONObject(0), rows.getJSONObject(2), rows.getJSONObject(3),
            secondHeading, rows.getJSONObject(1).put("text", "Paj 🥗"))))
        val after = call("apply", request, reopen(before)).save!!
        assertEquals(before.copy(items = listOf(first, two, original.items[1], original.items[2].copy(text = "Éva"),
            one.copy(text = "Paj 🥗")), revision = before.revision + 1, updated = after.updated), after)
        assertEquals(after, reopen(after))
        assertEquals(recipe, read(reopen(after)).getJSONArray("rows").getJSONObject(4).getString("recipe"))
        assertEquals(DropSlot(first.id, false), after.items.sectionDrop(original.items[2].id, DropSlot(two.id, false)))
        assertEquals(DropSlot(two.id, true), after.items.sectionDrop(original.items[2].id, DropSlot(first.id, true)))
        assertNull(after.items.sectionDrop(first.id, DropSlot(two.id, true)))
        val moved = after.moveChecklistItem(original.items[2].id, first.id, false)
        assertEquals(listOf(original.items[2].id, one.id, first.id, two.id, original.items[1].id), moved.items.map { it.id })
        assertEquals(after, moved.moveChecklistItem(original.items[2].id, original.items[1].id, true))
        assertEquals(recipe, moved.items[1].recipe)
        assertNull(call("apply", read(after), after).save)
    }

    @Test fun pantrySectionRolesSurviveEditsAndRestarts() {
        val pantry = create("pantry")
        val next = read(pantry)
        next.getJSONArray("rows").getJSONObject(1).put("text", "Handlar ofta")
        val edited = call("apply", next, pantry).save!!
        val moved = edited.moveChecklistItem(edited.items[1].id, edited.items[0].id, false)
        val first = read(reopen(moved)).getJSONArray("rows").getJSONObject(0)
        assertEquals("Handlar ofta", first.getString("text"))
        assertEquals("often", first.getString("role"))
    }

    @Test fun conflictEvenWhenMetadataDoesNotBumpTheContentRevision() {
        val original = create("meals")
        val stale = read(original)
        stale.getJSONArray("rows").put(row("Pasta"))
        val newer = original.copy(pinned = true)
        val rejected = call("apply", stale, newer)
        assertNull(rejected.save)
        val response = JSONObject(rejected.response)
        assertEquals("conflict", response.getString("error"))
        assertEquals(read(newer).getString("revision"), response.getJSONObject("list").getString("revision"))
        val changed = newer.copy(items = newer.items + CheckItem(text = "Soup"))
        assertEquals("conflict", JSONObject(call("apply", stale, changed).response).getString("error"))
        val removed = call("apply", stale, create("meals"))
        assertNull(removed.save)
        assertEquals("missing", JSONObject(removed.response).getString("error"))
        val fresh = read(reopen(changed))
        fresh.getJSONArray("rows").put(row("Pasta"))
        assertEquals(listOf("Soup", "Pasta"), call("apply", fresh, changed).save!!.items.takeLast(2).map { it.text })
    }

    @Test fun shoppingOnlyAppendsAndDoesNotInventPurchaseDates() {
        val legacy = CheckItem(text = "Äpple", checked = true)
        val checked = CheckItem(text = "Banana").setListCheck(true, "shopping", 123456)
        val shopping = create("shopping").copy(items = listOf(CheckItem(text = "Produce", section = true),
            legacy, checked, CheckItem(text = "Manual oats")), cardView = true, storeOrderId = "route")
        val before = read(reopen(shopping))
        val rows = before.getJSONArray("rows")
        assertEquals(0L, rows.getJSONObject(1).getLong("checkedAt"))
        assertEquals(123456L, rows.getJSONObject(2).getLong("checkedAt"))
        rows.put(row("2 Limes"))
        val next = call("apply", before, shopping).save!!
        assertEquals(shopping.items, next.items.dropLast(1))
        assertEquals("2 Limes", next.items.last().text)
        assertEquals("route", next.storeOrderId)
        assertTrue(next.cardView)
        assertEquals("conflict", JSONObject(call("apply", before, next).response).getString("error"))
        rows.getJSONObject(2).put("checked", false)
        assertThrows(IllegalArgumentException::class.java) { call("apply", before, shopping) }
        assertEquals(0L, checked.setListCheck(false, "shopping").checkedAt)
        assertEquals(0L, CheckItem(text = "Milk").setListCheck(true, "pantry").checkedAt)
    }

    @Test fun duplicateIdsAndOversizeRepliesNeverCommit() {
        val meals = create("meals")
        val input = read(meals)
        val rows = input.getJSONArray("rows")
        rows.put(rows.getJSONObject(0))
        assertThrows(IllegalArgumentException::class.java) { call("apply", input, meals) }
        val huge = read(meals)
        huge.getJSONArray("rows").put(row("z".repeat(FoodWire.MAX_CHARS)))
        val result = call("apply", huge, meals)
        assertNull(result.save)
        assertEquals("too_large", JSONObject(result.response).getString("error"))
    }

    @Test fun keyboardBoundaryEditsKeepTheNamedRecipe() {
        val meal = CheckItem(text = "Curry", recipe = """{"v":1}""")
        val other = CheckItem(text = "Other")
        val list = create("meals").copy(items = listOf(other, meal))
        assertNull(list.mergeItemUp(meal.id))
        val split = list.splitItem(meal.id, 0, 0)!!
        assertEquals(meal, split.items.last())
        assertEquals(list.items, list.copy(items = split.items).mergeItemUp(meal.id)!!.items)
    }
}
