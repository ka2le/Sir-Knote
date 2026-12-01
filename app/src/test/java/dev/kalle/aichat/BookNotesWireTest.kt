package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class BookNotesWireTest {
    private val passage=BookNotesWire.Passage(2,100,114,"A small thought",7,42.5)
    private val first=BookNotesWire.Entry("a","First thought",passage)
    @Test fun correctedBookPagePreservesConcurrentCommentAndAnchor() {
        val current=first.copy(text="Edited in Sir Knote")
        val corrected=first.copy(passage=passage.copy(bookPage=104,percent=67.5))
        val merged=BookNotesWire.merge(listOf(current),listOf(first),listOf(corrected)).single()
        assertEquals("Edited in Sir Knote",merged.text)
        assertEquals(104,merged.passage!!.pageNumber)
        assertEquals(67.5,merged.passage!!.percent,0.0)
        assertEquals(passage.start,merged.passage!!.start)
        assertEquals(104,BookNotesWire.merge(listOf(merged),listOf(first),listOf(first.copy(text="Later thought"))).single().passage!!.pageNumber)
    }
    @Test fun oldSectionPageIsNotShownAsAWholeBookPage() {
        assertNull(first.passage!!.pageNumber)
        assertEquals(104,BookNotesWire.decode(BookNotesWire.encode(listOf(first.copy(passage=passage.copy(bookPage=104))))).single().passage!!.pageNumber)
    }
    @Test fun keepsPdfPointsAndOrdersByDocumentPosition() {
        val late=first.copy(passage=passage.copy(page=3,pdfPoints=listOf(20,100,50,100)))
        val early=first.copy(id="early",passage=passage.copy(page=2,pdfPoints=listOf(20,40,50,40)))
        assertEquals(listOf(early,late),BookNotesWire.merge(emptyList(),emptyList(),listOf(late,early)))
        assertEquals(listOf(late),BookNotesWire.decode(BookNotesWire.encode(listOf(late))))
    }
    @Test fun keepsQuoteAndPreciseAnchor() {
        assertEquals(listOf(first),BookNotesWire.decode(BookNotesWire.encode(listOf(first))))
    }
    @Test fun concurrentCommentsAndRemoteDeletionSurviveStaleEdits() {
        val other=first.copy(id="b",text="Another idea")
        assertEquals(listOf(other),BookNotesWire.merge(listOf(other),listOf(first),listOf(first.copy(text="stale"))))
        assertEquals(listOf(first.copy(text="Edited"),other),BookNotesWire.merge(listOf(first,other),listOf(first),listOf(first.copy(text="Edited"))))
    }
    @Test fun duplicateDeliveryDoesNotDuplicateComments() {
        assertEquals(listOf(first),BookNotesWire.merge(listOf(first),emptyList(),listOf(first)))
    }
    @Test fun deletingOneOccurrenceKeepsAnIdenticalQuote() {
        val other=first.copy(id="b")
        assertEquals(listOf(other),BookNotesWire.merge(listOf(first,other),listOf(first,other),listOf(other)))
    }
    @Test(expected=IllegalArgumentException::class) fun rejectsInvalidPositions() {
        BookNotesWire.passage(passage.json().put("percent",101))
    }
}
