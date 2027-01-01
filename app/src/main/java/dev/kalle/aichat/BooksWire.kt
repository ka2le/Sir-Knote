// Protocol v1 is mirrored in Readwing and Sir Knote. Keep the wire fields and merge semantics compatible.
package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

internal object BooksWire {
    const val AUTHORITY = "dev.kalle.aichat.books"
    const val URI = "content://$AUTHORITY/items"
    const val NOTE_ID = "linked-readwing-books-to-get"
    const val KIND = "books_to_get"
    data class Row(val id: String, val text: String, val checked: Boolean = false, val meta: String = "")
    fun encode(rows: List<Row>): String = JSONArray(rows.map {
        JSONObject().put("id", it.id).put("text", it.text).put("checked", it.checked).putRowMeta(it.meta)
    }).toString()
    fun decode(raw: String): List<Row> {
        require(raw.length <= 500_000) { "Book list is too large" }
        val array = JSONArray(raw)
        val rows = List(array.length()) { i ->
            val row = array.getJSONObject(i)
            Row(row.getString("id"), row.getString("text"), row.getBoolean("checked"), row.rowMeta())
        }
        require(rows.all { it.id.isNotBlank() } && rows.map { it.id }.distinct().size == rows.size) { "Invalid book item IDs" }
        return rows
    }
    // Apply only the fields and occurrences changed by this editor. A stale edit never revives a deleted item.
    fun merge(current: List<Row>, before: List<Row>, after: List<Row>): List<Row> {
        val old = before.associateBy { it.id }
        val wanted = after.associateBy { it.id }
        val removed = old.keys - wanted.keys
        val result = current.filterNot { it.id in removed }.map { row ->
            val base = old[row.id]; val next = wanted[row.id]
            if (base == null || next == null) row else row.copy(
                text = if (base.text != next.text) next.text else row.text,
                meta = mergeRowMeta(row.meta, next.meta, base.meta),
                checked = if (base.checked != next.checked) next.checked else row.checked)
        }.toMutableList()
        after.forEachIndexed { index, row ->
            if (row.id !in old && result.none { it.id == row.id }) {
                val previous = after.take(index).lastOrNull { prior -> result.any { it.id == prior.id } }
                val following = after.drop(index + 1).firstOrNull { later -> result.any { it.id == later.id } }
                val at = when {
                    previous != null -> result.indexOfFirst { it.id == previous.id } + 1
                    following != null -> result.indexOfFirst { it.id == following.id }
                    else -> result.size
                }
                result.add(at, row)
            }
        }
        val common = old.keys.intersect(wanted.keys).intersect(result.map { it.id }.toSet())
        if (before.filter { it.id in common }.map { it.id } != after.filter { it.id in common }.map { it.id }) {
            val byId = result.associateBy { it.id }
            val ordered = after.filter { it.id in common }.map { byId.getValue(it.id) }.iterator()
            return result.map { if (it.id in common) ordered.next() else it }
        }
        return result
    }
}
