package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Version 1 exchanges list fields and optional row metadata. Recipe JSON is owned by Food App. */
internal object FoodWire {
    const val URI = "content://dev.kalle.aichat.food"
    const val VERSION = 1
    const val MAX_CHARS = 350_000
    val kinds = foodListLabels.keys + "shopping"
    private val reservedKeys = setOf("header", "add", "checked-heading", "tag-error")
    data class Result(val response: String, val save: Note? = null)

    private fun Note.revisionToken() = MessageDigest.getInstance("SHA-256")
        .digest(encode().toByteArray()).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private fun Note.identity() = JSONObject().put("id", id).put("title", title).put("kind", listKind)

    private fun Note.snapshot() = identity().put("revision", revisionToken())
        .put("rows", JSONArray(items.map { row ->
            JSONObject().put("id", row.id).put("text", row.text).put("checked", row.checked)
                .put("section", row.section)
                .put("recipe", if (listKind == "meals" && !row.section) row.recipe else "")
                .put("role", if (listKind == "pantry" && row.section) row.pantryRole else "")
                .put("checkedAt", if (listKind == "shopping" && row.checked) row.checkedAt else 0)
                .apply {
                    putRowMeta(row.appMeta(FOOD_META))
                    if (listKind == "meals" && !row.section) {
                        val fields = optJSONObject("meta") ?: JSONObject()
                        put("meta", fields.put("disabled", row.meta.isNotEmpty() && JSONObject(row.meta).optBoolean("disabled")))
                    }
                    if (row.section && listKind in foodListLabels)
                        put("sectionColor", row.sectionColor ?: JSONObject.NULL).put("colorBelow", row.colorBelow)
                }
        }))

    private fun result(payload: JSONObject, save: Note? = null): Result {
        val json = payload.toString()
        // Check before accepting the mutation, including the response envelope and escaped recipe.
        return if (json.length > MAX_CHARS) Result("""{"error":"too_large"}""") else Result(json, save)
    }

    private fun CheckItem.applyFoodMeta(json: JSONObject, meal: Boolean): CheckItem {
        if (!json.has("meta")) return this
        val incoming = JSONObject(json.rowMeta())
        var row = this
        // Keep the original storage location for the v1 meal flag. Echoing the
        // default false must not turn an untouched legacy row into an edit.
        if (meal && incoming.has("disabled")) {
            val disabled = incoming.remove("disabled")
            require(disabled is Boolean) { "Invalid meal status" }
            val fields = if (meta.isEmpty()) JSONObject() else JSONObject(meta)
            if (disabled || fields.has("disabled")) row = copy(meta = fields.put("disabled", disabled).toString())
        }
        if (incoming.length() == 0) return row
        return row.withAppMeta(FOOD_META, mergeRowMeta(row.appMeta(FOOD_META), incoming.toString()))
    }

    private fun Note.withFoodRows(array: JSONArray): Note {
        val existing = items.associateBy { it.id }
        val seen = mutableSetOf<String>()
        val rows = List(array.length()) { index ->
            val json = array.getJSONObject(index)
            val id = json.getString("id")
            require(id.isNotBlank() && id !in reservedKeys && seen.add(id)) { "Invalid list row ID" }
            val section = json.getBoolean("section")
            val checked = json.getBoolean("checked")
            val previous = existing[id] ?: CheckItem(id = id, section = section)
            require(previous.section == section && !(section && checked)) { "Invalid list row type" }
            val text = json.getString("text")
            val recipe = if (listKind == "meals" && !section) json.optString("recipe", previous.recipe) else previous.recipe
            val role = if (listKind == "pantry" && section) json.optString("role", previous.pantryRole) else previous.pantryRole
            require(role.isEmpty() || role in pantrySections) { "Unknown pantry habit" }
            previous.applyFoodMeta(json, listKind == "meals" && !section)
                .copy(text = text, checked = checked, recipe = recipe, pantryRole = role)
        }
        if (listKind == "shopping") {
            require(rows.take(items.size) == items && rows.drop(items.size).all {
                !it.checked && !it.section && it.text.isNotBlank()
            }) { "Food App can only append shopping items" }
        }
        return if (rows == items) this
            else copy(items = rows, revision = revision + 1, updated = System.currentTimeMillis())
                .colorNewFoodSections(items).rebaseFiles(this)
    }

    fun handle(method: String, request: JSONObject, notes: List<Note>): Result {
        val allowed = notes.filter { it.effectiveKind() in kinds }
        return when (method) {
            "catalog" -> result(JSONObject().put("lists", JSONArray(allowed.sortedByDescending { it.updated }.map { it.identity() })))
            "create" -> {
                val kind = request.getString("kind")
                require(kind in kinds) { "Unsupported food list type" }
                val fresh = Note(checklist = true, title = foodListLabels[kind] ?: "Shopping", revision = 1)
                    .chooseListKind(kind)
                result(JSONObject().put("list", fresh.snapshot()), fresh)
            }
            "read", "apply" -> {
                val id = request.getString("id")
                val current = allowed.singleOrNull { it.id == id } ?: return Result("""{"error":"missing"}""")
                if (method == "read") result(JSONObject().put("list", current.snapshot()))
                else if (current.revisionToken() != request.getString("revision"))
                    result(JSONObject().put("error", "conflict").put("list", current.snapshot()))
                else {
                    val updated = current.withFoodRows(request.getJSONArray("rows"))
                    result(JSONObject().put("list", updated.snapshot()), updated.takeUnless { it === current })
                }
            }
            else -> throw IllegalArgumentException("Unknown food-list operation")
        }
    }
}
