package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class NoteFilesTest {
    private val file = NoteFile("b954673e-080e-41bb-8235-76c0b325db17", "thought.m4a", "audio/mp4", "body", 5, 1200)
    @Test fun privateFilesRoundTripWithPositionAndMime() {
        val note = Note(checklist = false, body = "hello world", files = listOf(file))
        assertEquals(note, decodeNote(note.id, note.encode()))
        assertTrue(note.matches("thought.m4a"))
        assertTrue(Note(checklist = false, files = listOf(file)).hasContent)
    }
    @Test fun insertionsBeforeTheFileMoveItButLeaveFollowingTextIntact() {
        val before = Note(checklist = false, body = "hello world", files = listOf(file))
        val after = before.copy(body = "new hello world").rebaseFiles(before)
        assertEquals(9, after.files.single().offset)
        assertEquals("new hello\nthought.m4a\n world", after.fieldWithFileNames("body"))
    }
    @Test fun listSplitAndBackspaceMergeKeepFileOccurrencesWithTheirText() {
        val row = CheckItem(id = "row", text = "left right")
        val first = file.copy(field = "item:row", offset = 2)
        val last = file.copy(id = "f00aa7f9-1a1e-4e31-b3bc-bbb374fe4487", field = "item:row", offset = 8)
        val note = Note(checklist = true, items = listOf(row), files = listOf(first,last))
        val split = note.splitItem("row", 5,5)!!
        assertEquals("item:row", split.files[0].field)
        assertEquals("item:${split.target}", split.files[1].field)
        assertEquals(3, split.files[1].offset)
        val merge = note.copy(items = split.items, files = split.files).mergeItemUp(split.target)!!
        assertEquals(listOf(first,last), merge.files)
    }
    @Test fun staleFileEditsPreserveAnIndependentClipAndDoNotReviveRemoval() {
        val clip = file.copy(id = "f00aa7f9-1a1e-4e31-b3bc-bbb374fe4487")
        assertEquals(listOf(clip), mergeNoteFiles(listOf(file,clip), listOf(file), emptyList()))
        assertTrue(mergeNoteFiles(emptyList(),listOf(file),listOf(file.copy(offset=2))).isEmpty())
    }
    @Test fun fileNamesCopyAtTheInsertionPointWithoutExposingInternalIds() {
        val note = Note(checklist = false, body = "hello world", files = listOf(file))
        assertTrue(note.playgroundText().contains("hello\nthought.m4a\n world"))
        assertFalse(note.playgroundText().contains(file.id))
    }
    @Test fun safeFileNamesKeepTheExtensionAndCannotEscapeThePrivateFolder() {
        assertEquals("memo.pdf", NoteFileStore.safeFileName("../../memo.pdf"))
        assertEquals("memo.pdf", NoteFileStore.safeFileName("C:\\folder\\memo.pdf"))
        val name = NoteFileStore.safeFileName("界".repeat(200)+".m4a")
        assertTrue(name.endsWith(".m4a")); assertTrue(name.toByteArray().size <= 240)
    }
}
