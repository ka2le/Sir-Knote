package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class ChecklistEditorsTest {
    @Test fun rapidNextKeepsTheEditorAndRoutesFurtherInputBeforeRedraw() {
        val editors = ChecklistEditors()
        val before = editors.snapshot()
        editors.advance("a", "b")
        val afterFirst = editors.snapshot()
        assertEquals("b", editors.row("a"))
        editors.advance("a", "c")
        assertEquals("c", editors.row("a"))
        assertEquals("a", editors.row("b"))
        assertEquals("b", editors.row("c"))
        assertTrue(before.isEmpty())
        assertEquals("a", afterFirst["b"])
        assertEquals("a", editors.snapshot()["c"])
    }

    @Test fun splittingAnEarlierRowKeepsDragAndEditTargetsDistinct() {
        val editors = ChecklistEditors()
        editors.advance("a", "b")
        editors.advance("a", "c")
        val earlierSlot = editors.snapshot().getValue("b")
        editors.advance(earlierSlot, "d")
        val slots = editors.snapshot()
        assertEquals(earlierSlot, slots["d"])
        val order = listOf("c", "a", "d", "b", "untouched")
        val keys = order.map { slots[it] ?: it }
        assertEquals(order.size, keys.distinct().size)
        assertEquals(order, keys.map(editors::row))
        assertEquals(order.dropLast(2), keys.dropLast(2).map(editors::row))
    }
}
