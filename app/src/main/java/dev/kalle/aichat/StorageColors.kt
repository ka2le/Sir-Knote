package dev.kalle.aichat

private val movingBoxesTitle = Regex("""Example\s+storage\s+boxes""", RegexOption.IGNORE_CASE)

// The supplied list keeps its identity after a rename. A separate import may have a new ID.
internal val Note.isMovingBoxes get() = effectiveKind() == "storage" &&
    (id == "supplied-storage-2026" || movingBoxesTitle.matches(title.trim()))

internal fun Note.storageThemeColor(theme: String?): Long? {
    if (!isMovingBoxes) return null
    val swatch = when (theme) {
        "Jul" -> "Coral"
        "Påsk" -> "Butter"
        "Vinter & säsong" -> "Sky"
        "Skor" -> "Peach"
        "Barnkläder" -> "Lavender"
        "Kläder" -> "Blue"
        "Leksaker & böcker" -> "Lime"
        "Bebis & textil" -> "Rose"
        "Kök & hem" -> "Mint"
        "Verktyg & teknik" -> "Turquoise"
        "Minnen" -> "Amber"
        else -> "Silver"
    }
    return noteColors.first { it.name == swatch }.value
}
