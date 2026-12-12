package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class AppLanguageTest {
    @Test fun defaultsToEnglishAndSubstitutesOpaqueArgumentsOnlyOnce() {
        assertEquals(Locale.ENGLISH, AppLanguage.locale)
        assertEquals("Settings", "Settings".ui())
        assertEquals("Link @2 with Åsa", ui("Link @1 with @2", "@2", "Åsa"))
        assertEquals("Meddelande", swedishLabels["Message"])
        assertEquals("Inställningar", swedishLabels["Settings"])
    }

    @Test fun translatedTemplatesKeepAllArgumentsAndNoBlankLabels() {
        val slot = Regex("@[1-9]")
        fun slots(text: String) = slot.findAll(text).map { it.value }.sorted().toList()
        swedishLabels.forEach { (key, value) ->
            assertTrue(key, value.isNotBlank())
            assertEquals(key, slots(key), slots(value))
        }
    }

    @Test fun allWorkspaceAndRepairLabelsAreTranslated() {
        val labels = WorkspaceTab.entries.map { it.label } + NoteRepair.entries.map { it.label } +
            NoteSort.entries.map { it.label } + NoteType.entries.map { it.label } +
            Experiment.entries.flatMap { listOf(it.title, it.description, it.runLabel, it.inputLabel) } +
            PromptTemplate.entries.map { it.title } + listTypeTags.values.map { it.name }
        assertEquals(emptyList<String>(), labels.filterNot(swedishLabels::containsKey))
    }
}
