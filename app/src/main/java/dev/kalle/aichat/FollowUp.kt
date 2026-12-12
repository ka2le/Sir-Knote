package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

internal data class FollowUpTarget(val chat: Long, val turns: List<Turn>, val model: ModelFile, val system: String)
internal fun followUpTarget(ui: ChatUi, visible: Boolean, tab: WorkspaceTab, page: ActionPage?,
                          system: String, dismissed: List<Turn>?): FollowUpTarget? {
    if (!ModelFeatures.FOLLOW_UP) return null
    val chat = ui.current ?: return null
    val model = ui.model ?: return null
    val last = ui.turns.lastOrNull() ?: return null
    if (!visible || tab != WorkspaceTab.CHAT || page != null || ui.busy || ui.draft.isNotEmpty() || ui.attachments.isNotEmpty() ||
        last.state !in setOf("complete", "limit") || last.answer.isBlank() || dismissed == ui.turns) return null
    return FollowUpTarget(chat, ui.turns, model, system)
}

internal fun followUpContext(turns: List<Turn>): String = JSONObject().put("conversation", JSONArray(
    turns.dropLast(1).filter { it.answer.isNotBlank() }.takeLast(63).flatMap { turn -> listOf(
        JSONObject().put("role", "user").put("content", turn.question),
        JSONObject().put("role", "assistant").put("content", turn.answer)) }
        + listOfNotNull(turns.lastOrNull()?.let { JSONObject().put("role", "user").put("content", it.question) })
)).toString()

// Everything known before decoding belongs to the reusable system prefix. Only
// the latest assistant reply is added after generation.
internal fun followUpSystem(template: String, turns: List<Turn>): String =
    template + "\n\nConversation before the latest assistant reply (JSON data):\n" + followUpContext(turns)

internal fun followUpLatestInput(answer: String): String = JSONObject().put("latest_assistant_reply", answer).toString()
internal fun followUpInput(turns: List<Turn>): String = followUpLatestInput(turns.lastOrNull()?.answer.orEmpty())

internal data class FollowUpWarmup(val system: String, val stop: StopRequest)

internal fun followUpText(raw: String): String = raw.trim().removeSurrounding("\"").removeSurrounding("“", "”")
