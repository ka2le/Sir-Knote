package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

// Store only completed model classifications. Reparse against the live list before use.
internal class SavedSortCache(private val read: () -> String?, private val write: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis) {
    private data class Entry(val key: String, val answer: String, val time: Long)
    private val entries = mutableListOf<Entry>()
    init {
        try {
            val saved = JSONArray(read() ?: "[]")
            for (i in 0 until saved.length()) {
                val row = saved.getJSONObject(i)
                entries += Entry(row.getString("key"), row.getString("answer"), row.getLong("time"))
            }
        } catch (_: Exception) { entries.clear() }
        trim()
    }
    private fun trim() {
        val time = now()
        entries.removeAll { time < it.time || time - it.time >= 7 * 24 * 60 * 60 * 1000L }
        while (entries.size > 32) entries.removeAt(0)
    }
    private fun save() = write(JSONArray(entries.map {
        JSONObject().put("key", it.key).put("answer", it.answer).put("time", it.time)
    }).toString())
    fun get(key: String): String? {
        trim()
        return entries.firstOrNull { it.key == key }?.let { entry ->
            entries.remove(entry); entries += entry.copy(time = now()); save(); entry.answer
        }
    }
    fun put(key: String, answer: String) {
        entries.removeAll { it.key == key }
        entries += Entry(key, answer, now()); trim(); save()
    }
}

internal fun sortCacheKey(model: String, system: String, question: String, sections: List<Boolean>): String {
    val input = JSONArray(listOf("sort-v1", model, system, question, JSONArray(sections))).toString()
    return MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
