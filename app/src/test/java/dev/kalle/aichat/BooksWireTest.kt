package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class BooksWireTest {
    private val a = BooksWire.Row("a", "Piranesi")
    private val b = BooksWire.Row("b", "Earthsea")
    @Test fun concurrentTextAndCheckEditsPreserveEachOther() {
        val current = listOf(a.copy(checked = true), b)
        assertEquals(listOf(a.copy(text = "Piranesi, Susanna Clarke", checked = true), b),
            BooksWire.merge(current, listOf(a,b), listOf(a.copy(text = "Piranesi, Susanna Clarke"),b)))
    }
    @Test fun simultaneousAdditionsAndDuplicateTitlesRemainIndependent() {
        val other = a.copy(id="other")
        assertEquals(listOf(a,b,other), BooksWire.merge(listOf(a,other), listOf(a), listOf(a,b)))
    }
    @Test fun staleEditsDoNotReviveDeletedOccurrences() {
        assertEquals(listOf(b), BooksWire.merge(listOf(b), listOf(a,b), listOf(a.copy(text="Changed"),b)))
    }
    @Test fun reorderRetainsAnExternallyAddedOccurrence() {
        val extra=BooksWire.Row("x","Extra")
        assertEquals(listOf(b,extra,a), BooksWire.merge(listOf(a,extra,b), listOf(a,b), listOf(b,a)))
    }
    @Test fun removalTargetsTheIdRatherThanTheTitle() {
        val duplicate=a.copy(id="copy")
        assertEquals(listOf(duplicate), BooksWire.merge(listOf(a,duplicate), listOf(a,duplicate), listOf(duplicate)))
    }
    @Test fun repeatedAdditionDoesNotResetNewerItemState() {
        assertEquals(listOf(a.copy(checked=true)), BooksWire.merge(listOf(a.copy(checked=true)), emptyList(), listOf(a)))
    }
    @Test fun codecPreservesUnicodeChecksAndIds() {
        val rows=listOf(a.copy(text="Ä, 夜 📚", checked=true), b)
        assertEquals(rows,BooksWire.decode(BooksWire.encode(rows)))
    }
    @Test(expected=IllegalArgumentException::class) fun duplicateIdsAreRejected() {
        BooksWire.decode(BooksWire.encode(listOf(a,a)))
    }
}
