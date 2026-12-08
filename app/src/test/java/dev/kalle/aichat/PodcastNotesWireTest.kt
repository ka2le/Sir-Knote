package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class PodcastNotesWireTest {
    private val a = PodcastNotesWire.Entry("a", "First thought", PodcastNotesWire.Position("episode-1", "An episode", 92_345, 12, 2, 100))
    @Test fun positionsAndNumbersRoundTripWithSavedNotes() {
        assertEquals(listOf(a), PodcastNotesWire.decode(PodcastNotesWire.encode(listOf(a))))
        val note = Note(checklist = true, title = "Podcast", listKind = PodcastNotesWire.KIND, podcastId = "show")
            .withPodcastEntries(listOf(a))
        val restored = decodeNote(note.id, note.encode())
        assertEquals(note, restored)
        assertEquals("S2 · Ep. 12 · 1:32", restored.items.single().podcastPosition!!.label)
        assertTrue(restored.playgroundText().contains("1:32"))
    }
    @Test fun textEditsKeepAnchorsAndOtherEpisodes() {
        val b = a.copy(id = "b", position = a.position.copy(episodeId = "episode-2", published = 200))
        val edited = a.copy(text = "Edited", position = a.position.copy(positionMs = 0))
        val merged = PodcastNotesWire.merge(listOf(a, b), listOf(a), listOf(edited))
        assertEquals(listOf(a.copy(text = "Edited"), b), merged)
    }
    @Test fun deletionWinsAgainstStaleTypingAndRetriesAreIdempotent() {
        assertTrue(PodcastNotesWire.merge(emptyList(), listOf(a), listOf(a.copy(text = "Stale"))).isEmpty())
        assertEquals(listOf(a), PodcastNotesWire.merge(listOf(a), emptyList(), listOf(a)))
    }
    @Test fun chronologicalEpisodesThenTimestampOrder() {
        val earlier = a.copy(id = "earlier", position = a.position.copy(positionMs = 30_000))
        val laterEpisode = a.copy(id = "next", position = a.position.copy(episodeId = "next", positionMs = 0, published = 200))
        assertEquals(listOf(earlier, a, laterEpisode), PodcastNotesWire.merge(emptyList(), emptyList(), listOf(laterEpisode, a, earlier)))
    }
    @Test fun unnumberedEpisodesUseTheirRealTitle() {
        assertEquals("An episode · 1:32", a.position.copy(episodeNumber = null).label)
    }
    @Test(expected = IllegalArgumentException::class) fun rejectNegativeTimestamps() {
        PodcastNotesWire.position(a.position.json().put("positionMs", -1))
    }
    @Test(expected = IllegalArgumentException::class) fun rejectDuplicateCommentIdentities() {
        PodcastNotesWire.decode(PodcastNotesWire.encode(listOf(a, a)))
    }
}
