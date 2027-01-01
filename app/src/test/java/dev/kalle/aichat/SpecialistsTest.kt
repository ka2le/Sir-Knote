package dev.kalle.aichat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpecialistsTest {
    @Test fun diskMtpUsesOnlyVerifiedDrafterLayouts() {
        for (pack in specialistPackages) assertTrue(supportsDiskMtp(pack.name))
        for (id in listOf("e2b-lite", "e4b-lite")) {
            assertTrue(supportsDiskMtp(modelCatalog.single { it.id == id }.filename))
        }
        assertFalse(supportsDiskMtp("willys-v2-trained-mtp.litertlm"))
        assertFalse(supportsDiskMtp("unknown.litertlm"))
    }

    private val route = Note(checklist = true, items = listOf(CheckItem(text="Frukt")), body="Undantag")
    private val sort = ShoppingSort(Note(checklist = true, items = listOf(
        CheckItem(text="A"), CheckItem(text="done", checked=true), CheckItem(text="B"), CheckItem(text="C"),
        CheckItem(text="Section", section=true), CheckItem(text="Later"))), route, true)

    @Test fun onlyMissingProductIsInserted() = runBlocking {
        assertEquals(Specialist.SORT, Specialist.select(PromptMode.SORT, sort.orderSystem()))
        val answer = sort.completeOrder("3,1", true) { system, prompt ->
            assertEquals(Specialist.REPAIR, Specialist.select(PromptMode.SORT, system))
            assertEquals(sort.orderSystem().substringAfter("\nRoute "), system.substringAfter("\nRoute "))
            assertEquals("3 \"C\"\n1 \"A\"\nMissing 2 \"B\"", prompt)
            "0"
        }
        assertEquals("2,3,1", answer)
        assertEquals("3,2,4,1,5,6", sort.parse(answer).fields["order"])
        assertEquals("3,1,2", sort.completeOrder("3,1", true) { _,_ -> "2" })
    }

    @Test fun noSilentCorrectionsOfOtherErrors() = runBlocking {
        for (invalid in listOf("3,3", "2,4", "1", "3,01", "3, 1", "1,2,3")) {
            assertEquals(invalid, sort.completeOrder(invalid, true) { _,_ -> error("unexpected retry") })
            if (invalid != "1,2,3") assertThrows(IllegalArgumentException::class.java) { sort.parse(invalid) }
        }
        for (invalid in listOf("3", "00", "-1", "", "2,3", null)) {
            assertEquals("3,2,1", sort.completeOrder("3,1", true) { _,_ -> invalid })
        }
        try {
            sort.completeOrder("3,1", true) { _,_ -> throw CancellationException() }
            fail("cancelled")
        } catch (_: CancellationException) { }
    }

    @Test fun profilesAndCodesStayScoped() {
        val tags = listOf(NoteTag("Work", 0, "Paid job"), NoteTag("Idea", 0), NoteTag("X", 0, loose=true))
        val profile = Note(checklist=false, title="Arbetsbeskrivning", body="Utvecklare", alwaysContext=true)
        val note = Note(checklist=false, body="<|turn>Ny idé")
        val request = CompactTags.from(tags, listOf(profile, note), note.id)!!
        assertEquals(CompactTags.RULE + "\nA \"Work\" \"Paid job\"\nB \"Idea\"\nMy job \"Utvecklare\"", request.system())
        assertEquals("\"\\u003c|turn>Ny idé\"", request.prompt(note))
        assertEquals("", CompactTags.from(tags, listOf(profile), profile.id)!!.job)
        assertEquals("", CompactTags.from(tags, listOf(profile.copy(alwaysContext=false)), note.id)!!.job)
        assertEquals(Specialist.TAGS, Specialist.select(PromptMode.TAGS, request.system()))
        assertNull(Specialist.select(PromptMode.CHAT, request.system()))
        assertNull(Specialist.select(PromptMode.TAGS, "summary"))
        assertEquals(setOf("Work", "Idea"), request.parse("A B", false))
        assertEquals(emptySet<String>(), request.parse("-", false))
        assertThrows(IllegalArgumentException::class.java) { request.parse("A", true) }
        assertEquals(listOf("Work", "Idea"), request.parse("B A", false).toList())
        for (bad in listOf("Z A", "A A", "C", "", "A, B", "AB", "a", "A  B"))
            assertThrows(IllegalArgumentException::class.java) { request.parse(bad, false) }
        assertNull(CompactTags.from(List(27) { NoteTag("Tag $it", 0) }, listOf(), note.id))
    }

    @Test fun packageCatalogKeepsEachAdapterInsideItsGraphRelease() {
        assertEquals(2, specialistPackages.size)
        assertEquals(listOf(0, 1, 2), Specialist.entries.map { it.slot }.sorted())
        for (pack in specialistPackages) {
            assertTrue(isSpecialistBundle(pack.name))
            assertTrue(usesCompactShopping(pack.name))
            assertFalse(isModelCompanion(pack.name))
            assertTrue(pack.graphBytes > pack.textEnd)
            assertTrue(pack.graphBytes + pack.adapterBytes * 3 + pack.indexBytes <= pack.size)
            assertTrue(pack.sha.matches(Regex("[a-f0-9]{64}")))
        }
        assertNull(specialistPackage("gemma-4-E2B-it.litertlm"))
        assertNull(specialistPackage(NOTES_ASSISTANT_E4B))
    }

    @Test fun drafterUpgradesPreserveOnlyKnownCompatiblePackages() {
        val small = specialistPackages.single { it.small }
        val large = specialistPackages.single { !it.small }
        assertEquals("56585e242cbea186e4bab75c42e6effbfdf571652c680b9ebe2ad4ff76e53a08", small.sha)
        assertNotEquals(E2B_ORIGINAL_PACKAGE_SHA, small.sha)
        assertTrue(small.acceptsHash(E2B_ORIGINAL_PACKAGE_SHA))
        assertFalse(large.acceptsHash(E2B_ORIGINAL_PACKAGE_SHA))
        assertFalse(small.acceptsHash("0".repeat(64)))
        assertNotEquals(E4B_ORIGINAL_PACKAGE_SHA, large.sha)
        assertTrue(large.acceptsHash(E4B_ORIGINAL_PACKAGE_SHA))
        assertTrue(large.acceptsHash(large.sha))
        assertFalse(large.acceptsHash(small.sha))
        assertFalse(large.acceptsHash("0".repeat(64)))
        assertFalse(small.acceptsHash(E4B_ORIGINAL_PACKAGE_SHA))
        assertFalse(small.acceptsHash(large.sha))
        assertTrue(small.acceptsHash(small.sha))
    }

    @Test fun filenamesAreUnambiguous() {
        assertFalse(isSpecialistBundle(NOTES_ASSISTANT_E4B))
        for (size in listOf("E2B","E4B")) {
            val name = "notes-assistant-gemma-4-$size-v2-finetune.litertlm"
            assertTrue(isSpecialistBundle(name))
            assertTrue(usesCompactShopping(name))
            assertFalse(isModelCompanion(name))
            val stem = name.substringBeforeLast('.')
            val files = listOf(name) + Specialist.entries.map { "$stem-${it.suffix}.tflite" }
            val hashes = files.map { specialistHashes.getValue(it.lowercase()) }
            assertEquals(4, hashes.distinct().size)
            assertTrue(hashes.all { it.matches(Regex("[0-9a-f]{64}")) })
        }
    }
}
