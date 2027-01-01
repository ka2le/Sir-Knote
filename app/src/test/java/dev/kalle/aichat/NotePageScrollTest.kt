package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class NotePageScrollTest {
    @Test fun keyboardOffsetSurvivesDismissalUntilOrdinaryReopen() {
        val edit = NotePageScroll()
        edit.movedTo(12, typing = true)
        edit.movedTo(98, typing = true)
        edit.movedTo(98, typing = false)
        val read = NotePageScroll(requireNotNull(edit.save(98)))
        assertTrue(read.canReveal(98, header = 160, body = 54, available = 380))
        assertTrue(read.canReveal(98, header = 160, body = 216, available = 380))
        assertNull(read.save(98))
    }

    @Test fun manualAndUnattributedPositionsSurviveLaterTyping() {
        val manual = NotePageScroll()
        manual.movedTo(60, typing = true)
        manual.keepPosition()
        manual.movedTo(98, typing = true)
        assertNull(manual.save(98))
        val unknown = NotePageScroll()
        unknown.movedTo(35, typing = false)
        unknown.movedTo(98, typing = true)
        assertNull(unknown.save(98))
        assertFalse(NotePageScroll().canReveal(98, 160, 54, 380))
    }

    @Test fun verifyBothThePositionAndActualFitIncludingLargerType() {
        val edit = NotePageScroll()
        edit.movedTo(98, typing = true)
        assertNull(edit.save(99))
        val read = NotePageScroll(requireNotNull(edit.save(98)))
        assertTrue(read.canReveal(98, 200, 320, 520))
        assertFalse(read.canReveal(98, 200, 321, 520))
        assertFalse(read.canReveal(98, 200, 900, 520))
        assertFalse(read.canReveal(98, 0, 100, 520))
        assertFalse(read.canReveal(99, 200, 100, 520))
        read.keepPosition()
        assertFalse(read.canReveal(98, 200, 100, 520))
    }
}
