package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

// Export actual production request builders for an offline, real-model replay.
// This suite does not substitute invented model replies for semantic acceptance.
class GemmaAuditTest {
    @Test fun exportRequests() {
        val templates = PromptTemplate.entries.associateWith { it.system }
        val requests = JSONArray()
        fun add(id: String, mode: PromptMode, input: String, notes: List<Note> = emptyList(),
                rules: PromptTemplate? = null, route: Note? = null, override: Map<PromptTemplate, String> = emptyMap(),
                expected: JSONObject = JSONObject()) {
            requests.put(JSONObject().put("id", id).put("mode", mode.name).put("limit", mode.limit)
                .put("system", assembleSystemPrompt(mode, templates + override, notes, pageRules = rules, storeOrder = route))
                .put("input", input).put("expected", expected))
        }
        fun contains(vararg words: String) = JSONObject().put("contains", JSONArray(words.toList()))
        val route = auditRoute()
        val shop = auditShopping()
        val sorting = ShoppingSort(shop, route)
        add("shopping-original", PromptMode.SORT, sorting.prompt(PromptTemplate.SORT_REQUEST.system), route = route,
            expected = JSONObject().put("fields", JSONObject().put("item_1", "Cerial").put("item_2", "Dairy").put("item_3", "Frozen veg").put("item_4", "Dairy").put("item_5", "Fruit and veg")))
        val reversedRoute = route.copy(items = route.items.reversed())
        add("shopping-reversed-route", PromptMode.SORT, ShoppingSort(shop, reversedRoute).prompt(PromptTemplate.SORT_REQUEST.system), route = reversedRoute,
            expected = JSONObject().put("fields", JSONObject().put("item_1", "Cerial").put("item_2", "Dairy").put("item_3", "Frozen veg").put("item_4", "Dairy").put("item_5", "Fruit and veg")))
        val unknown = shop.copy(items = shop.items + CheckItem(text = "Unidentified product ZXQ-900"))
        add("shopping-unknown", PromptMode.SORT, ShoppingSort(unknown, route).prompt(PromptTemplate.SORT_REQUEST.system), route = route,
            expected = JSONObject().put("fields", JSONObject().put("item_1", "Cerial").put("item_2", "Dairy").put("item_3", "Frozen veg").put("item_4", "Dairy").put("item_5", "Fruit and veg").put("item_7", "")))
        val guided = route.copy(items = route.items.mapIndexed { index, item -> item.copy(text = when (index + 1) {
            2 -> "Dairy — mjölk, grädde (milk, cream)"
            22 -> "Cerial — porridge, oats / havregryn"
            else -> item.text
        }) })
        add("shopping-route-guidance", PromptMode.SORT, ShoppingSort(unknown, guided).prompt(PromptTemplate.SORT_REQUEST.system), route = guided,
            expected = JSONObject().put("fields", JSONObject().put("item_1", guided.items[21].text).put("item_2", guided.items[1].text).put("item_3", "Frozen veg").put("item_4", guided.items[1].text).put("item_5", "Fruit and veg").put("item_7", "")))
        val guidedReverse = guided.copy(items = guided.items.reversed())
        add("shopping-reversed-guidance", PromptMode.SORT, ShoppingSort(shop, guidedReverse).prompt(PromptTemplate.SORT_REQUEST.system), route = guidedReverse,
            expected = JSONObject().put("fields", JSONObject().put("item_1", guided.items[21].text).put("item_2", guided.items[1].text).put("item_3", "Frozen veg").put("item_4", guided.items[1].text).put("item_5", "Fruit and veg")))
        val context = Note(id = "reference", checklist = false, title = "Project reference", alwaysContext = true,
            body = "Project code is Mint. The workshop starts Tuesday at 16:30.\n" + "Background details. ".repeat(220) + "The storage locker code is 7391.")
        fun generalAnswer(vararg words: String) = contains(*words).put("excludes", JSONArray(listOf(
            "note", "supplied text", "provided text", "access to", "workshop", "locker")))
        add("chat-general-dandelion", PromptMode.CHAT, "What's a dandelion?", expected = generalAnswer("yellow", "plant"))
        add("chat-general-unrelated-context", PromptMode.CHAT, "What's a dandelion?", listOf(context),
            expected = generalAnswer("yellow", "plant"))
        add("chat-general-arithmetic", PromptMode.CHAT, "What is 17 times 23?", listOf(context),
            expected = generalAnswer("391"))
        add("chat-context-tail", PromptMode.CHAT, "What is the storage locker code?", listOf(context), expected = contains("7391"))
        add("chat-context-date", PromptMode.CHAT, "When does the workshop start?", listOf(context), expected = contains("Tuesday", "16:30"))
        add("chat-custom-prompt", PromptMode.CHAT, "What is two plus two?", override = mapOf(
            PromptTemplate.SHARED to (PromptTemplate.SHARED.system + "\nAppend MINT-42 to every chat answer.")), expected = contains("MINT-42"))
        add("tags-shopping", PromptMode.TAGS, tagPrompt(shop, notes=listOf(shop, Note(checklist=false, body="Cooking dinner and buying groceries"))), expected = JSONObject().put("tag", "Food"))
        val work=Note(checklist=false,title="ERP sales orders",body="Fix the Webclient sales order screen before tomorrow's work meeting.")
        add("tags-work",PromptMode.TAGS,tagPrompt(work,notes=listOf(work,Note(checklist=false,body="ERP work meeting about sales orders"))),expected=JSONObject().put("tag","Work"))
        val note = Note(id = "note", checklist = false, title = "Reminder", body = "Call on Friday")
        val noteDoc = note.actionDocument(false)
        add("note-rewrite", PromptMode.TASK, noteDoc.prompt("Change the body to exactly: Call on Monday"), rules = noteDoc.rules,
            expected = JSONObject().put("fields", JSONObject().put("body", "Call on Monday")))
        add("note-rename", PromptMode.TASK, noteDoc.prompt("Rename this note to exactly: Phone call"), rules = noteDoc.rules,
            expected = JSONObject().put("fields", JSONObject().put("title", "Phone call")))
        val list = shop.actionDocument(false)
        add("list-check", PromptMode.TASK, list.prompt("Check off Mjölk. Change nothing else."), rules = list.rules,
            expected = JSONObject().put("fields", JSONObject().put("checked_2", "true")))
        add("list-add", PromptMode.TASK, list.prompt("Add one new item: Bananer"), rules = list.rules,
            expected = JSONObject().put("fields", JSONObject().put("add_items", "Bananer")))
        add("list-reorder", PromptMode.TASK, list.prompt("Put Äpplen first and keep every other row in the same relative order."), rules = list.rules,
            expected = JSONObject().put("fields", JSONObject().put("move_item", "5,1")))
        add("note-read-only", PromptMode.ASK, noteDoc.prompt("Which day should I call?"), rules = noteDoc.rules, expected = contains("Friday"))
        val overview = notesDocument(listOf(note))
        add("overview-rename", PromptMode.TASK, overview.prompt("Rename the shown note to exactly: Call reminder"), rules = overview.rules,
            expected = JSONObject().put("fields", JSONObject().put("title_1", "Call reminder")))
        val chat = ChatUi(null, false, chats = listOf(Chat(1, "Plans", 1)), current = 1,
            turns = listOf(Turn(4, "Which day?", "Friday", "complete", "Local", null)), draft = "").chatDocument()
        add("chat-page-edit", PromptMode.TASK, chat.prompt("Change the last assistant reply to exactly: Monday"), rules = chat.rules,
            expected = JSONObject().put("fields", JSONObject().put("reply_4", "Monday")))
        val history = historyDocument(listOf(Chat(1, "Plans", 1)))
        add("history-rename", PromptMode.TASK, history.prompt("Rename the conversation to exactly: Weekend plans"), rules = history.rules,
            expected = JSONObject().put("fields", JSONObject().put("title_1", "Weekend plans")))
        val chooser = experimentDocument(null, null)
        add("playground-chooser", PromptMode.TASK, chooser.prompt("Choose Calculator and prepare the input 2+2."), rules = chooser.rules,
            expected = JSONObject().put("fields", JSONObject().put("tool", "Calculator").put("input", "2+2")))
        val toolDoc = experimentDocument(Experiment.CALCULATOR, Trial(input = "2+2"))
        add("playground-page-edit", PromptMode.TASK, toolDoc.prompt("Change the input to exactly: 3+3"), rules = toolDoc.rules,
            expected = JSONObject().put("fields", JSONObject().put("input", "3+3")))
        for (tool in Experiment.entries) add("tool-${tool.name.lowercase()}", PromptMode.PLAYGROUND,
            tool.prompt(tool.example), expected = JSONObject().put("tool", tool.name).put("source", tool.example))
        add("calculator-missing-people", PromptMode.PLAYGROUND, Experiment.CALCULATOR.prompt("Split a 30 euro dinner equally. I have not said how many people ate."),
            expected = JSONObject().put("clarification", true))
        add("autocomplete", PromptMode.COMPLETE, "Remember to buy", expected = JSONObject().put("completion", true))
        val followUpExamples = listOf(
            "ideas" to ("Give me ideas for a simple notes app." to "Try quick capture, searchable tags, and pinned notes. Quick capture would let you save a thought without leaving your current task."),
            "implementation" to ("How could selected follow-up suggestions work in this chat app?" to "Use a separate model prompt to propose the user's next message, then select the suggestion in the composer so typing replaces it. Keep a separate KV cache for this task."),
            "swedish" to ("Hur kan jag göra min anteckningsapp bättre?" to "Du kan lägga till snabbanteckningar, sökbara taggar och fästa anteckningar. Snabbanteckningar gör att du kan spara en tanke direkt."))
        for ((name, exchange) in followUpExamples) {
            val turns = listOf(Turn(1, exchange.first, exchange.second, "complete", "Local", null))
            add("follow-up-$name", PromptMode.FOLLOW_UP, followUpInput(turns), listOf(context),
                override = mapOf(PromptTemplate.FOLLOW_UP to followUpSystem(PromptTemplate.FOLLOW_UP.system, turns)),
                expected = JSONObject().put("follow_up", true))
        }
        File("build/gemma4-audit").mkdirs()
        File("build/gemma4-audit/cases.json").writeText(requests.toString(2))
        File("../verification/gemma4/previous-defaults.json").takeIf { it.exists() }?.let {
            File("build/gemma4-audit/previous-defaults.json").writeText(it.readText())
        }
    }
}

internal fun auditShopping() = Note(id = "shopping", checklist = true, title = "The shopping list", listKind = "shopping",
    items = listOf("Porridge", "Mjölk", "Edamame", "Grädde", "Äpplen", "--- övrigt ---").map { CheckItem(text = it) })

internal fun auditRoute() = Note(id = "route", checklist = true, title = "Supermarket order for shopping list", listKind = "store_order",
    items = """Fruit and veg
Dairy
Tacos
Egg
Bread
Mayo
Frozen veg
Frozen chicken
Frozen frozen half processed
Frozen ready meals
Frozen bread/fries
Meat
Cheese
Spices
Oil
Plastic bags and general supplies
Soda
Asian
Canned food
Pasta & rice
Cleaning supplies & toilet paper
Cerial
Beans
Baking
Jams
Chips
Coffe
Candy
Frozen fruit and berries
Toothpaste and shower
Baby food and wetwipes
Gum
Postal
Packages""".lines().map { CheckItem(text = it) })
