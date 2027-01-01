package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

internal data class TaskOutcome(val text: String, val answer: Boolean = false, val undo: (suspend () -> Unit)? = null, val details: String? = null)

internal sealed interface ActionPage {
    data class NoteEditor(val id: String, val sort: Boolean = false, val onceStoreOrderId: String? = null) : ActionPage
    data class Notes(val ids: List<String>) : ActionPage
    data class Conversation(val id: Long?) : ActionPage
    data object History : ActionPage
    data class Playground(val tool: Experiment?) : ActionPage
}

internal data class PageDocument(
    val name: String, val hint: String, val fields: Map<String, String>, val reference: String = "",
    val identities: List<String> = emptyList(),
    val rules: PromptTemplate? = null,
) {
    fun prompt(instruction: String) = promptPrefix() + "\"instruction\":" + JSONObject.quote(instruction) + "}"

    // Keep the instruction last, so every request extends this exact JSON prefix.
    fun promptPrefix(): String = JSONObject().put("page", name).put("reference", reference)
        .put("editable_fields", JSONObject(fields)).toString().dropLast(1) + ",\n\n"

    fun grammar(): String {
        val keys = fields.keys.joinToString(" | ") { "\"\\\"$it\\\"\"" }
        require(keys.isNotEmpty()) { "There are no editable fields on this page." }
        val pairs = if (fields.keys == setOf("order")) "pair" else "(pair (ws \",\" ws pair)*)?"
        return """
            root ::= "{" ws $pairs ws "}"
            pair ::= ($keys) ws ":" ws string
            string ::= "\"" ([^"\\\x00-\x1F] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4}))* "\""
            ws ::= [ \t\n\r]{0,4}
        """.trimIndent()
    }

    fun system(edit: Boolean): String = renderPrompt((if (edit) PromptTemplate.TASK else PromptTemplate.ASK).system,
        mapOf("shared" to renderPrompt(PromptTemplate.SHARED.system, mapOf("context" to "[]")), "page_rules" to hint))

}

internal fun PageDocument.parseEdit(answer: String, requireOrder: Boolean = false): Map<String, String> {
    if (answer.isBlank() && !requireOrder) return emptyMap()
    val obj = replyJson(answer) as? JSONObject ?: throw IllegalArgumentException("The model did not return editable fields.")
    val wrapper = listOf("set", "changes", "fields").firstOrNull { obj.length() == 1 && obj.optJSONObject(it) != null }
    val edits = wrapper?.let(obj::getJSONObject) ?: obj
    val replacements = edits.keys().asSequence().associateWith { key ->
        require(key in fields) { "The model tried to edit a field outside this page." }
        val value = edits.opt(key)
        val text = when {
            value is String -> value
            value is Boolean && key.startsWith("checked_") -> value.toString()
            value is JSONArray && key in setOf("order", "move_item", "add_items") -> {
                (0 until value.length()).joinToString(if (key == "add_items") "\n" else ",") { i ->
                    val entry = value.opt(i)
                    require(entry is String || (key != "add_items" && entry is Number)) { "Invalid list entry for $key." }
                    entry.toString()
                }
            }
            else -> throw IllegalArgumentException("Expected text for $key.")
        }
        require(text.length <= 64_000) { "The replacement for $key was too long." }
        text
    }.toMutableMap()
    if (requireOrder) {
        require(replacements.keys == setOf("order")) { "The sort must return a complete order, even when it is unchanged." }
        val indices = replacements.getValue("order").split(",").map { it.trim().toIntOrNull() }
        require(indices.size == identities.size && indices.toSet() == (1..identities.size).toSet()) {
            "The proposed order omitted or duplicated a row. The list was kept unchanged."
        }
        replacements["order"] = indices.joinToString(",")
    }
    return replacements.filter { (key, value) -> fields[key] != value }
}

internal fun Note.actionDocument(sort: Boolean): PageDocument {
    val fields = linkedMapOf<String, String>()
    if (checklist) {
        if (!sort) items.forEachIndexed { i, row ->
            fields["item_${i+1}"] = row.text
            if (!row.section) fields["checked_${i+1}"] = row.checked.toString()
        }
        fields["order"] = items.indices.joinToString(",") { (it + 1).toString() }
        if (!sort) fields["add_items"] = ""
        if (!sort) fields["move_item"] = ""
    } else fields["body"] = body
    if (!sort) fields["title"] = title
    val rules = if (checklist) PromptTemplate.LIST_PAGE else PromptTemplate.NOTE_PAGE
    val reference = if (sort) contextDocument() else JSONObject().put("list_type", effectiveKind())
        .put("body", if (checklist) body else "").put("image_names", JSONArray(photos.map { it.name }))
    if (checklist && items.any { it.section }) reference.put("sections", JSONArray(items.mapIndexedNotNull { i, row ->
        if (row.section) JSONObject().put("row", i + 1).put("text", row.text) else null
    }))
    return PageDocument(heading, rules.system, fields, reference.toString(), items.map { it.id }, rules)
}

internal fun Note.applyFields(fields: Map<String, String>): Note {
    require(!(fields.containsKey("order") && fields.containsKey("move_item"))) { "Use one reorder operation at a time." }
    var next = items.mapIndexed { i, row ->
        val checked = fields["checked_${i+1}"]?.let {
            it.lowercase().toBooleanStrictOrNull() ?: throw IllegalArgumentException("Expected true or false for the checkbox.")
        }
        row.copy(text = fields["item_${i+1}"] ?: row.text, checked = !row.section && (checked ?: row.checked),
            checkedAt = if (row.checked && checked != false) row.checkedAt else 0)
    }
    fields["order"]?.let { order ->
        val indices = order.split(",").map { it.trim().toIntOrNull()?.minus(1) }
        require(indices.size == next.size && indices.toSet() == next.indices.toSet()) { "The proposed order omitted or duplicated a row." }
        next = indices.map { next[it!!] }
    }
    fields["move_item"]?.let { move ->
        val parts = move.split(",").map { it.trim().toIntOrNull()?.minus(1) }
        require(parts.size == 2 && parts.all { it != null && it in next.indices }) { "Expected move_item as original row number,final position (both start at 1)." }
        next = next.toMutableList().apply { val moving = removeAt(parts[0]!!); add(parts[1]!!, moving) }
    }
    fields["add_items"]?.lineSequence()?.filter { it.isNotBlank() }?.let { rows ->
        next = next + rows.map { CheckItem(text = it.trim(),
            timestamp = System.currentTimeMillis().takeIf { effectiveKind() == TimestampedList.KIND }) }
    }
    return copy(title = fields["title"] ?: title, body = fields["body"] ?: body, items = next)
}

internal fun notesDocument(notes: List<Note>) = PageDocument("Notes · ${notes.size} shown",
    PromptTemplate.NOTES_PAGE.system,
    notes.mapIndexed { i, note -> "title_${i+1}" to note.title }.toMap(),
    notes.mapIndexed { i, n -> "${i+1}. ${n.tags.joinToString()}  ${n.playgroundText().take(600)}" }.joinToString("\n"),
    notes.map { it.id }, PromptTemplate.NOTES_PAGE)

internal fun ChatUi.chatDocument() = PageDocument(chats.find { it.id == current }?.title ?: "New chat",
    PromptTemplate.CHAT_PAGE.system,
    buildMap {
        put("draft", draft)
        chats.find { it.id == current }?.let { put("title", it.title) }
        for (turn in turns) { put("question_${turn.id}", turn.question); put("reply_${turn.id}", turn.answer) }
    }, rules = PromptTemplate.CHAT_PAGE)

internal fun historyDocument(chats: List<Chat>) = PageDocument("Chat history", PromptTemplate.HISTORY_PAGE.system,
    chats.associate { "title_${it.id}" to it.title }, rules = PromptTemplate.HISTORY_PAGE)

internal fun experimentDocument(tool: Experiment?, trial: Trial?): PageDocument {
    if (tool == null) return PageDocument("Playground", PromptTemplate.PLAYGROUND_PAGE.system,
        mapOf("tool" to "", "input" to ""), JSONArray(Experiment.entries.map {
            JSONObject().put("tool", it.title).put("description", it.description)
        }).toString(), rules = PromptTemplate.PLAYGROUND_PAGE)
    requireNotNull(trial)
    val preview = if (tool == Experiment.CALCULATOR) directCalculation(trial.input)?.let {
        runCatching { Arithmetic(it.front).evaluate() }.getOrNull()
    } else null
    val fields = buildMap {
        put("input", trial.input)
        trial.findings.orEmpty().forEachIndexed { i, row ->
            put("front_${i+1}", row.front)
            put("back_${i+1}", row.back)
        }
    }
    return PageDocument(tool.title, PromptTemplate.TOOL_PAGE.system,
        fields, listOfNotNull(tool.description, preview).joinToString("\n"), rules = PromptTemplate.TOOL_PAGE)
}
