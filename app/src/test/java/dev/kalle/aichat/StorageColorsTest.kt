package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class StorageColorsTest {
    private val reference = suppliedLists().single { it.listKind == "storage" }

    @Test fun defaultsFollowTheSuppliedListOrItsImportedTitleOnly() {
        val color = reference.storageThemeColor("Skor")
        assertNotNull(color)
        assertEquals(color, reference.copy(title = "Renamed").storageThemeColor("Skor"))
        val imported = reference.copy(id = "import", title = "  example  storage boxes ")
        assertEquals(color, imported.storageThemeColor("Skor"))
        assertNull(imported.copy(title = "Example storage crates").storageThemeColor("Skor"))
        assertNull(reference.copy(listKind = "plain").storageThemeColor("Skor"))
        assertNull(reference.copy(checklist = false).storageThemeColor("Skor"))
    }

    @Test fun eachBoxTypeHasItsOwnSectionSwatchIncludingTheFallback() {
        val themes = storageThemes.map { it.name } + "Övrigt"
        val colors = themes.map { reference.storageThemeColor(it) }
        assertEquals(themes.size, colors.distinct().size)
        assertTrue(colors.all { color -> noteColors.any { it.value == color } })
        assertEquals(reference.storageThemeColor("Övrigt"), reference.storageThemeColor(null))
    }

    @Test fun duplicateBoxNumbersCanHaveDifferentColorsAndChristmasBoxesMatch() {
        fun colors(number: String) = reference.items.filter { storageBox(it.text)?.label == number }
            .map { reference.storageThemeColor(theme(it.text, "storage")) }
        assertEquals(2, colors("7").distinct().size)
        assertEquals(colors("58").single(), colors("66").single())
    }
}
