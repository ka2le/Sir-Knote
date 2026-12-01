package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

// The model classifies products. The app performs the stable permutation itself.
// No identity order is supplied for the model to copy back as a supposed sort.
internal class ShoppingSort(val note: Note, val route: Note) {
    val products = note.items.mapIndexedNotNull { i, item ->
        if (item.section || item.checked || item.text.isBlank() || divider.matches(item.text)) null else "item_${i + 1}" to item.text
    }.toMap()
    val sections = route.items.mapIndexedNotNull { i, item ->
        item.text.takeIf { it.isNotBlank() }?.let { (i + 1) to it }
    }.toMap()

    fun prompt(template: String): String = renderPrompt(template, mapOf(
        "products" to JSONObject(products).toString(),
        "store_sections" to JSONArray(sections.values.toList()).toString(),
        "shopping_note" to JSONObject().put("title", note.copy(items = note.items.filter { it.section || !it.checked }).heading).put("body", note.body).toString(),
        "store_note" to JSONObject().put("id", route.id).put("title", route.heading).put("body", route.body).toString(),
        "preserved_rows" to JSONObject(note.items.mapIndexedNotNull { i, item ->
            "item_${i + 1}".takeUnless { it in products || item.checked && !item.section }?.let { it to item.text }
        }.toMap()).toString(),
    ))

    fun parse(answer: String): ShoppingMatches {
        if (answer.isBlank()) return ShoppingMatches(emptyMap(), "")
        val obj = replyJson(answer) as? JSONObject ?: throw IllegalArgumentException("The model did not return product-to-section matches.")
        if (obj.length() == 0) return ShoppingMatches(emptyMap(), "")
        require(obj.keys().asSequence().toSet() == products.keys) {
            "The model omitted products or returned the old order format. The list was kept unchanged. Reset the shopping sort prompt if you edited its output format."
        }
        val matched = products.keys.associateWith { key ->
            val value = obj.opt(key) as? String
            require(value != null) { "Expected a store section name for ${products[key]}." }
            if (value.isBlank()) 0 else {
                val exact = sections.entries.filter { normalize(it.value) == normalize(value) }
                val candidates = if (exact.isNotEmpty()) exact else sections.entries.filter {
                    it.value.split(Regex("""\s+[—–-]\s+|:"""), limit = 2).any { part -> normalize(part) == normalize(value) }
                }
                require(candidates.size == 1) { "The model cited a missing or ambiguous store section for ${products[key]}: $value" }
                candidates.single().key
            }
        }
        val indices = note.items.indices.toList().sortedBetweenSections({ note.items[it].section },
            compareBy { index -> matched["item_${index + 1}"]?.takeIf { it > 0 } ?: Int.MAX_VALUE },
            { index -> !note.items[index].checked })
        val order = indices.joinToString(",") { (it + 1).toString() }
        val current = note.items.indices.joinToString(",") { (it + 1).toString() }
        return ShoppingMatches(if (order == current) emptyMap() else mapOf("order" to order), products.entries.joinToString("\n") { (key, text) ->
            "$text → ${sections[matched.getValue(key)] ?: "Unmatched; kept at end"}"
        })
    }

    fun grammar(): String {
        require(products.isNotEmpty())
        val keys = products.keys.joinToString(" | ") { "\"\\\"$it\\\"\"" }
        val names = (sections.values + "").distinct().joinToString(" | ") {
            "\"" + JSONObject.quote(it).replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }
        return """
            root ::= "{" ws pair (ws "," ws pair)* ws "}"
            pair ::= ($keys) ws ":" ws ($names)
            ws ::= [ \t\n\r]{0,4}
        """.trimIndent()
    }

    // Classification keys are positional. Carry them through the applied permutation
    // using stable row IDs before caching the newly ordered list.
    fun rebase(answer: String, updated: Note): String {
        if (answer.isBlank()) return answer
        val assignments = replyJson(answer) as JSONObject
        if (assignments.length() == 0) return answer
        val byId = products.keys.associate { key ->
            note.items[key.removePrefix("item_").toInt() - 1].id to assignments.getString(key)
        }
        return JSONObject(updated.items.mapIndexedNotNull { index, item ->
            byId[item.id]?.let { "item_${index + 1}" to it }
        }.toMap()).toString()
    }

    private companion object {
        val divider = Regex("""^\s*[-–—_=]{2,}.*[-–—_=]{2,}\s*$""")
        fun normalize(text: String) = text.trim().replace(Regex("[—–−]"), "-")
            .replace(Regex("\\s+"), " ").lowercase(java.util.Locale.ROOT)
    }
}

internal data class ShoppingMatches(val fields: Map<String, String>, val details: String)
