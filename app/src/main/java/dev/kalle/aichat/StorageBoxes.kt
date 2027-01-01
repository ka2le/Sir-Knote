package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

// Keep the card as the one saved row, including its original ID, files and Keep mapping.
// Only an edit needs metadata. Ranges let a draft be empty or contain commas of its own.
private const val STORAGE_META = "dev.kalle.aichat.storage"
private fun CheckItem.boxMeta() = appMeta(STORAGE_META).takeIf { it.isNotEmpty() }?.let(::JSONObject) ?: JSONObject()

internal data class BoxPart(val row: CheckItem, val start: Int) {
    val end get() = start + row.text.length
}

// A comma can introduce the size of the preceding garment, or finish a description.
// “stl 80 tröjor”, with its own noun, still starts a new item.
private val sizeDetail = Regex("""(?:stl\.?\s*)?(?:\d{2,3}(?:\s*(?:och|till|[-/])\s*(?:stl\s*)?\d{2,3})*(?:\s+blandat)?|mm|med mera|behöver sorteras)""", RegexOption.IGNORE_CASE)
private val clothing = Regex("""kläder|tröj|byxor|pyjamas|jacka|overall|skor|stövlar|klänning""", RegexOption.IGNORE_CASE)
private fun String.contentRanges(keepTogether: List<IntRange>): List<IntRange> = buildList {
    var depth = 0
    var start = 0
    for (i in 0..length) {
        if (keepTogether.any { i in it }) continue
        when (this@contentRanges.getOrNull(i)) {
            '(' -> depth++
            ')' -> if (depth > 0) depth--
            ',', '\n', null -> {
                if (depth > 0 && i < length) continue
                while (start < i && this@contentRanges[start].isWhitespace()) start++
                var end = i
                while (end > start && this@contentRanges[end - 1].isWhitespace()) end--
                if (end > start) {
                    val detail = substring(start, end)
                    val previous = lastOrNull()
                    val attach = previous != null && '\n' !in substring(previous.last + 1, start) &&
                        (detail.equals("stl", true) || sizeDetail.matches(detail) &&
                            (!detail.first().isDigit() || clothing.containsMatchIn(substring(previous))))
                    if (attach) set(lastIndex, previous.first until end) else add(start until end)
                }
                start = i + 1
            }
        }
    }
}

internal class BoxContents(val source: CheckItem, val box: StorageBox, keepTogether: List<IntRange> = emptyList()) {
    private val base = source.text.length - box.contents.length
    private val meta = source.boxMeta()
    val parts: List<BoxPart> = readParts(keepTogether)
    val items = parts.map { it.row }

    private fun readParts(keepTogether: List<IntRange>): List<BoxPart> {
        val saved = meta.optJSONArray("parts")
        val contents = box.contents
        if (saved != null && meta.optInt("hash") == contents.hashCode()) {
            val ids = mutableSetOf<String>()
            var previous = -1
            val parts = buildList {
                for (i in 0 until saved.length()) {
                    val entry = saved.optJSONObject(i) ?: break
                    val start = entry.optInt("start", -1)
                    val end = entry.optInt("end", -1)
                    val id = entry.optString("id")
                    if (start <= previous || end !in start..contents.length || id.isBlank() || !ids.add(id)) break
                    val row = CheckItem(id, contents.substring(start, end), source.checked || entry.optBoolean("checked"))
                    add(BoxPart(row, base + start))
                    previous = end
                }
            }
            if (parts.size == saved.length()) return parts
        }
        val prefix = if (saved == null) source.id else "${source.id}/${contents.hashCode()}"
        return contents.contentRanges(keepTogether).mapIndexed { index, range ->
            BoxPart(CheckItem("$prefix/$index", contents.substring(range), source.checked), base + range.first)
        }
    }

    fun withItems(next: List<CheckItem>, preserveSeparators: Boolean = false): CheckItem {
        if (next == items && !preserveSeparators) return source
        val sameOrder = preserveSeparators || items.size == next.size && items.indices.all { items[it].id == next[it].id }
        val ranges = JSONArray()
        val checked = next.isNotEmpty() && next.all { it.checked }
        val contents = buildString {
            var cursor = base
            next.forEachIndexed { index, item ->
                if (sameOrder) {
                    append(source.text, cursor, parts[index].start)
                    cursor = parts[index].end
                } else if (index > 0) append(", ")
                val start = length
                append(item.text)
                ranges.put(JSONObject().put("id", item.id).put("start", start).put("end", length).apply {
                    if (!checked && item.checked) put("checked", true)
                })
            }
            if (sameOrder) append(source.text, cursor, source.text.length)
        }
        val fields = source.boxMeta().put("hash", contents.hashCode()).put("parts", ranges)
        return source.copy(text = source.text.take(base) + contents, checked = checked)
            .withAppMeta(STORAGE_META, fields.toString())
    }
}

internal fun CheckItem.boxContents(): BoxContents? =
    if (section) null else storageBox(text)?.let { BoxContents(this, it) }

// Seed only this inventory, once per box. Preserve the user's actual text, order,
// edits, links and dates, including boxes added since the supplied list was made.
internal fun Note.prepareMovingBoxes(): Note {
    if (!isMovingBoxes) return this
    return copy(items = items.map { row ->
        val group = row.boxContents() ?: return@map row
        if (row.boxMeta().has("parts")) row
        else group.withItems(group.items, preserveSeparators = true).copy(checked = row.checked)
    })
}

internal fun CheckItem.boxHeading(defaultColor: Long?): CheckItem {
    val custom = sectionColor != null || boxMeta().optBoolean("customColor")
    return CheckItem(id, storageBox(text)!!.label, section = true,
        sectionColor = if (custom) sectionColor else defaultColor, colorBelow = !custom || colorBelow)
}

internal fun CheckItem.withBoxStyle(heading: CheckItem) =
    copy(sectionColor = heading.sectionColor, colorBelow = heading.colorBelow)
        .withAppMeta(STORAGE_META, boxMeta().put("customColor", true).toString())

internal fun CheckItem.checkBoxContents(value: Boolean): CheckItem {
    if (meta.isEmpty()) return copy(checked = value)
    val group = boxContents() ?: return copy(checked = value)
    return group.withItems(group.items.map { it.copy(checked = value) }).copy(checked = value)
}

// A card edit can change the delimiters. Match untouched occurrences in order, even
// for repeated names. Renumbering alone never changes the children.
internal fun CheckItem.withCardText(value: String): CheckItem {
    val changed = copy(text = value)
    if (meta.isEmpty() || value == text) return changed
    val old = boxContents() ?: return changed
    val card = storageBox(value) ?: return changed
    if (old.box.contents == card.contents) return changed
    // When just one existing item changes, keep explicit boundaries on the
    // other items (including a comma typed into a single child in section view).
    for (part in old.parts) {
        val suffix = text.length - part.end
        val end = value.length - suffix
        if (end < part.start || !value.startsWith(text.take(part.start)) || !value.endsWith(text.takeLast(suffix))) continue
        val replacement = value.substring(part.start, end)
        if (replacement.count { it == ',' || it == '\n' } == part.row.text.count { it == ',' || it == '\n' }) {
            return old.withItems(old.items.map { if (it.id == part.row.id) it.copy(text = replacement) else it })
        }
    }
    val before = old.box.contents
    val after = card.contents
    val prefix = before.commonPrefixWith(after).length
    val suffix = before.commonSuffixWith(after).length.coerceAtMost(minOf(before.length, after.length) - prefix)
    val untouched = old.parts.mapNotNull { part ->
        if (part.row.text.none { it == ',' || it == '\n' }) return@mapNotNull null
        val start = part.start - (text.length - before.length)
        val end = start + part.row.text.length
        when {
            end <= prefix -> start until end
            start >= before.length - suffix -> (after.length - before.length).let { start + it until end + it }
            else -> null
        }
    }
    val updated = BoxContents(changed, card, untouched)
    val remaining = old.items.toMutableList()
    val rows = updated.items.map { item ->
        val index = remaining.indexOfFirst { it.text == item.text }
        if (index < 0) null else remaining.removeAt(index)
    }.mapIndexed { i, match ->
        match ?: old.items.getOrNull(i)?.takeIf { old.items.size == updated.items.size && it in remaining }
            ?.copy(text = updated.items[i].text) ?: updated.items[i].copy(id = newId())
    }
    return updated.withItems(rows, preserveSeparators = true)
}

// The editor uses the ordinary section and item controls. Resolve virtual child keys
// back to the original row for search, file offsets, list edits and collapsed state.
internal class StorageSections(note: Note, val expanded: Boolean) {
    val boxes = note.items.mapNotNull { it.boxContents() }.associateBy { it.source.id }
    val parents = buildMap {
        if (expanded) for ((id, box) in boxes) box.parts.forEach { put(it.row.id, id) }
    }
    val themes = note.items.filterNot { it.section }.associate { it.id to theme(it.text, "storage") }
    private val inherited = note.items.sectionColors()
    val headings = boxes.mapValues { (id, box) ->
        box.source.boxHeading(inherited[id] ?: note.storageThemeColor(themes[id]))
    }
    val colors = buildMap {
        putAll(inherited)
        for ((id, heading) in headings) {
            val color = heading.sectionColor
            if (color == null) remove(id) else {
                put(id, color)
                if (heading.colorBelow && expanded) boxes.getValue(id).items.forEach { put(it.id, color) }
            }
        }
    }
    fun owner(id: String) = parents[id] ?: id
    fun part(id: String) = boxes[parents[id]]?.parts?.find { it.row.id == id }

    fun visible(rows: List<CheckItem>, collapsed: Set<String>): SectionRows {
        val result = rows.visibleSectionRows(collapsed)
        if (!expanded) return result
        val counts = result.hiddenCounts.toMutableMap()
        val visible = buildList {
            for (row in result.visible) {
                val heading = headings[row.id]
                add(heading ?: row)
                if (heading == null) continue
                val items = boxes.getValue(row.id).items
                if (row.id in collapsed) counts[row.id] = items.size else addAll(items)
            }
        }
        return SectionRows(visible, counts)
    }
}

internal fun Note.editBox(id: String, edit: (List<CheckItem>) -> List<CheckItem>): Note {
    val box = items.find { it.id == id }?.boxContents() ?: return this
    return replaceBoxes(mapOf(id to box.withItems(edit(box.items))))
}

private fun Note.replaceBoxes(changes: Map<String, CheckItem>,
                              relocate: ((String, Int) -> Pair<String, Int>?)? = null): Note {
    if (changes.isEmpty()) return this
    val next = copy(items = items.map { changes[it.id] ?: it })
    if (files.isEmpty()) return next
    val before = items.filter { it.id in changes }.associate { it.id to it.boxContents()!! }
    val after = changes.values.mapNotNull { it.boxContents() }
    val targets = after.flatMap { box -> box.parts.map { it.row.id to (box.source.id to it) } }.toMap()
    return next.copy(files = files.mapNotNull { file ->
        val box = before[file.field.removePrefix("item:")] ?: return@mapNotNull file
        val part = box.parts.find { file.offset in it.start..it.end }
            ?: return@mapNotNull file.copy(offset = rebaseFileOffset(file.offset, box.source.text, changes.getValue(box.source.id).text))
        val local = file.offset - part.start
        val move = relocate?.invoke(part.row.id, local)
        val (id, target) = targets[move?.first ?: part.row.id] ?: return@mapNotNull null
        file.copy(field = "item:$id", offset = target.start + (move?.second ?: rebaseFileOffset(local, part.row.text, target.row.text)))
    })
}

internal fun Note.splitBoxItem(parent: String, id: String, added: String, start: Int, end: Int): Note {
    val box = items.find { it.id == parent }?.boxContents() ?: return this
    val index = box.items.indexOfFirst { it.id == id }
    val source = box.items.getOrNull(index) ?: return this
    val left = start.coerceIn(0, source.text.length)
    val right = end.coerceIn(left, source.text.length)
    val rows = box.items.toMutableList()
    rows[index] = source.copy(text = source.text.take(left))
    rows.add(index + 1, source.copy(id = added, text = source.text.drop(right)))
    return replaceBoxes(mapOf(parent to box.withItems(rows))) { key, offset ->
        if (key == id && offset >= right) added to offset - right else null
    }
}

internal fun Note.mergeBoxItem(parent: String, id: String): Note {
    val box = items.find { it.id == parent }?.boxContents() ?: return this
    val index = box.items.indexOfFirst { it.id == id }
    val previous = box.items.getOrNull(index - 1) ?: return this
    val rows = box.items.toMutableList()
    val source = rows.removeAt(index)
    if (previous.checked != source.checked) return this
    rows[index - 1] = previous.copy(text = previous.text + source.text)
    return replaceBoxes(mapOf(parent to box.withItems(rows))) { key, offset ->
        when (key) {
            id -> previous.id to previous.text.length + offset
            previous.id -> key to offset
            else -> null
        }
    }
}

internal fun Note.deleteCheckedContents(): Note {
    val changes = items.mapNotNull { it.boxContents() }.filter { box -> box.items.any { it.checked } }
        .associate { it.source.id to it.withItems(it.items.filterNot { row -> row.checked }) }
    val updated = replaceBoxes(changes)
    return updated.copy(items = updated.items.filter { it.section || !it.checked || storageBox(it.text) != null })
}

internal fun Note.moveBoxItem(from: String, id: String, to: String, target: String, after: Boolean): Note {
    val source = items.find { it.id == from }?.boxContents() ?: return this
    val destination = items.find { it.id == to }?.boxContents() ?: return this
    val moving = source.items.find { it.id == id } ?: return this
    if (id == target) return this
    val rows = destination.items.filterNot { it.id == id }.toMutableList()
    val index = if (target == to) 0 else {
        val position = rows.indexOfFirst { it.id == target }
        if (position < 0) return this
        position + if (after) 1 else 0
    }
    rows.add(index, moving)
    return replaceBoxes(buildMap {
        if (from != to) put(from, source.withItems(source.items - moving))
        put(to, destination.withItems(rows))
    })
}
