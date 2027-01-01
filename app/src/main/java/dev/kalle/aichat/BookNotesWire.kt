// Local reading-note protocol v1. Mirrored in Readwing and Sir Knote.
package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

internal object BookNotesWire {
    const val KIND = "book_notes"
    const val URI = "content://dev.kalle.aichat.books/notes"
    data class Passage(val chapter: Int, val start: Int, val end: Int, val quote: String,
        val page: Int, val percent: Double, val pdfPoints: List<Int>? = null, val bookPage: Int? = null) {
        val pageNumber get() = if(pdfPoints!=null) page else bookPage
        val sectionOrder get() = if(pdfPoints!=null) page-1 else chapter
        val textOrder get() = pdfPoints?.let { it[1].toLong()*1_000_000+it[0] } ?: start.toLong()
        fun json() = JSONObject().put("chapter", chapter).put("start", start).put("end", end)
            .put("quote", quote).put("page", page).put("percent", percent).put("pdfPoints",pdfPoints?.let { JSONArray(it) } ?: JSONObject.NULL).put("bookPage",bookPage ?: JSONObject.NULL)
    }
    data class Entry(val id: String, val text: String, val passage: Passage? = null, val meta: String = "")
    fun passage(j: JSONObject) = Passage(j.getInt("chapter"), j.getInt("start"), j.getInt("end"),
        j.getString("quote"), j.getInt("page"), j.getDouble("percent"),
        j.optJSONArray("pdfPoints")?.let { p -> List(p.length()) { p.getInt(it) } },
        if(j.opt("bookPage") is Number) j.getInt("bookPage") else null).also {
        require(it.chapter >= 0 && it.start >= 0 && it.end >= it.start && it.page >= 1 &&
            it.percent.isFinite() && it.percent in 0.0..100.0 && (it.bookPage==null || it.bookPage>0) && (it.pdfPoints==null || (it.pdfPoints.size==4 && it.pdfPoints.all { v -> v>=0 }))) { "Invalid passage" }
    }
    fun encode(rows: List<Entry>) = JSONArray(rows.map { JSONObject().put("id", it.id).put("text", it.text)
        .put("passage", it.passage?.json() ?: JSONObject.NULL).putRowMeta(it.meta) }).toString()
    fun decode(raw: String): List<Entry> {
        require(raw.length <= 500_000) { "Book notes are too large" }
        val j = JSONArray(raw)
        return List(j.length()) { i -> j.getJSONObject(i).let { Entry(it.getString("id"), it.getString("text"),
            it.optJSONObject("passage")?.let(::passage), it.rowMeta()) } }.also { rows ->
            require(rows.all { it.id.isNotBlank() } && rows.map { it.id }.distinct().size == rows.size) { "Invalid comment identities" }
        }
    }
    // Only changed fields apply. Remote additions survive; stale edits cannot resurrect deleted comments.
    fun merge(current: List<Entry>, before: List<Entry>, after: List<Entry>): List<Entry> {
        val old = before.associateBy { it.id }; val next = after.associateBy { it.id }
        val removed = old.keys - next.keys
        val result = current.filterNot { it.id in removed }.map { row ->
            val b = old[row.id]; val a = next[row.id]
            if(b==null || a==null) row else row.copy(
                text=if(b.text!=a.text) a.text else row.text,
                meta=mergeRowMeta(row.meta, a.meta, b.meta),
                passage=if(a.passage?.bookPage!=null && (b.passage?.bookPage!=a.passage.bookPage || b.passage?.percent!=a.passage.percent))
                    row.passage?.copy(bookPage=a.passage.bookPage,percent=a.passage.percent) else row.passage)
        }.toMutableList()
        after.filter { it.id !in old && current.none { c -> c.id == it.id } }.forEach { result.add(it) }
        return result.sortedWith(compareBy<Entry> { it.passage?.sectionOrder ?: -1 }.thenBy { it.passage?.textOrder ?: -1L })
    }
}
