package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NotePromptsTest {
    @Test fun onlyInstructionsAreEligibleForDiskKv() {
        val list = auditShopping()
        val changed = list.copy(items = list.items.reversed())
        val a = ShoppingSort(list, auditRoute(), true)
        val b = ShoppingSort(changed, auditRoute(), true)
        assertEquals(a.orderSystem(), b.orderSystem())
        assertNotEquals(a.prompt(""), b.prompt(""))
        assertNotEquals(a.orderSystem(), ShoppingSort(list, auditRoute().copy(body = "new exception"), true).orderSystem())
        val templates = PromptTemplate.entries.associateWith { it.system }
        val store = auditRoute().copy(alwaysContext = true, listKind = "store_order", body = "private store route")
        fun stable(text: String): String {
            val notes = listOf(list.copy(alwaysContext = true, body = text, listKind = "plain"), store)
            val (rendered, end) = prepareSystemPrompt(PromptMode.TAGS, templates, notes)
            assertTrue(rendered.contains(text))
            assertFalse(rendered.contains(store.body))
            assertTrue(rendered.take(end).contains(tagCatalog(starterTags)))
            assertEquals(contextText(notes.take(1)), rendered.drop(end))
            val sort = assembleSystemPrompt(PromptMode.SORT, templates, notes, storeOrder = store)
            assertFalse(sort.contains(text) || sort.contains(store.body))
            val chat = assembleSystemPrompt(PromptMode.CHAT, templates, notes)
            assertTrue(chat.contains(text) && chat.contains(store.body))
            return rendered.take(end)
        }
        val instructions = stable("first private reference")
        assertTrue(instructions.isNotEmpty())
        assertFalse(instructions.contains("private reference"))
        assertEquals(instructions, stable("second private reference"))
        val custom = templates + (PromptTemplate.SHARED to "Here {{context}} then {{context}}")
        val (text, end) = prepareSystemPrompt(PromptMode.TAGS, custom, listOf(store))
        assertEquals("Here ", text.take(end))
        assertTrue(text.indexOf(store.body) < text.indexOf(tagCatalog(starterTags)))
    }

    @Test fun shoppingSectionsProduceTheUsersExpectedRouteOrder() {
        val shopping = auditShopping()
        val sort = ShoppingSort(shopping, auditRoute())
        val result = sort.parse("""{"item_1":"Cerial","item_2":"Dairy","item_3":"Frozen veg","item_4":"Dairy","item_5":"Fruit and veg"}""")
        assertEquals("5,2,4,3,1,6", result.fields["order"])
        assertEquals(listOf("Äpplen", "Mjölk", "Grädde", "Edamame", "Porridge", "--- övrigt ---"),
            shopping.applyFields(result.fields).items.map { it.text })
        assertTrue(result.details.contains("Grädde → Dairy"))
        val request = JSONObject(sort.prompt(PromptTemplate.SORT_REQUEST.system))
        assertFalse(request.has("editable_fields"))
        assertFalse(request.has("order"))
        assertEquals(5, request.getJSONObject("products").length())
        assertEquals(0, request.getJSONObject("preserved_rows").length())
        assertFalse(request.toString().contains("övrigt"))
        for (bad in listOf("""{"order":"1,2,3,4,5,6"}""",
            """{"item_1":"Cerial","item_2":"Dairy","item_3":"Frozen veg","item_4":"Dairy"}""",
            """{"item_1":"Cerial","item_2":"Dairy","item_3":"Missing section","item_4":"Dairy","item_5":"Fruit and veg"}""")) {
            assertTrue(bad, runCatching { sort.parse(bad) }.isFailure)
        }
    }

    @Test fun emptyEditsAndSortsAreNoChangeButPartialRepliesAreRejected() {
        val note = auditShopping()
        val sort = ShoppingSort(note, auditRoute())
        for (reply in listOf("", " \n ", "{}")) {
            assertTrue(note.actionDocument(false).parseEdit(reply).isEmpty())
            assertTrue(sort.parse(reply).fields.isEmpty())
        }
        val unmatched = JSONObject(sort.products.keys.associateWith { "" }).toString()
        assertTrue(sort.parse(unmatched).fields.isEmpty())
        for (reply in listOf("{", "{\"item_1\":", "<think>unfinished", "[]")) {
            assertTrue(reply, runCatching { sort.parse(reply) }.isFailure)
            assertTrue(reply, runCatching { note.actionDocument(false).parseEdit(reply) }.isFailure)
        }
    }

    @Test fun sectionSortingIsStableAndPreservesDuplicateProductsAndCheckboxes() {
        val shop = Note(checklist = true, listKind = "shopping", items = listOf(
            CheckItem(text = "Milk", checked = true), CheckItem(text = "Apples"), CheckItem(text = "Milk"), CheckItem(text = "Unknown")))
        val route = Note(checklist = true, listKind = "store_order", items = listOf(CheckItem(text = "Fruit"), CheckItem(text = "Dairy")))
        val matches = ShoppingSort(shop, route).parse("""{"item_2":"Fruit","item_3":"Dairy","item_4":""}""")
        assertEquals(shop.items, shop.applyFields(matches.fields).items)
    }

    @Test fun checkedProductsAreAbsentFromThePromptAndGrammarAndStayInPlace() {
        val rows = listOf(CheckItem(text = "COMPLETED SECRET", checked = true), CheckItem(text = "Milk"),
            CheckItem(text = "SECOND SECRET", checked = true), CheckItem(text = "Apples"), CheckItem(text = "Milk"))
        val shop = Note(checklist = true, listKind = "shopping", items = rows)
        val route = Note(checklist = true, listKind = "store_order", items = listOf(CheckItem(text = "Fruit"), CheckItem(text = "Dairy")))
        val sort = ShoppingSort(shop, route)
        val prompt = sort.prompt(PromptTemplate.SORT_REQUEST.system)
        assertFalse(prompt.contains("SECRET")) // Includes the generated title and preserved_rows.
        assertEquals(setOf("item_2", "item_4", "item_5"), sort.products.keys)
        assertFalse(sort.grammar().contains("item_1"))
        assertFalse(sort.grammar().contains("item_3"))
        val reply = """{"item_2":"Dairy","item_4":"Fruit","item_5":"Dairy"}"""
        val sorted = shop.applyFields(sort.parse(reply).fields)
        assertEquals(listOf(rows[0], rows[3], rows[2], rows[1], rows[4]), sorted.items)
        assertTrue(runCatching { sort.parse(reply.dropLast(1) + """, "item_1":"Dairy"}""") }.isFailure)
        assertTrue(ShoppingSort(shop.copy(items = rows.filter { it.checked }), route).products.isEmpty())
    }

    @Test fun completionsAcceptAnEchoedInputWithoutDuplicatingIt() {
        assertEquals("Remember to buy milk and bread.", completionText("Remember to buy", "Remember to buy milk and bread."))
        assertEquals("Remember to buy milk.", completionText("Remember to buy", "milk."))
        assertNull(completionText("Remember to buy", "Remember to buy"))
        assertEquals("Hello!", completionText("Hello", "!"))
    }

    @Test fun movingOneRowPreservesEveryOtherRowsRelativeOrder() {
        val note = auditShopping()
        val doc = note.actionDocument(false)
        val fields = doc.parseEdit("""{"move_item":"5,1"}""")
        assertEquals(listOf(note.items[4]) + note.items.take(4) + note.items.drop(5), note.applyFields(fields).items)
        assertTrue(runCatching { note.applyFields(mapOf("move_item" to "5,0")) }.isFailure)
        assertTrue(runCatching { note.applyFields(mapOf("move_item" to "5,1", "order" to "1,2,3,4,5,6")) }.isFailure)
    }

    @Test fun sectionNamesAcceptDashVariantsAndUniqueShortLabels() {
        val note = Note(checklist = true, items = listOf(CheckItem(text = "Porridge"), CheckItem(text = "Mjölk")))
        val route = Note(checklist = true, items = listOf(CheckItem(text = "Dairy — mjölk, grädde (milk, cream)"), CheckItem(text = "Cerial — porridge, oats / havregryn")))
        val result = ShoppingSort(note, route).parse("""{"item_1":"Cerial - porridge, oats / havregryn","item_2":"Dairy"}""")
        assertEquals("2,1", result.fields["order"])
        assertTrue(result.details.contains("Porridge → Cerial — porridge, oats / havregryn"))
        assertEquals(result, ShoppingSort(note, route).parse("""{"item_1":"Cerial - porridge, oats / havregryn","item_2":"Mjölk, grädde (milk, cream)"}"""))
    }
    @Test fun attachedNotesAreCompleteStructuredDocuments() {
        val body = "route section\n".repeat(900) + "LAST AISLE"
        val attached = Note(checklist = true, title = "Route", body = body, alwaysContext = true,
            items = listOf(CheckItem(text = "Milk\nwhole carton", checked = true), CheckItem(text = "Bread")))
        val json = JSONArray(contextText(listOf(attached, Note(checklist = false, body = "private unattached"))))
        assertEquals(1, json.length())
        assertEquals(body, json.getJSONObject(0).getString("body"))
        assertEquals("Milk\nwhole carton", json.getJSONObject(0).getJSONArray("items").getJSONObject(0).getString("text"))
        assertTrue(json.getJSONObject(0).getJSONArray("items").getJSONObject(0).getBoolean("checked"))
        assertEquals("", contextText(listOf(attached), attached.id))
    }

    @Test fun selectedStoreOrderIsExplicitAndDoesNotNeedContextToggle() {
        val route = Note(checklist = true, listKind = "store_order", items = listOf(CheckItem(text = "Bakery")))
        val other = route.copy(id = "other", title = "Other store")
        val shopping = Note(checklist = true, listKind = "shopping", storeOrderId = route.id)
        assertEquals(route, StoreOrders(listOf(route, other)).forSort(shopping))
        assertEquals(route, StoreOrders(listOf(route)).forSort(shopping.copy(storeOrderId = null)))
        for (notes in listOf(emptyList(), listOf(other), listOf(route.copy(items = emptyList())))) {
            assertTrue(runCatching { StoreOrders(notes).forSort(shopping) }.isFailure)
        }
        assertTrue(runCatching { StoreOrders(listOf(route, other)).forSort(shopping.copy(storeOrderId = null)) }.isFailure)
    }

    @Test fun sortOnlyPermutesRowsAndPreservesTheirIdentitiesAndContents() {
        val note = Note(checklist = true, listKind = "shopping", body = "Buy for dinner",
            items = listOf(CheckItem(text = "Milk", checked = true), CheckItem(text = "Apples\norganic"), CheckItem(text = "Milk")))
        val doc = note.actionDocument(true)
        assertEquals(setOf("order"), doc.fields.keys)
        val reference = JSONObject(doc.reference)
        assertEquals("Buy for dinner", reference.getString("body"))
        assertEquals(3, reference.getJSONArray("items").length())
        val changed = note.applyFields(doc.parseEdit("""{"order":"2,3,1"}""", requireOrder = true))
        assertEquals(listOf(note.items[1], note.items[2], note.items[0]), changed.items)
        assertEquals(note.body, changed.body)
        for (bad in listOf("{}", """{"order":"1,1,3"}""", """{"order":"1,2"}""",
            """{"order":"1,2,4"}""", """{"order":"1,2,3","title":"changed"}""")) {
            assertTrue(bad, runCatching { doc.parseEdit(bad, requireOrder = true) }.isFailure)
        }
        assertTrue(doc.parseEdit("""{"order":"1,2,3"}""", requireOrder = true).isEmpty())
        assertTrue(doc.parseEdit("""{"order":" 01, 2, 3 "}""", requireOrder = true).isEmpty())
    }

    @Test fun dataSlotsAreSubstitutedOnceWithoutInterpretingNoteText() {
        assertEquals("literal {{store_order}} / real route", renderPrompt("{{shared}} / {{store_order}}",
            mapOf("shared" to "literal {{store_order}}", "store_order" to "real route")))
        for (tool in Experiment.entries) {
            val source = "Quoted \"text\"\nline two {{source}}"
            val prompt = tool.prompt(source)
            assertTrue(prompt.contains("{{source}}")) // the literal token in source data is preserved
            assertFalse(tool.defaultPromptTemplate().isBlank())
            assertEquals(setOf("source"), PromptTemplate.valueOf(tool.name).slots)
        }
    }
}
