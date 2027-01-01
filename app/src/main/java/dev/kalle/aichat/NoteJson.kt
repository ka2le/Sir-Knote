package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

private fun <T> JSONArray.mapObjects(f: (JSONObject) -> T) = List(length()) { f(getJSONObject(it)) }
internal fun Note.encode() = JSONObject().apply {
    if (listKind == "meals") put("mealSectionsVersion", 2)
    if (listKind in foodListLabels) put("foodColorsVersion", 1)
    put("list", checklist); put("title", title); put("body", body)
    put("items", JSONArray(items.map { JSONObject().put("id", it.id).put("text", it.text).put("checked", it.checked)
        .put("section", it.section).put("sectionColor", it.sectionColor ?: JSONObject.NULL).put("colorBelow", it.colorBelow).put("passage", it.passage?.json() ?: JSONObject.NULL)
        .apply {
            putRowMeta(it.meta)
            if (it.recipe.isNotEmpty()) put("recipe", it.recipe)
            if (it.pantryRole.isNotEmpty()) put("pantryRole", it.pantryRole)
            if (it.checkedAt > 0) put("checkedAt", it.checkedAt)
        }
        .put("podcastPosition", it.podcastPosition?.json() ?: JSONObject.NULL)
        .put("timestamp", it.timestamp ?: JSONObject.NULL).put("timestampDraft", it.timestampDraft ?: JSONObject.NULL) }))
    put("photos", JSONArray(photos.map { JSONObject().put("id", it.id).put("name", it.name) }))
    put("files", JSONArray(files.map { it.json() }))
    put("autoTagEmpty", autoTagEmpty)
    put("tags", JSONArray(tags)); put("rev", revision); put("tagRev", taggedRevision); put("updated", updated)
    put("pinned", pinned); put("context", alwaysContext); put("kind", listKind); put("cards", cardView)
    put("readingBookId", readingBookId ?: JSONObject.NULL)
    put("podcastId", podcastId ?: JSONObject.NULL)
    put("storeOrderId", storeOrderId ?: JSONObject.NULL)
    put("color", color ?: JSONObject.NULL)
    put("overviewOrder", overviewOrder ?: JSONObject.NULL)
    put("summary", summary); put("summaryRev", summaryRevision)
    put("summaryManual", summaryManual)
}.toString()

internal fun decodeNote(id: String, json: String, live: Boolean = false): Note {
    val j = JSONObject(json)
    val tags = j.getJSONArray("tags")
    return Note(id, j.getBoolean("list"), j.getString("title"), j.getString("body"),
        j.getJSONArray("items").mapObjects {
            val section = it.optBoolean("section")
            CheckItem(it.getString("id"), it.getString("text"), !section && it.getBoolean("checked"), section,
                if (it.opt("sectionColor") is Number) it.getLong("sectionColor") else null, it.optBoolean("colorBelow", section), it.optJSONObject("passage")?.let(BookNotesWire::passage),
                meta = it.optJSONObject("meta")?.toString().orEmpty(),
                recipe = it.optString("recipe", ""), pantryRole = it.optString("pantryRole", ""), checkedAt = it.optLong("checkedAt", 0),
                timestamp = if (it.opt("timestamp") is Number) it.getLong("timestamp") else null,
                timestampDraft = it.opt("timestampDraft") as? String,
                podcastPosition = it.optJSONObject("podcastPosition")?.let(PodcastNotesWire::position))
        },
        j.getJSONArray("photos").mapObjects { Photo(it.getString("id"), it.getString("name")) },
        List(tags.length()) { tags.getString(it) }.toSet(), j.getLong("rev"), j.getLong("tagRev"), j.getLong("updated"),
        j.optBoolean("pinned"), j.optBoolean("context"),
        j.optString("kind", "plain").takeIf { it in knownListKinds } ?: "plain", j.optBoolean("cards"),
        j.optString("storeOrderId").takeIf { j.opt("storeOrderId") is String && it.isNotBlank() },
        color = if (j.opt("color") is Number) j.getLong("color") else null,
        overviewOrder = if (j.opt("overviewOrder") is Number) j.getLong("overviewOrder") else null,
        readingBookId = j.optString("readingBookId").takeIf { j.opt("readingBookId") is String && it.isNotBlank() },
        podcastId = j.opt("podcastId") as? String,
        summary = j.optString("summary", ""), summaryRevision = j.optLong("summaryRev", -1), autoTagEmpty = j.optBoolean("autoTagEmpty"),
        summaryManual = j.optBoolean("summaryManual"), files = noteFiles(j.optJSONArray("files"))).let {
        val current = if (live && j.optInt("foodColorsVersion") < 1 && it.listKind in foodListLabels)
            it.upgradeFoodColors() else it
        if (live && j.optInt("mealSectionsVersion") < 2) current.withIdeasSection() else current
    }
}
