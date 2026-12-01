package dev.kalle.aichat

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteHeadingTest {
    private fun assertFallback(expected: String, text: String) {
        assertEquals(expected, Note(checklist = false, body = text).heading)
        assertEquals(expected, Note(checklist = true, items = listOf(CheckItem(text = text))).heading)
    }

    @Test fun fallbackUsesAtMostThreeWords() {
        assertFallback("one two three", "one two three four five")
        assertFallback("Milk", "Milk")
    }

    @Test fun fallbackStopsAtWholeWordsWithinFifteenCharacters() {
        assertFallback("Buy groceries", "Buy groceries tomorrow")
        assertFallback("milk and cheese", "milk and cheese tomorrow")
        assertFallback("Buy", "Buy extraordinarily fresh food")
        assertFallback("abcdefghijklmn", "abcdefghijklmn more")
    }

    @Test fun aLongFirstWordIsShortened() {
        assertFallback("abcdefghijklmno", "abcdefghijklmnop rest")
    }

    @Test fun fallbackSkipsBlankContentAndRetainsWordSpacing() {
        assertFallback("one  two three", "  one  two three four  ")
        assertEquals("First line", Note(checklist = false, body = "\n  \n First line\nSecond line").heading)
        assertEquals("First item", Note(checklist = true, items = listOf(
            CheckItem(text = "  "), CheckItem(text = "First item"), CheckItem(text = "Second item"))).heading)
    }

    @Test fun explicitTitlesAndEmptyPlaceholdersArePreserved() {
        val title = "A complete title longer than fifteen characters"
        for (checklist in listOf(false, true)) {
            assertEquals(title, Note(checklist = checklist, title = title, body = "Fallback text").heading)
            assertEquals(if (checklist) "Untitled checklist" else "Untitled note",
                Note(checklist = checklist, title = "  ", body = "\n ", items = listOf(CheckItem(text = " "))).heading)
        }
    }
}
