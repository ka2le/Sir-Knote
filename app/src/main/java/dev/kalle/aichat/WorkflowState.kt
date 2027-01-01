package dev.kalle.aichat

import org.json.JSONObject
import org.json.JSONArray

/** Local unfinished instructions; changing scope never submits the stored text. */
internal class ActionDrafts(saved: String = "{}", private val save: (String) -> Unit = {}) {
    private val entries = linkedMapOf<String, String>().apply {
        runCatching { JSONObject(saved) }.getOrNull()?.let { json ->
            val ordered = json.optJSONArray("entries")
            if (ordered != null) for (i in maxOf(0, ordered.length() - 32) until ordered.length()) {
                ordered.optJSONObject(i)?.let { row ->
                    val key = row.optString("key")
                    if (key.isNotEmpty()) put(key, row.optString("text"))
                }
            } else json.keys().asSequence().take(32).forEach { key -> json.optString(key).takeIf { it.isNotBlank() }?.let { put(key, it) } }
        }
    }
    fun get(page: ActionPage) = entries[page.draftKey()].orEmpty()
    fun put(page: ActionPage, text: String) {
        val key = page.draftKey()
        entries.remove(key)
        if (text.isNotEmpty()) entries[key] = text
        while (entries.size > 32) entries.remove(entries.keys.first())
        save(JSONObject().put("entries", JSONArray(entries.map { (key, text) -> JSONObject().put("key", key).put("text", text) })).toString())
    }
}

internal fun ActionPage.draftKey(): String = when (this) {
    is ActionPage.NoteEditor -> "note:$id:$sort"
    is ActionPage.Notes -> "notes:" + ids.sorted().joinToString(",")
    is ActionPage.Conversation -> "chat:${id ?: "new"}"
    ActionPage.History -> "history"
    is ActionPage.Playground -> "playground:${tool?.name.orEmpty()}"
}

internal data class NoteMatch(val field: String, val start: Int, val end: Int)
private data class SearchHit(val match: NoteMatch, val text: String, val item: CheckItem?)

// Use the very same occurrence for the overview excerpt and the editor jump.
private fun Note.searchHit(query: String): SearchHit? {
    val needle = query.trim().takeIf { it.isNotEmpty() } ?: return null
    fun hit(field: String, text: String, item: CheckItem? = null): SearchHit? {
        val start = text.indexOf(needle, ignoreCase = true)
        return if (start < 0) null else SearchHit(NoteMatch(field, start, start + needle.length), text, item)
    }
    return hit("title", title) ?: hit("body", body)
        ?: items.firstNotNullOfOrNull { hit("item:${it.id}", it.text, it) }
        ?: photos.firstNotNullOfOrNull { hit("photo:${it.id}", it.name) }
        ?: tags.firstNotNullOfOrNull { hit("tags", it) }
        ?: files.firstNotNullOfOrNull { hit("file:${it.id}", it.name) }
        ?: hit("summary", summary) ?: listTypeTag?.let { hit("type", it.name) }
}

internal fun Note.findMatch(query: String): NoteMatch? = searchHit(query)?.match

internal data class SearchExcerpt(val text: String, val start: Int, val end: Int, val title: Boolean,
                                  val itemChecked: Boolean? = null)

internal fun Note.searchExcerpt(query: String): SearchExcerpt? {
    val (match, text, item) = searchHit(query) ?: return null
    val title = match.field == "title"
    val lineStart = text.lastIndexOf('\n', match.start - 1) + 1
    val lineEnd = text.indexOf('\n', match.end).let { if (it < 0) text.length else it }
    // Keep the hit near the start even in a narrow tile at large text sizes.
    val leading = if (title) 8 else 14
    val from = if (lineEnd - lineStart <= 20 || match.start - lineStart <= leading) lineStart else
        text.lastIndexOf(' ', match.start - 1).takeIf { it >= match.start - leading }?.plus(1) ?: match.start
    val prefix = if (from > lineStart) "…" else ""
    val start = prefix.length + match.start - from
    val to = minOf(lineEnd, match.end + 120)
    val suffix = if (to < lineEnd) "…" else ""
    val checked = item?.takeIf { checklist && !it.section && !isSourceNoteKind(listKind) }?.checked
    return SearchExcerpt(prefix + text.substring(from, to) + suffix, start, start + match.end - match.start, title, checked)
}

internal enum class NoteRepair(val label: String) {
    MODEL("Choose model"), MODEL_FILE("Select model file"), STORE_ORDER("Choose store order"),
    ROUTE("Open store order"), CODEX("Sign in"), DETAILS("Details")
}
internal class ActionProblem(message: String, val repair: NoteRepair, val routeId: String? = null) : IllegalArgumentException(message)
internal fun Throwable.noteRepair(): NoteRepair? = when (this) {
    is ActionProblem -> repair
    is java.io.FileNotFoundException, is SecurityException -> NoteRepair.MODEL_FILE
    is CloudFailure -> NoteRepair.CODEX.takeIf { status == 401 || code in setOf("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused") }
    else -> null
}
