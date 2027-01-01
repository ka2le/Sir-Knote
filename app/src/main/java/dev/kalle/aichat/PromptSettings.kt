package dev.kalle.aichat

import android.content.Context

// Keep the complete catalog in the reusable prefix, outside individual note requests.
internal fun notesSystemPrompt(instructions: String, catalog: List<NoteTag>): String =
    assembleSystemPrompt(PromptMode.TAGS, mapOf(PromptTemplate.SHARED to PromptTemplate.SHARED.system,
        PromptTemplate.TAGS to instructions), emptyList(), catalog)

internal data class PreparedPrompt(val text: String, val prefixEnd: Int = text.length)

internal class PromptSettings(context: Context) {
    private val prefs = context.getSharedPreferences("system_prompts", Context.MODE_PRIVATE)

    fun get(mode: PromptMode): String = get(mode.template)

    fun get(template: PromptTemplate): String {
        if (prefs.getBoolean("default_${template.name}", false)) return template.system
        prefs.getString("v2_${template.name}", null)?.let { saved ->
            val candidates=listOfNotNull(previousPromptDefaults[template], recentTagDefaults[template])
            val previous=candidates.sortedByDescending { it.first }.firstOrNull {
                saved.length>=it.first && promptDigest(saved.take(it.first))==it.second
            }
            if(previous!=null) return template.system+saved.drop(previous.first)
            return saved
        }
        // Keep earlier user customizations while migrating the formerly partial editors.
        val legacy = if (template in setOf(PromptTemplate.CHAT, PromptTemplate.TAGS)) prefs.getString(template.name, null) else null
        val oldDefault = if (template == PromptTemplate.CHAT) "You are a chatbot. Keep your answers concise."
            else "Tag the note as a whole. For a checklist, consider the title and the items together."
        return template.system + if (!legacy.isNullOrBlank() && legacy != oldDefault) "\n\nAdditional user instructions:\n$legacy" else ""
    }

    fun all(): Map<PromptTemplate, String> = PromptTemplate.entries.associateWith(::get)

    // Prompt notes keep stable operation identities and share the ordinary note presentation.
    // Incomplete edits persist separately until required data slots are present again.
    fun note(template: PromptTemplate) = Note(id = "prompt_${template.name}", checklist = false,
        title = prefs.getString("title_${template.name}", null) ?: template.title,
        body = prefs.getString("draft_${template.name}", null) ?: get(template),
        tags = prefs.getStringSet("tags_${template.name}", emptySet())?.toSet() ?: emptySet(),
        promptTemplate = template, updated = 0L)

    fun notes(): Map<PromptTemplate, Note> = PromptTemplate.entries.associateWith(::note)

    fun saveNote(note: Note) {
        val template = requireNotNull(note.promptTemplate)
        val valid = template.accepts(note.body)
        if (valid) save(template, note.body)
        prefs.edit().apply {
            putString("title_${template.name}", note.title)
            putStringSet("tags_${template.name}", note.tags.toSet())
            if (valid) remove("draft_${template.name}") else putString("draft_${template.name}", note.body)
        }.apply()
    }

    fun save(mode: PromptMode, text: String) = save(mode.template, text)

    fun save(mode: PromptTemplate, text: String) {
        require(text.isNotBlank())
        require(mode.slots.all { "{{$it}}" in text }) { "Keep these data slots: ${mode.slots.joinToString { "{{$it}}" }}" }
        prefs.edit().apply {
            // Persist a reset too, so it supersedes any legacy customization.
            putString("v2_${mode.name}", text)
            putBoolean("default_${mode.name}", text == mode.system)
            remove("draft_${mode.name}")
        }.apply()
    }

    fun system(mode: PromptMode, notes: List<Note>, catalog: List<NoteTag> = starterTags,
               exclude: String? = null, pageRules: PromptTemplate? = null, storeOrder: Note? = null,
               overrides: Map<PromptTemplate, String> = emptyMap()): String {
        return assembleSystemPrompt(mode, all() + overrides, notes, catalog, exclude, pageRules, storeOrder)
    }

    fun prepared(mode: PromptMode, notes: List<Note>, catalog: List<NoteTag>, exclude: String? = null,
                 pageRules: PromptTemplate? = null, storeOrder: Note? = null) =
        prepareSystemPrompt(mode, all(), notes, catalog, exclude, pageRules, storeOrder)
}

internal fun PromptTemplate.accepts(text: String) = text.isNotBlank() && slots.all { "{{$it}}" in text }
internal fun Note.promptChanged(): Boolean = promptTemplate?.let { body != it.system || title != it.title } ?: false

// Recognize previously saved defaults, including defaults with appended user preferences.
// Edited templates remain user-owned; resetting now records that future default upgrades apply.
private val previousPromptDefaults = mapOf(
    PromptTemplate.TAGS to (515 to "9a85d6162c7198f184168c6a3b6ec44a698cfa226545e42cabdc1163871f573a"),
    PromptTemplate.TAG_RETRY to (79 to "4301616c4d687d976a4ee237f73aa1d4bf12358c3f5c4939cef57c9cb1bf2c86"),
    PromptTemplate.SHARED to (463 to "d8240ce91a0591cdb264f49f9989b9cce3682d43ac3b7acd68259ac0764e943e"),
    PromptTemplate.CHAT to (228 to "c402d9611f023e7b6a1c0d20ba31cc2cbab888a3f399a8f3501df935f5cc14c7"),
    PromptTemplate.SORT to (1279 to "4d3f437f6403e3dff2475382eda8cb21354cd4260c45cb7573ac10f66bc55a7b"),
    PromptTemplate.LIST_PAGE to (639 to "f7f606d7f7b069a4b8d40f68b96475db55c88f1cc711ee6bb8c58fd10b0b4707"),
    PromptTemplate.CHAT_PAGE to (127 to "0cec1f100242c221006721ecba78ba3bdd1fd4d15003d11384a87900cce9417b"),
    PromptTemplate.PLAYGROUND_PAGE to (100 to "397da5ca76ed6bcf90037dec120baffc107b3ab03257fe27fcde82fcb8d1f922"),
    PromptTemplate.RULES to (777 to "111ed9e508a06c65bc4354d7f1f118bb662ee3a09b53d1384a0d2f25a44a3366"),
)

private val recentTagDefaults = mapOf(
    PromptTemplate.TAGS to (2389 to "65fb3c7e49ad0a7df9f788e6363cd009a16bb431a0fc9119fcb2594824aad7d9"),
    PromptTemplate.TAG_RETRY to (732 to "a5d7baf893dde5938c30fa69251da5244fee0f64d7094981b32fa8262987e353"),
)

private fun promptDigest(text: String) = java.security.MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

internal fun assembleSystemPrompt(mode: PromptMode, templates: Map<PromptTemplate, String>, notes: List<Note>,
                                 catalog: List<NoteTag> = starterTags, exclude: String? = null,
                                 pageRules: PromptTemplate? = null, storeOrder: Note? = null): String =
    prepareSystemPrompt(mode, templates, notes, catalog, exclude, pageRules, storeOrder).text

internal fun prepareSystemPrompt(mode: PromptMode, templates: Map<PromptTemplate, String>, notes: List<Note>,
                                 catalog: List<NoteTag> = starterTags, exclude: String? = null,
                                 pageRules: PromptTemplate? = null, storeOrder: Note? = null): PreparedPrompt {
    fun template(key: PromptTemplate) = templates.getValue(key)
    // Follow-ups deliberately exclude shared instructions and attached notes.
    if (mode == PromptMode.FOLLOW_UP) return PreparedPrompt(template(PromptTemplate.FOLLOW_UP))
    val common = template(PromptTemplate.SHARED)
    val stock = common == PromptTemplate.SHARED.system && template(mode.template) == mode.template.system
    // Both shopping contracts already carry the selected route. Never add a
    // second store via global references. Respect explicitly customized layouts.
    val sort = stock && mode == PromptMode.SORT && templates[PromptTemplate.SORT_REQUEST] == PromptTemplate.SORT_REQUEST.system
    val tags = stock && mode == PromptMode.TAGS
    val references = when {
        sort -> ""
        tags -> contextText(notes.filterNot { it.effectiveKind() == "store_order" }, exclude)
        else -> contextText(notes, exclude)
    }
    val shared = when {
        sort -> sharedCore
        tags -> sharedWithReferences
        else -> renderPrompt(common, mapOf("context" to references.ifEmpty { "[]" }))
    }
    val result = renderPrompt(template(mode.template), mapOf("shared" to shared, "tag_catalog" to tagCatalog(catalog),
        "page_rules" to (pageRules?.let(::template) ?: ""), "store_order" to (storeOrder?.contextDocument()?.toString() ?: "No store-order list selected.")))
    val instructions = if (mode == PromptMode.TAGS && (!template(PromptTemplate.TAGS).contains("\"summary\"") ||
            !template(PromptTemplate.TAGS).contains("context · core point") ||
            !template(PromptTemplate.TAGS).contains("\"new_tags\"") ||
            !template(PromptTemplate.TAGS).contains("Sir Knote above is only the host") ||
            !template(PromptTemplate.TAGS).contains("\"evidence\"") || !template(PromptTemplate.TAGS).contains("at least two"))) result + "\n\n" + """

        Required response for this operation: one JSON object {"tags":[],"new_tags":[],"evidence":[],"summary":"context · core point"}.
        Compare the supplied batch. Tags are reusable shared themes, not summaries or one-off tasks. Every proposed existing or new tag needs evidence {"tag":"name","note_ids":["n1","n2"]} from at least two distinct supplied notes, including target_id. Hypothetical future notes do not count. Reuse exact catalog names; new names should usually be 1–3 words. Empty tag/evidence arrays are valid and preferred when no common theme fits.
        Write a 3–8 word summary of only the target in its language, two nonempty parts separated by ·, context first. Use the target's named app/project or subject, then its core point. Never invent names or facts. Sir Knote is only the host unless the target itself names it. No Markdown or explanation. This response contract supersedes an earlier single-note or array-only tagging format.
    """.trimIndent() else result
    if (tags) {
        val stable = instructions + "\n\n$referenceHeading\n"
        return PreparedPrompt(stable + references.ifEmpty { "[]" }, stable.length)
    }
    val boundary = if (references.isEmpty()) instructions.length else instructions.indexOf(references).coerceAtLeast(0)
    return PreparedPrompt(instructions, boundary)
}
