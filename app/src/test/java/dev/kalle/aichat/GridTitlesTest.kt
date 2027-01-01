package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class GridTitlesTest {
    private val saturday = "Lantern festival · Riverside access — Saturday"
    private val sunday = "Lantern festival · Riverside access — Sunday"
    private val quay = "Lantern festival · South quay — Saturday"

    // Deterministic clipping in place of the grid's font and width dependent measurement.
    private fun titles(vararg names: String, query: String = "", limit: Int = 24) =
        GridTitles(names.map { Note(title = it, checklist = false) }, query) { if (it.length <= limit) it else it.take(limit - 1) + "…" }

    @Test fun daysDisambiguateTwoOtherwiseIdenticalCardsOnlyWhileTheyCollide() {
        val cards = titles(saturday, sunday, quay, "Tins", "Tins")
        for (name in listOf(saturday, sunday)) {
            val label = requireNotNull(cards[name])
            assertTrue(label.contains("Riverside"))
            assertTrue(label.endsWith(name.substringAfterLast(" ")))
            assertTrue(label.length <= 24)
        }
        assertNull(cards[quay])
        assertNull(cards["Tins"])
        assertNull(titles(saturday, sunday, limit = 60)[saturday])
        assertNull(titles(saturday, saturday)[saturday])
        assertNull(titles(saturday)[saturday])
    }

    @Test fun croppedSearchHeadingsRetainBothThePlaceAndTheExactMatch() {
        val result = titles(saturday, saturday, quay, "Saturday", query = " saturday ", limit = 20)
        for ((full, destination) in listOf(saturday to "Riverside", quay to "South quay")) {
            val shown = requireNotNull(result[full])
            assertTrue(shown, shown.contains(destination))
            assertTrue(shown, shown.contains("Saturday"))
            assertTrue(shown, shown.count { it == '…' } <= 1)
            assertTrue(shown.length <= 20)
        }
        assertNull(result["Saturday"])
        assertNull(titles(saturday, saturday, query = "Saturday")[saturday])
        assertNull(titles(saturday, query = "Saturday")[saturday])
    }

    @Test fun aPartialQueryKeepsTheWholeDayWhenItFitsAlongsideThePlace() {
        for (query in listOf("Satu", "turday")) {
            val cards = titles(saturday, quay, query = query, limit = 20)
            assertTrue(cards[saturday]!!.contains("Riverside"))
            assertTrue(cards[saturday]!!.contains("Saturday"))
            assertTrue(cards[quay]!!.contains("South quay"))
            assertTrue(cards[quay]!!.contains("Saturday"))
        }
        val narrow = titles(saturday, quay, query = "Satu", limit = 15)
        assertTrue(narrow[saturday]!!.contains("Riverside"))
        assertTrue(narrow[saturday]!!.contains("Satu"))
    }

    @Test fun clearHeadingsAndOffscreenAlternativesDoNotNeedExtraFitting() {
        val measured = mutableListOf<String>()
        val cards = GridTitles(listOf(saturday, sunday, "Kit").map { Note(title = it, checklist = false) }, "") {
            measured += it
            if (it.length <= 25) it else it.take(24) + "…"
        }
        assertNull(cards["Kit"])
        assertTrue(measured.isEmpty())
        assertNotNull(cards[saturday])
        assertFalse(measured.any { it != sunday && it.endsWith("Sunday") })
        val count = measured.size
        assertNotNull(cards[saturday])
        assertEquals(count, measured.size)
    }

    @Test fun searchAtTheStartSurvivesTruncationAndUnrelatedTitlesAreLeftAlone() {
        val cards = titles(saturday, sunday, "Lantern festival", query = "Lantern", limit = 22)
        assertTrue(cards[saturday]!!.contains("Lantern"))
        assertTrue(cards[saturday]!!.contains("Saturday"))
        assertTrue(cards[sunday]!!.contains("Sunday"))
        assertNull(cards["Lantern festival"])
    }

    @Test fun aLongSingleWordKeepsItsDistinctiveEndingAndWholeCodePoints() {
        val a = "LedgerReferenceWithNoSpaces🔷003"
        val b = "LedgerReferenceWithNoSpaces🔷004"
        val cards = titles(a, b, limit = 12)
        assertTrue(cards[a]!!.endsWith("🔷003"))
        assertTrue(cards[b]!!.endsWith("🔷004"))
        assertNull(cards[""])
    }
}
