package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

// Keep immutable snapshots in rows and undo history. Parse only at JSON boundaries.
internal fun JSONObject.rowMeta(): String {
    if (!has("meta")) return ""
    val fields = requireNotNull(optJSONObject("meta")) { "Expected a row metadata object." }
    return fields.toString()
}

internal fun JSONObject.putRowMeta(meta: String) = apply {
    if (meta.isNotEmpty()) put("meta", JSONObject(meta))
}

// Each provider owns one subobject. Never pass through private notebook keys or
// another provider's fields, even if a list changes kind.
internal const val FOOD_META = "dev.kalle.food"
internal const val READWING_META = "dev.kalle.leaf"
internal const val BUDS_META = "dev.kalle.podcasts"

internal fun CheckItem.appMeta(app: String): String =
    if (meta.isEmpty()) "" else JSONObject(meta).optJSONObject(app)?.toString().orEmpty()

internal fun CheckItem.withAppMeta(app: String, fields: String): CheckItem {
    if (fields.isEmpty()) return this
    val root = if (meta.isEmpty()) JSONObject() else JSONObject(meta)
    return copy(meta = root.put(app, JSONObject(fields)).toString())
}

// Omission means keep, including in nested objects. Arrays are single values
// and JSON null is data. With a before snapshot, skip stale, unchanged fields.
internal fun mergeRowMeta(current: String, after: String, before: String = ""): String {
    if (after.isEmpty() || after == before || after == current) return current
    val result = if (current.isEmpty()) JSONObject() else JSONObject(current)
    result.mergeFields(JSONObject(after), before.takeIf { it.isNotEmpty() }?.let(::JSONObject))
    return result.toString()
}

private fun JSONObject.mergeFields(after: JSONObject, before: JSONObject?) {
    for (key in after.keys()) {
        val value = after.get(key)
        val old = before?.opt(key)
        if (old is JSONArray && value is JSONArray && old.toString() == value.toString()) continue
        if (value is JSONObject) {
            val child = optJSONObject(key) ?: JSONObject()
            child.mergeFields(value, old as? JSONObject)
            if (old !is JSONObject || child.length() != 0) put(key, child)
        } else if (old == null || old != value) {
            put(key, value)
        }
    }
}
