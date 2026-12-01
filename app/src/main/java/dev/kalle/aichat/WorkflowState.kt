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
internal fun Note.findMatch(query: String): NoteMatch? {
    val needle = query.trim().takeIf { it.isNotEmpty() } ?: return null
    val fields = listOf("title" to title, "body" to body) + items.map { "item:${it.id}" to it.text } +
        photos.map { "photo:${it.id}" to it.name } + tags.map { "tags" to it }
    return fields.firstNotNullOfOrNull { (field, text) -> text.indexOf(needle, ignoreCase = true)
        .takeIf { it >= 0 }?.let { NoteMatch(field, it, it + needle.length) } }
}

internal enum class NoteRepair(val label: String) {
    MODEL("Choose model"), MODEL_FILE("Select model file"), STORE_ORDER("Choose store order"),
    ROUTE("Open store order"), CODEX("Sign in"), DETAILS("Details")
}
internal class ActionProblem(message: String, val repair: NoteRepair) : IllegalArgumentException(message)
internal fun Throwable.noteRepair(): NoteRepair? = when (this) {
    is ActionProblem -> repair
    is java.io.FileNotFoundException, is SecurityException -> NoteRepair.MODEL_FILE
    is CloudFailure -> NoteRepair.CODEX.takeIf { status == 401 || code in setOf("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused") }
    else -> null
}
