package dev.kalle.aichat

internal data class ChatReply(val answer: String, val thinking: String, val thinkingOpen: Boolean)

/** Only leading model thinking blocks are special; quoted tags in an answer stay literal. */
internal fun chatReply(source: String): ChatReply {
    var rest = source
    val thoughts = mutableListOf<String>()
    while (true) {
        val start = rest.trimStart()
        val tag = listOf("think", "thinking").firstOrNull { start.startsWith("<$it>", ignoreCase = true) }
        if (tag == null) {
            // A stream can split an opening delimiter across several callbacks.
            val partial = start.isNotEmpty() && listOf("<think>", "<thinking>").any { it.startsWith(start, ignoreCase = true) }
            return ChatReply(if (partial) "" else rest, thoughts.filter(String::isNotBlank).joinToString("\n\n"), partial)
        }
        val body = start.substring(tag.length + 2)
        val end = body.indexOf("</$tag>", ignoreCase = true)
        if (end < 0) {
            val close = "</$tag>"
            val suffix = (1 until close.length).lastOrNull { body.endsWith(close.take(it), ignoreCase = true) } ?: 0
            thoughts.add(body.dropLast(suffix).trim())
            return ChatReply("", thoughts.filter(String::isNotBlank).joinToString("\n\n"), true)
        }
        thoughts.add(body.substring(0, end).trim())
        rest = body.substring(end + tag.length + 3).trimStart()
    }
}

internal fun combinedThinking(summary: String, tagged: String): String =
    listOf(summary, tagged).filter(String::isNotBlank).joinToString("\n\n")

/** Replacements commit only on success. New turns retain partial output on interruption. */
internal suspend fun saveChatReply(
    original: Turn?, outcome: String, answer: String, stop: StopRequest, save: suspend () -> Unit,
): Turn? {
    if (original != null && (outcome != "complete" || answer.isBlank() || stop.stopped)) return null
    save()
    return original
}
