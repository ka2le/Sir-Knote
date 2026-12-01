package dev.kalle.aichat

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FollowUpTest {
    private val turns = listOf(Turn(9, "How can we improve this app?", "Try a compact toolbar.", "complete", "Local", null))
    @Test fun followUpPromptAndInputUseOnlyTheConversation() {
        val templates = PromptTemplate.entries.associateWith { it.system } + mapOf(
            PromptTemplate.SHARED to "SHARED SECRET {{context}}", PromptTemplate.CHAT to "CHAT SECRET {{shared}}")
        val system = assembleSystemPrompt(PromptMode.FOLLOW_UP, templates,
            listOf(Note(checklist = false, body = "NOTE SECRET", alwaysContext = true)))
        assertEquals(PromptTemplate.FOLLOW_UP.system, system)
        assertFalse(system.contains("SECRET"))
        val messages = JSONObject(followUpContext(turns)).getJSONArray("conversation")
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertEquals(turns.single().question, messages.getJSONObject(0).getString("content"))
        assertEquals(1, messages.length())
        assertEquals(turns.single().answer, JSONObject(followUpInput(turns)).getString("latest_assistant_reply"))
        assertEquals(followUpSystem(system, turns), followUpSystem(system, turns.map { it.copy(answer = "Still typing") }))
    }


}
