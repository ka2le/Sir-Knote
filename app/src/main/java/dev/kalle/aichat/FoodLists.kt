package dev.kalle.aichat

internal val foodListLabels = mapOf("meals" to "Meals", "pantry" to "Pantry")
private const val IDEAS = "Ideas to try"

// Food's plate rims, plus a berry accent for ideas. Store the chosen swatch
// on the divider once, never infer it again from a renamed or moved heading.
internal const val YOLK = 0xFFF3C653
internal const val CARROT = 0xFFF3A77A
internal const val CUCUMBER = 0xFFA9C78D
internal const val BERRY = 0xFFDE96AC
private val foodPalette = listOf(YOLK, CUCUMBER, CARROT, BERRY, 0xFF7AD6D2, 0xFFC5A8F5, 0xFF8FBFF7)

internal fun Note.colorNewFoodSections(previous: List<CheckItem>, explicit: Set<String> = emptySet()): Note {
    if (!checklist || listKind !in foodListLabels) return this
    val known = previous.filter { it.section }.mapTo(hashSetOf()) { it.id }
    val used = items.filter { it.section }.mapNotNullTo(hashSetOf()) { it.sectionColor }
    var index = 0
    return copy(items = items.map { row ->
        if (!row.section) return@map row
        val slot = index++ % foodPalette.size
        if (row.id in known || row.id in explicit || row.sectionColor != null || !row.colorBelow) return@map row
        val preferred = when {
            listKind == "pantry" -> when (row.pantryRole) {
                "usually" -> CUCUMBER
                "often" -> CARROT
                "extras" -> YOLK
                else -> foodPalette[slot]
            }
            row.text.trim().let { it.equals(IDEAS, true) || it.equals("Att testa", true) } -> BERRY
            else -> foodPalette[slot]
        }
        val color = preferred.takeUnless { it in used } ?: foodPalette.firstOrNull { it !in used } ?: preferred
        used.add(color)
        row.copy(sectionColor = color, colorBelow = true)
    })
}

// Old versions did not distinguish an untouched section from a cleared
// swatch. Limit the live upgrade to wholly unstyled Food templates.
internal fun Note.upgradeFoodColors(): Note {
    val sections = items.filter { it.section }
    if (sections.any { it.sectionColor != null || !it.colorBelow }) return this
    val template = when (listKind) {
        "pantry" -> sections.map { it.pantryRole }.toSet() == pantrySections.keys
        "meals" -> sections.any { it.text == "Family" } && sections.any { it.text == IDEAS || it.text == "Att testa" }
        else -> false
    }
    return if (template) colorNewFoodSections(emptyList()) else this
}

// Cold provider reads and the open editor must agree on the new divider's ID
// even before the first edit persists the upgraded list.
internal fun Note.withIdeasSection(): Note {
    if (!checklist || listKind != "meals" || items.any {
        it.section && it.text.trim().let { title -> title.equals(IDEAS, true) || title.equals("Att testa", true) }
    }) return this
    val key = java.util.UUID.nameUUIDFromBytes("ideas/$id".toByteArray()).toString()
    if (items.any { it.id == key }) return this
    return copy(items = items + CheckItem(id = key, text = IDEAS, section = true)).colorNewFoodSections(items)
}

// A block pasted into a new food row is one undoable insertion. Preserve the
// original row identity and never split an existing meal or ordinary note.
internal fun Note.pasteFoodRows(row: CheckItem, text: String): Note? {
    if (listKind !in foodListLabels || row.section || row.checked || row.text.isNotBlank() ||
        row.recipe.isNotEmpty() || row.meta.isNotEmpty() || ('\n' !in text && '\r' !in text)) return null
    val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    if (lines.isEmpty()) return null
    val index = items.indexOf(row)
    if (index < 0) return null
    return copy(items = items.toMutableList().apply {
        this[index] = row.copy(text = lines.first())
        addAll(index + 1, lines.drop(1).map { CheckItem(text = it) })
    })
}
internal val pantrySections = mapOf("usually" to "Usually at home", "often" to "Often bought", "extras" to "Recipe extras")

// Only seed on an explicit type choice. A rename, read or reconnect never resets the user's sections.
internal fun Note.chooseListKind(kind: String): Note {
    if (kind == listKind || !checklist) return this
    val changed = copy(listKind = kind)
    val label = foodListLabels[kind] ?: return changed
    val rows = if (items.singleOrNull()?.let { !it.section && it.text.isBlank() && it.recipe.isEmpty() && it.meta.isEmpty() } == true)
        emptyList() else items
    val seeded = when {
        kind == "pantry" -> {
            // Existing loose rows remain unclassified. Keep role identity separate from the displayed name.
            val classified = rows.map { row ->
                if (!row.section || row.pantryRole.isNotEmpty()) return@map row
                val role = pantrySections.entries.find { it.value.equals(row.text.trim(), ignoreCase = true) }?.key
                if (role == null) row else row.copy(pantryRole = role)
            }
            classified + pantrySections.filterKeys { role -> classified.none { it.section && it.pantryRole == role } }
                .map { (role, name) -> CheckItem(text = name, section = true, pantryRole = role) }
        }
        rows.any { it.section } -> rows
        else -> listOf(CheckItem(text = "Family", section = true)) + rows +
            listOf(CheckItem(text = "Person 1", section = true), CheckItem(text = "Person 2", section = true))
    }
    return changed.copy(title = title.ifBlank { label }, items = seeded).colorNewFoodSections(rows).withIdeasSection()
}

// Only an explicit check in Sir Knote is dated. Leave imports and pre-existing checks undated.
internal fun CheckItem.setListCheck(value: Boolean, kind: String, now: Long = System.currentTimeMillis()): CheckItem {
    if (kind == "storage" && !section && storageBox(text) != null) return checkBoxContents(value)
    if (section || checked == value) return this
    return copy(checked = value, checkedAt = if (value && kind == "shopping") now else 0)
}
