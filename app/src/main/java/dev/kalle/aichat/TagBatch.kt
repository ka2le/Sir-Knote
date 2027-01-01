package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal data class SharedTheme(val name: String, val notes: List<Note>)

/** Request-local ids keep evidence short and bind it to exact snapshots, never arbitrary saved ids. */
internal class TagBatch(val target: Note, val notes: List<Note>) {
    val byId = notes.mapIndexed { i, note -> "n${i+1}" to note }.toMap()
    val targetId = byId.entries.first { it.value.id == target.id }.key
    fun prompt(textLimit: Int = 16000): String {
        fun excerpt(text: String, limit: Int) = if (text.length <= limit) text
            else text.take(limit*2/3) + " … " + text.takeLast(limit/3)
        val targetLimit = if (notes.size==1) textLimit else (textLimit/3).coerceAtMost(4000)
        val peerLimit = ((textLimit-targetLimit)/((notes.size-1).coerceAtLeast(1))).coerceAtLeast(40)
        return JSONObject().put("target_id",targetId).put("notes",JSONArray(byId.map { (id,note) ->
            val text = if(note.checklist) listOf(note.body,note.items.joinToString("\n") { it.text }).filter { it.isNotBlank() }.joinToString("\n") else note.body
            val limit=if(note.id==target.id) targetLimit else peerLimit
            JSONObject().put("id",id).put("title",excerpt(note.title,180)).put("text",excerpt(text,limit))
                .put("excerpted",text.length>limit).put("type",if(note.checklist) "list" else "note")
                .put("tags",JSONArray(note.tags)).put("image_names",JSONArray(note.photos.take(if(id==targetId) 8 else 2).map { it.name.take(80) }))
        })).toString()
    }

    /** Revalidate all members after inference. Manual edits, deletion and open drafts cannot become collateral updates. */
    fun themes(suggestions: NoteSuggestions, live: List<Note>, canAdd: (Note)->Boolean): List<SharedTheme> {
        val requested=suggestions.tags+suggestions.newTags
        return suggestions.evidence.groupBy { it.tag.lowercase(Locale.ROOT) }.mapNotNull { (_,proofs) ->
            val name=requested.firstOrNull { it.equals(proofs.first().tag,true) } ?: return@mapNotNull null
            if(name in suggestions.newTags && name.split(Regex("\\s+")).size>3) return@mapNotNull null
            val ids=proofs.flatMap { it.noteIds }.toSet()
            if(targetId !in ids) return@mapNotNull null
            val members=ids.mapNotNull member@ { id ->
                val before=byId[id] ?: return@member null
                val current=live.firstOrNull { it.id==before.id } ?: return@member null
                if(current.revision!=before.revision || current.tags!=before.tags || current.autoTagEmpty!=before.autoTagEmpty ||
                    (current.alwaysContext && current.id != target.id) ||
                    current.promptTemplate!=null || current.effectiveKind()!="plain" || !current.hasContent) return@member null
                current.takeIf { canAdd(it) || it.tags.any { tag -> tag.equals(name,true) } }
            }.distinctBy { it.id }
            if(members.size<2 || members.none { it.id==target.id }) null else SharedTheme(name,members)
        }
    }
}

internal fun tagBatch(target: Note, candidates: List<Note>): TagBatch {
    fun words(note: Note)=Regex("[\\p{L}\\p{N}]{3,}").findAll(note.title+" "+note.body+" "+note.items.joinToString(" ") { it.text })
        .map { it.value.lowercase(Locale.ROOT) }.filterNot { it in setOf("the","and","with","this","that","for","och","att","som","det","den","ska") }.toSet()
    val vocabulary=words(target)
    // Reference notes already appear in the system prompt and cannot supply evidence.
    val peers=candidates.distinctBy { it.id }.filter {
        it.id != target.id && !it.alwaysContext && it.hasContent && it.promptTemplate == null && it.effectiveKind() == "plain"
    }
        .sortedWith(compareByDescending<Note> { words(it).count { word -> word in vocabulary } }.thenByDescending { it.updated }).take(23)
    return TagBatch(target,listOf(target)+peers)
}
