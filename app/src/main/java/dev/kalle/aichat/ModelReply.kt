package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

// Small models sometimes include reasoning, a Markdown fence or a short introduction.
private val reasoning = Regex("""^(?:<think>.*?</think>\s*)+""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private fun visibleReply(answer: String): String {
    require(answer.length <= 128_000) { "The model reply was too long." }
    val visible = answer.trimStart { it.isWhitespace() || it == '\uFEFF' }.replaceFirst(reasoning, "").trim()
    require(!visible.startsWith("<think>", ignoreCase = true)) { "The model did not finish its answer." }
    return visible
}

// Read a complete outer value, respecting quoted brackets and escaped quotes. Never
// turn a partial response, a nested example or two competing answers into a note edit.
internal fun replyJson(answer: String): Any? {
    val text = visibleReply(answer)
    var start = -1
    val stack = ArrayDeque<Char>()
    var quote = '\u0000'
    var escaped = false
    var value: Any? = null
    for ((i, c) in text.withIndex()) {
        if (stack.isEmpty() && c != '[' && c != '{') continue
        if (quote != '\u0000') {
            if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == quote) quote = '\u0000'
            continue
        }
        when (c) {
            '"', '\'' -> quote = c
            '[', '{' -> {
                if (stack.isEmpty()) start = i
                require(stack.size < 48) { "The model reply was nested too deeply." }
                stack.addLast(if (c == '[') ']' else '}')
            }
            ']', '}' -> {
                require(stack.removeLast() == c) { "The model returned mismatched brackets." }
                if (stack.isEmpty()) {
                    require(value == null) { "The model returned more than one answer." }
                    value = JSONTokener(text.substring(start, i + 1)).nextValue()
                }
            }
        }
    }
    require(stack.isEmpty()) { "The model did not finish the list or object." }
    return value
}

private val tagLabel = Regex("""^(?:selected\s+|suggested\s+)?tags?\s*:\s*""", RegexOption.IGNORE_CASE)
private val bullet = Regex("""^(?:[-*•]|\d+[.)])\s+""")

internal fun tagGrammar(catalog: List<NoteTag>): String {
    if (catalog.isEmpty()) return """root ::= "[]" """
    val choices = catalog.joinToString(" | ") {
        val jsonName = JSONObject.quote(it.name)
        "\"" + jsonName.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
    return """
        root ::= "[" ws (name (ws "," ws name)*)? ws "]"
        name ::= $choices
        ws ::= [ \t\n\r]{0,4}
    """.trimIndent()
}

internal data class TagEvidence(val tag: String, val noteIds: Set<String>)
internal data class NoteSuggestions(val tags: Set<String>, val summary: String, val newTags: Set<String> = emptySet(),
    val evidence: List<TagEvidence> = emptyList())

internal fun summaryPatternSupported(summary: String): Boolean {
    if (summary.isBlank()) return true // An explicitly undone suggestion stays settled.
    val parts = summary.split('·')
    return parts.size == 2 && parts.all { it.any(Char::isLetterOrDigit) }
}

// The host's name in shared instructions is not evidence of what a note is about.
internal fun summaryContextSupported(note: Note, summary: String): Boolean {
    val host = Regex("\\bsir\\s*knote\\b", RegexOption.IGNORE_CASE)
    if (!host.containsMatchIn(summary.substringBefore('·'))) return true
    return sequenceOf(note.title, note.body).plus(note.items.asSequence().map { it.text })
        .plus(note.photos.asSequence().map { it.name }).any(host::containsMatchIn)
}

internal fun NoteSuggestions.forNote(note: Note): NoteSuggestions {
    require(summary.isNotBlank() && summaryPatternSupported(summary)) { "Write the summary as two nonempty parts: context · core point, with context first." }
    require(summaryContextSupported(note, summary)) { "The summary used Sir Knote as context without support in the note. Use the note's own app name or subject." }
    return this
}

internal fun parseNoteSuggestions(answer: String, catalog: List<NoteTag>, limited: Boolean = false): NoteSuggestions {
    require(!limited) { "The tags and summary reply was cut off." }
    val root = replyJson(answer) as? JSONObject ?: error("Expected tags and summary in one JSON object.")
    val tags = root.opt("tags") as? JSONArray ?: error("The reply is missing its tags array.")
    val summary = (root.opt("summary") as? String)?.replace(Regex("\\s+"), " ")?.trim()
    require(!summary.isNullOrBlank()) { "The reply is missing its summary." }
    require(summary.any(Char::isLetterOrDigit)) { "The summary contains no words." }
    require(summary.length <= 2000) { "The summary was too long." }
    val proposed = root.opt("new_tags")
    require(proposed == null || proposed is JSONArray) { "new_tags must be an array." }
    val newTags = linkedSetOf<String>()
    if (proposed is JSONArray) {
        require(proposed.length() <= 8) { "Suggest at most eight new tags." }
        for (i in 0 until proposed.length()) {
            val name = (proposed.opt(i) as? String)?.replace(Regex("\\s+"), " ")?.trim()
            require(!name.isNullOrBlank() && name.length <= 60 && name.any(Char::isLetterOrDigit)) { "A new tag needs a short name (1–60 characters)." }
            if (newTags.none { it.equals(name, true) }) newTags += name
        }
    }
    val proof = root.opt("evidence")
    require(proof == null || proof is JSONArray) { "evidence must be an array." }
    val evidence = if (proof is JSONArray) {
        require(proof.length() <= 16) { "Too many shared themes." }
        List(proof.length()) { index ->
            val item = proof.opt(index) as? JSONObject ?: error("A theme needs a tag and note_ids.")
            val name = (item.opt("tag") as? String)?.trim().orEmpty()
            val ids = item.opt("note_ids") as? JSONArray ?: error("A theme needs note_ids.")
            require(name.isNotBlank() && name.length <= 60 && ids.length() <= 24) { "Invalid tag evidence." }
            TagEvidence(name, (0 until ids.length()).map { i -> (ids.opt(i) as? String)?.takeIf { it.isNotBlank() }
                ?: error("A batch note id must be a string.") }.toSet())
        }
    } else emptyList()
    return NoteSuggestions(parseTags(tags.toString(), catalog), summary, newTags, evidence)
}

// Ask for 3–8 words, but keep a complete 9–11-word answer visible. Store longer answers intact.
internal fun summaryForOverview(summary: String): String {
    val text = summary.replace(Regex("\\s+"), " ").trim()
    val words = Regex("\\S+").findAll(text).filter { it.value.any(Char::isLetterOrDigit) }.toList()
    return if (words.size < 12) text else text.take(words[10].range.last + 1).trimEnd() + "…"
}

internal fun noteSuggestionsGrammar(catalog: List<NoteTag>, noteIds: List<String> = emptyList()): String {
    val tags = tagGrammar(catalog).replaceFirst("root ::=", "tags ::=")
    val idRule = if (noteIds.isEmpty()) "string" else noteIds.joinToString(" | ") {
        "\"" + JSONObject.quote(it).replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
    return """
        root ::= "{" ws "\"tags\"" ws ":" ws tags ws "," ws "\"new_tags\"" ws ":" ws new-tags ws "," ws "\"evidence\"" ws ":" ws evidence ws "," ws "\"summary\"" ws ":" ws string ws "}"
        evidence ::= "[" ws (proof (ws "," ws proof){0,15})? ws "]"
        proof ::= "{" ws "\"tag\"" ws ":" ws new-tag ws "," ws "\"note_ids\"" ws ":" ws "[" ws (batch-id (ws "," ws batch-id){0,23})? ws "]" ws "}"
        batch-id ::= $idRule
        new-tags ::= "[" ws (new-tag (ws "," ws new-tag){0,7})? ws "]"
        new-tag ::= "\"" char{1,60} "\""
        string ::= "\"" char{1,1024} "\""
        char ::= [^"\\\x00-\x1f] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4})
    """.trimIndent() + "\n" + tags + if (catalog.isEmpty()) "\nws ::= [ \\t\\n\\r]{0,4}" else ""
}

internal fun parseTags(answer: String, catalog: List<NoteTag>, limited: Boolean = false): Set<String> {
    val names = catalog.map { it.name }
    fun match(token: String): String? {
        val raw = token.trim()
        return names.find { it.equals(raw, true) } ?: run {
            val bare = raw.removePrefix("#").trim().trim('"', '\'', '\u201c', '\u201d', '*', '`').trim()
            names.find { it.equals(bare, true) }
        }
    }
    fun fields(obj: JSONObject, vararg keys: String): Any? {
        val key = obj.keys().asSequence().singleOrNull { actual -> keys.any { it.equals(actual, true) } }
        return key?.let(obj::opt)
    }
    val visible = visibleReply(answer)
    val root = replyJson(answer)
    val result = linkedSetOf<String>()
    fun addText(text: String) {
        match(text)?.let { result += it; return }
        for (line in text.lines()) {
            val entry = line.trim().replaceFirst(tagLabel, "").replaceFirst(bullet, "").trim()
            val whole = match(entry)
            if (whole != null) result += whole
            else {
                val described = entry.substringBefore(" — ").substringBefore(" - ").substringBefore(": ")
                val named = match(described)
                if (named != null) result += named
                else entry.split(',', ';', '|').mapNotNullTo(result, ::match)
            }
        }
    }
    val values = if (root is JSONObject) fields(root, "tags", "tag", "labels", "selected_tags") else root
    when (values) {
        is JSONArray -> {
            if (values.length() == 0) return emptySet()
            for (index in 0 until values.length()) {
                when (val item = values.opt(index)) {
                    is String -> addText(item)
                    is JSONObject -> (fields(item, "name", "tag") as? String)?.let(::match)?.let(result::add)
                }
            }
        }
        is String -> addText(values)
        else -> if (root == null) {
            require(!limited) { "The tag reply was cut off before a complete list." }
            val plain = visible.lines().filterNot { it.trim().startsWith("```") || it.trim().startsWith("~~~") }.joinToString("\n").trim()
            if (match(plain) == null && plain.replaceFirst(tagLabel, "").trimEnd('.').lowercase() in
                setOf("none", "no tags", "no matching tags", "no applicable tags")) return emptySet()
            addText(plain)
        }
    }
    require(result.isNotEmpty()) { "The reply contained no recognizable catalog tags." }
    return result
}
