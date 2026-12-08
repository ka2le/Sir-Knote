package dev.kalle.aichat

import java.util.Locale

internal data class Department(val name: String, val words: List<String>)
private fun department(name: String, words: String) = Department(name, words.split('|'))
internal val shopDepartments = listOf(
    department("Frukt & grönt", "äpp|banan|päron|frukt|grönsak|tomat|gurka|sallad|potatis|lök|morot|avokado|svamp|lemon|apple|vegetable|fruit"),
    department("Bröd", "bröd|bread|fralla|bulle|knäcke"),
    department("Kött & fisk", "kött|kyckling|fisk|lax|korv|bacon|meat|chicken|fish"),
    department("Mejeri & ägg", "mejeri|mjölk|grädde|smör|ost|yoghurt|ägg|milk|cream|cheese|egg"),
    department("Skafferi", "porridge|havre|gryn|pasta|ris|mjöl|socker|kaffe|te |konserv|olja|krydd|fling|cereal"),
    department("Fryst", "edamame|fryst|frys|glass|frozen"),
    department("Hem & hygien", "tvätt|disk|tvål|papper|schampo|tand|soap|detergent"),
)
internal val storageThemes = listOf(
    department("Jul", "jul|christmas"), department("Påsk", "påsk|easter"),
    department("Vinter & säsong", "säsong|vinter|skid|halsduk|möss|mössa|vantar|season|winter"),
    department("Skor", "skolåda|skor|stöv|crocs|shoe"),
    department("Barnkläder", "bebisklä|barnklä|kläder bebis|overall|pyjamas|stl|tjejkläder"),
    department("Kläder", "kläder|jacka|tröja|byxor|clothes"),
    department("Leksaker & böcker", "leksak|böck|barnbö|babblarna|brio|pokemon|toy|book"),
    department("Bebis & textil", "bebis|bärsele|bröstpump|spjälsäng|filt|gardin|matta|handduk"),
    department("Kök & hem", "kök|kaffe|pärm|manual|sängben|lägenhet|matlåda|kopp"),
    department("Verktyg & teknik", "färg|målar|skrivar|filament|dator|robot|tools|paint"),
    department("Minnen", "nostalgi|foto|gamla saker|minnen"),
)
internal fun theme(text: String, kind: String): String {
    val lower = text.lowercase(Locale.ROOT)
    val departments = if (kind == "shopping") shopDepartments else storageThemes
    if (kind == "storage" && "säsongslåda" in lower) return "Vinter & säsong"
    fun hits(word: String): Int {
        var count = 0
        var at = lower.indexOf(word)
        while (at >= 0) { count++; at = lower.indexOf(word, at + word.length) }
        return count
    }
    val scored = departments.map { d -> d to d.words.sumOf { hits(it) } }
    return scored.maxByOrNull { it.second }?.takeIf { it.second > 0 }?.first?.name ?: "Övrigt"
}

internal data class StorageBox(val label: String, val contents: String)
internal fun storageBox(text: String): StorageBox? =
    Regex("""^\s*(\d+(?:\s*\([^)]*\))?)\s*[-–—]\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)
        .matchEntire(text)?.let { StorageBox(it.groupValues[1], it.groupValues[2]) }

// Only an explicit selection enables a specialised list view.
internal fun Note.effectiveKind(): String =
    if (checklist && listKind in setOf("shopping", "store_order", "storage", TimestampedList.KIND, BooksWire.KIND, BookNotesWire.KIND, PodcastNotesWire.KIND)) listKind else "plain"

internal fun Note.allowsAutoTag(synced: Boolean): Boolean =
    promptTemplate == null && effectiveKind() == "plain" && !(checklist && synced && tags.isNotEmpty())

internal fun sortedItems(note: Note, mode: String, context: List<Note>): List<CheckItem> {
    if (mode == "time") return note.items.sortedBetweenSections({ it.section },
        compareBy<CheckItem> { if (it.timestampDraft == null) it.timestamp ?: Long.MAX_VALUE else Long.MAX_VALUE })
    val kind = note.effectiveKind()
    val departments = if (kind == "shopping") shopDepartments else storageThemes
    // An attached store-route note can list department names in the desired order.
    val route = context.filter { it.alwaysContext && it.id != note.id }
        .filter { Regex("butik|store|supermarket|ordning|order|runda", RegexOption.IGNORE_CASE).containsMatchIn(it.playgroundText()) }
        .joinToString("\n") { it.playgroundText() }.lowercase(Locale.ROOT)
    val ordered = departments.sortedBy { d ->
        val hits = (listOf(d.name.lowercase(Locale.ROOT)) + d.words).map { route.indexOf(it) }.filter { it >= 0 }
        hits.minOrNull() ?: Int.MAX_VALUE
    }.map { it.name }
    val comparator = when (mode) {
        "alpha" -> compareBy<CheckItem> { it.text.lowercase(Locale.ROOT) }
        "number" -> compareBy<CheckItem> { storageBox(it.text)?.label?.takeWhile(Char::isDigit)?.toIntOrNull() ?: Int.MAX_VALUE }
        "theme", "store" -> compareBy<CheckItem> {
            ordered.indexOf(theme(it.text, kind)).let { i -> if (i < 0) Int.MAX_VALUE else i }
        }
        else -> return note.items
    }
    return note.items.sortedBetweenSections({ it.section }, comparator, { !it.checked })
}

// Complete, explicitly delimited documents. Never silently shorten a route or an attachment.
internal fun Note.contextDocument() = org.json.JSONObject().put("id", id).put("title", heading)
    .put("body", body).put("list_type", effectiveKind()).put("tags", org.json.JSONArray(tags))
    .put("items", org.json.JSONArray(items.mapIndexed { index, row -> org.json.JSONObject()
        .put("row", index + 1).put("text", row.text).put("checked", row.checked).apply {
            row.passage?.let { put("passage",it.json()) }
            row.podcastPosition?.let { put("podcastPosition", it.json()) }
            if (row.timestamp != null || row.timestampDraft != null) put("datetime", TimestampedList.display(row))
            if (row.section) put("section", true).put("section_color", row.sectionColor ?: org.json.JSONObject.NULL).put("color_below", row.colorBelow)
        } }))
    .put("image_names", org.json.JSONArray(photos.map { it.name }))
    .put("files", org.json.JSONArray(files.map { it.json() }))

internal fun contextText(notes: List<Note>, exclude: String? = null): String {
    val attached = notes.filter { it.alwaysContext && it.hasContent && it.id != exclude }.sortedBy { it.id }
    if (attached.isEmpty()) return ""
    return org.json.JSONArray(attached.map { it.contextDocument() }).toString()
}

internal fun shoppingRoute(note: Note, notes: List<Note>): Note {
    val routes = notes.filter { it.id != note.id && it.effectiveKind() == "store_order" }
    val route = if (note.storeOrderId != null) routes.find { it.id == note.storeOrderId }
        else routes.singleOrNull()
    if (route == null) throw ActionProblem("No store order selected for ${note.heading}.", NoteRepair.STORE_ORDER)
    if (route.items.none { it.text.isNotBlank() }) throw ActionProblem("${route.heading} is empty. Add the route sections in order.", NoteRepair.ROUTE)
    return route
}

internal fun completionCandidates(input: String, notes: List<Note>, questions: List<String> = emptyList()): List<String> {
    val prefix = input.trimStart()
    if (prefix.length < 2 || prefix.length > 400) return emptyList()
    val corpus = notes.sortedByDescending { it.alwaysContext }.flatMap { note ->
        listOf(note.title) + note.body.lines() + note.items.map { it.text } +
            note.items.flatMap { (storageBox(it.text)?.contents ?: it.text).split(',') }
    } + questions
    return corpus.asSequence().map { it.trim().removePrefix("[ ] ").removePrefix("[x] ") }
        .filter { it.length > prefix.length && it.length <= 400 && it.startsWith(prefix, ignoreCase = true) }
        .distinctBy { it.lowercase(Locale.ROOT) }.take(3).toList()
}

internal fun completionText(input: String, answer: String): String? {
    val line = answer.trim().removeSurrounding("\"").lineSequence().firstOrNull().orEmpty()
    val suffix = (if (line.startsWith(input, ignoreCase = true)) line.drop(input.length).trimStart() else line).take(120)
    if (suffix.isBlank()) return null
    return input + (if (input.lastOrNull()?.isWhitespace() == true || suffix.first() in ".,;:!?" ) "" else " ") + suffix
}
