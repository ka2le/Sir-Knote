package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal const val DEEP_LIMIT = 4_000_000
private val supportedLists = setOf("plain", "storage", "store_order") + FoodWire.kinds
internal val Note.supportsDeepList get() = checklist && listKind in supportedLists && id != BooksWire.NOTE_ID

private fun CheckItem.deepRow() = JSONObject().put("id", id).put("text", text).apply {
    if (section) put("section", true)
    else put("checked", checked)
    if (sectionColor != null) put("sectionColor", sectionColor)
    if (colorBelow != section) put("colorBelow", colorBelow)
    if (checkedAt > 0) put("checkedAt", checkedAt)
    if (pantryRole.isNotEmpty()) put("role", pantryRole)
    putRowMeta(meta)
    if (recipe.isNotBlank()) put("recipe", JSONObject(recipe))
}

// The current list stays easy to edit. History stores each distinct row state once,
// with ordered zero-based references for each snapshot, newest first.
internal fun Note.deepCopy(versions: List<NoteVersion>): String {
    require(supportsDeepList)
    val groups = JSONArray()
    var children = JSONArray()
    if (items.firstOrNull()?.section != true)
        groups.put(JSONObject().put("id", "").put("text", "Unfiled").put("items", children))
    for (row in items) {
        if (row.section) {
            children = JSONArray()
            groups.put(row.deepRow().put("items", children))
        } else children.put(row.deepRow())
    }
    val rows = linkedMapOf<CheckItem, Int>()
    val snapshots = JSONArray()
    for (version in versions) {
        val old = version.note
        if (old.id != id || !old.supportsDeepList) continue
        val order = JSONArray()
        for (row in old.items) order.put(rows.getOrPut(row) { rows.size })
        snapshots.put(JSONObject().put("id", version.id).put("savedAt", version.savedAt)
            .put("title", old.title).put("kind", old.listKind).put("order", order))
    }
    return JSONObject().put("knote", 1).put("id", id).put("kind", listKind)
        .put("title", title).put("revision", revision).put("updated", updated)
        .put("sections", groups).apply {
            if (listKind in foodListLabels) put("food", 1)
            if (snapshots.length() > 0) {
                put("versionRows", JSONArray(rows.keys.map { it.deepRow() }))
                put("versions", snapshots)
            }
        }.toString()
}

internal data class DeepPastePlan(val before: Note, val after: Note, val foodDetails: Boolean) {
    private val old = before.items.associateBy { it.id }
    val added = after.items.count { !it.section && it.id !in old }
    val updated = after.items.count { it.id in old && old[it.id] != it }
    val differences by lazy { versionDiff(before.versionLines(), after.versionLines()).filter { it.change != 0 } }
}

private fun JSONObject.stringField(key: String) = opt(key) as? String ?: error("Missing or invalid $key.")
private fun JSONObject.boolField(key: String, fallback: Boolean): Boolean =
    if (!has(key)) fallback else opt(key) as? Boolean ?: error("Invalid $key.")
private fun JSONObject.integerField(key: String): Long {
    val n = opt(key)
    require(n is Long || n is Int) { "Invalid $key." }
    return (n as Number).toLong()
}

private fun JSONObject.readDeepRow(previous: CheckItem?, section: Boolean, kind: String): CheckItem {
    val id = stringField("id")
    require(id.isNotBlank() && id !in setOf("header", "add", "checked-heading", "tag-error")) { "Invalid row ID." }
    require(previous == null || previous.section == section) { "An ID cannot change between a section and an item." }
    require(boolField("section", section) == section) { "Unexpected section in items." }
    val base = previous ?: CheckItem(id = id, section = section)
    val role = if (has("role")) stringField("role") else base.pantryRole
    require(role.isEmpty() || (section && kind == "pantry" && role in pantrySections)) { "Invalid pantry role." }
    val checked = boolField("checked", base.checked)
    require(!section || !checked) { "A section cannot be checked." }
    val stamp = when {
        !checked -> 0L
        has("checkedAt") -> integerField("checkedAt").also { require(it >= 0L) { "Invalid check date." } }
        else -> base.checkedAt
    }
    val color = when {
        !has("sectionColor") -> base.sectionColor
        isNull("sectionColor") -> null
        else -> integerField("sectionColor")
    }
    val meta = if (!has("meta")) base.meta else {
        val incoming = getJSONObject("meta")
        if (kind == "meals" && incoming.has("disabled"))
            require(incoming.opt("disabled") is Boolean) { "Invalid meal status." }
        mergeRowMeta(base.meta, incoming.toString())
    }
    return base.copy(text = stringField("text"), checked = checked, checkedAt = stamp,
        meta = meta,
        pantryRole = role, sectionColor = color, colorBelow = boolField("colorBelow", base.colorBelow))
}

private fun Note.isEmptyTemplate(): Boolean {
    if (items.isEmpty() || items.singleOrNull()?.let { !it.section && it.text.isBlank() && !it.checked && it.recipe.isEmpty() && it.meta.isEmpty() } == true)
        return true
    if (listKind !in foodListLabels) return false
    val defaults = Note(checklist = true).chooseListKind(listKind).items
    return items.size == defaults.size && items.zip(defaults).all { (a, b) -> a.copy(id = b.id) == b }
}

// Preserve local identities and keep unmatched rows in their original sections.
// Only a blank checklist can adopt another kind. No clipboard value selects a
// database record, grants access to other notes, or writes over local history.
internal fun Note.previewDeepPaste(text: String): DeepPastePlan {
    require(supportsDeepList)
    require(text.length in 1..DEEP_LIMIT) { "Choose one list up to 4 million characters." }
    val tokens = JSONTokener(text.trim().removePrefix("\uFEFF"))
    val root = tokens.nextValue() as? JSONObject ?: error("Copy a list with Deep Copy first.")
    require(tokens.nextClean() == '\u0000') { "Paste one list at a time." }
    // A Food export can contain both lists. Read only the open list's kind.
    val data = if (!root.has("kind") && root.optInt("food") == 1) {
        val keys = foodListLabels.keys.filter { root.has(it) }
        val key = keys.singleOrNull() ?: listKind.takeIf { it in keys }
            ?: error("Open Meals or Pantry to paste that part of the Food export.")
        root.getJSONObject(key).also {
            require(!it.has("kind") || it.stringField("kind") == key) { "List type mismatch." }
            it.put("food", 1).put("kind", key)
        }
    } else root
    val kind = data.stringField("kind")
    require(kind in supportedLists && (if (data.has("knote")) data.integerField("knote") == 1L
        else kind in foodListLabels && data.integerField("food") == 1L)) { "Unsupported list format." }
    val blank = isEmptyTemplate()
    require(kind == listKind || (blank && listKind == "plain" && title.isBlank())) {
        "This is a $kind list. Open a matching list or a new blank checklist."
    }
    val groups = data.getJSONArray("sections")
    require(groups.length() > 0) { "Missing sections." }
    val old = items.associateBy { it.id }
    val seen = hashSetOf<String>()
    val incoming = mutableListOf<CheckItem>()
    val placeholders = mutableMapOf<String, String>()
    val explicitColors = mutableSetOf<String>()
    var foodDetails = data.has("history")
    fun read(json: JSONObject, section: Boolean) {
        val row = json.readDeepRow(old[json.stringField("id")], section, kind)
        require(seen.add(row.id)) { "Duplicate row ID. Give each new row a unique ID." }
        if (json.has("recipe")) foodDetails = true
        incoming.add(row)
    }
    for (i in 0 until groups.length()) {
        val section = groups.getJSONObject(i)
        val id = section.stringField("id")
        if (id.isEmpty()) require(i == 0) { "Unfiled entries must come first." }
        else {
            read(section, true)
            if (section.has("sectionColor")) explicitColors.add(id)
            if (section.has("replacesEmpty")) placeholders[id] = section.stringField("replacesEmpty")
        }
        val rows = section.getJSONArray("items")
        for (j in 0 until rows.length()) read(rows.getJSONObject(j), false)
    }
    val next = if (blank && (listKind !in foodListLabels || groups.length() >= items.size)) incoming
        else mergeDeepRows(incoming, seen, placeholders)
    val name = if ((title.isBlank() || data.optString("id") == id) && data.has("title")) data.stringField("title") else title
    val pasted = copy(title = name, listKind = kind, items = next)
    val result = if (data.has("knote")) pasted else pasted.colorNewFoodSections(items, explicitColors)
    if (kind in FoodWire.kinds) {
        val response = FoodWire.handle("read", JSONObject().put("id", id), listOf(result)).response
        require(!JSONObject(response).has("error")) { "Too large to share with Food App. Paste fewer entries." }
    }
    return DeepPastePlan(this, result, foodDetails)
}

private fun Note.mergeDeepRows(incoming: List<CheckItem>, seen: Set<String>, placeholders: Map<String, String>): List<CheckItem> {
    val original = items.filter { it.section }
    val used = original.filter { it.id in seen }.mapTo(hashSetOf()) { it.id }
    val retained = mutableMapOf<String, MutableList<CheckItem>>()
    var group = ""
    for (row in items) {
        if (row.section) group = row.id
        else if (row.id !in seen) retained.getOrPut(group) { mutableListOf() }.add(row)
    }
    val headings = mutableListOf<CheckItem>()
    val pasted = mutableMapOf<String, MutableList<CheckItem>>()
    group = ""
    for (row in incoming) {
        if (!row.section) {
            pasted.getOrPut(group) { mutableListOf() }.add(row)
            continue
        }
        val match = if (row.id in used) null else original.singleOrNull { old ->
            old.id !in used && when {
                row.pantryRole.isNotEmpty() -> old.pantryRole == row.pantryRole
                old.text.trim().equals(row.text.trim(), true) -> true
                listKind != "meals" -> false
                row.text == "Ideas to try" && old.text.equals("Att testa", true) -> true
                else -> old.text == placeholders[row.id] && retained[old.id].isNullOrEmpty()
            }
        }
        val heading = when {
            match == null -> row
            else -> match.copy(text = if (match.text == placeholders[row.id]) row.text else match.text,
                meta = mergeRowMeta(match.meta, row.meta))
        }
        headings.add(heading)
        group = heading.id
        used.add(group)
    }
    val order = if (original.all { it.id in used }) headings else {
        val byId = headings.associateBy { it.id }
        val existing = original.mapTo(hashSetOf()) { it.id }
        original.map { byId[it.id] ?: it } + headings.filter { it.id !in existing }
    }
    return buildList {
        fun appendGroup(id: String) {
            addAll(pasted[id].orEmpty())
            addAll(retained[id].orEmpty())
        }
        appendGroup("")
        for (heading in order) {
            add(heading)
            appendGroup(heading.id)
        }
    }
}
