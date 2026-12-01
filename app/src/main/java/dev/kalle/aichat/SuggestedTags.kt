package dev.kalle.aichat

internal data class ResolvedTags(val names: Set<String>, val created: List<NoteTag>)

// Resolve against the live catalog: reuse spelling and identity across notes and never
// revive a configured tag removed while inference was running.
internal fun resolveSuggestedTags(suggestions: NoteSuggestions, catalog: List<NoteTag>): ResolvedTags {
    val names = suggestions.tags.mapNotNull { name -> catalog.find { it.name.equals(name, true) }?.name }.toMutableSet()
    val created = mutableListOf<NoteTag>()
    for (name in suggestions.newTags) {
        val known = (catalog + created).find { it.name.equals(name, true) }
        if (known != null) names += known.name
        else {
            val tag = NoteTag(name, starterTags[(catalog.size + created.size) % starterTags.size].color,
                id = newId(), loose = true)
            created += tag
            names += tag.name
        }
    }
    return ResolvedTags(names, created)
}
