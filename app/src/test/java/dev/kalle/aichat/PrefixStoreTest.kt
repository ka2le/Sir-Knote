package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PrefixStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun restoredOnlyForMatchingModelPromptAndOperation() {
        var builds = 0
        var backend = ""
        val a = intArrayOf(2, 105, 600)
        val b = intArrayOf(2, 105, 601)
        fun store(id: String = "runtime/abi/model") = PrefixStore(folder.root, id) { 0L }
        fun read(cache: PrefixStore, ids: IntArray = a, slot: String = "SORT"): Int =
            cache.get(slot, ids, 4, { backend = it }) { byteArrayOf((++builds).toByte(), 2, 3, 4) }.first().toInt()
        val first = store()
        assertEquals(1, read(first))
        assertEquals("built", backend)
        assertEquals(1, read(first))
        assertEquals("RAM", backend)
        assertFalse(File(folder.root, "SORT").exists())
        first.close()
        assertEquals(1, read(store()))
        assertEquals("disk", backend)
        val next = store()
        assertEquals(2, read(next, slot = "TAGS"))
        assertEquals(1, read(store()))
        assertEquals(3, read(next, b))
        next.close()
        assertEquals(4, read(store("runtime/abi/different"), b))
        assertEquals(2, folder.root.listFiles()!!.size)
    }

    @Test fun idleEvictionWritesOnlyDirtySnapshotsAndReloadsOnDemand() {
        var now = 0L
        val store = PrefixStore(folder.root, "model") { now }
        val target = File(folder.root, "SORT")
        val sources = mutableListOf<String>()
        fun read(id: Int) = store.get("SORT", intArrayOf(id), 1, { sources.add(it) }) { byteArrayOf(id.toByte()) }
        read(1)
        read(2)
        now += PROMPT_IDLE_MS - 1
        read(2)
        now += 1
        store.idleCache.prune()
        assertFalse(target.exists())
        now += PROMPT_IDLE_MS
        store.idleCache.prune()
        assertEquals(65L, target.length())
        assertEquals(2, read(2).single().toInt())
        read(2)
        assertEquals(listOf("built", "built", "RAM", "disk", "RAM"), sources)
        // A clean eviction must not recreate a removed file.
        assertTrue(target.delete())
        store.close()
        assertFalse(target.exists())
    }

    @Test fun disablingDiscardsPendingEntriesAndCancelledReplacementPreservesThem() {
        val cache = PrefixStore(folder.root, "model") { 0L }
        cache.get("REPAIR", intArrayOf(1), 1, {}) { byteArrayOf(1) }
        assertThrows(IllegalStateException::class.java) {
            cache.get("REPAIR", intArrayOf(2), 1, {}) { error("cancelled") }
        }
        cache.get("REPAIR", intArrayOf(1), 1, { assertEquals("RAM", it) }) { error("lost entry") }
        cache.close(discard = true)
        cache.close()
        assertFalse(File(folder.root, "REPAIR").exists())
    }

    @Test fun badSnapshotsAreReplacedAndWriteFailureStillAllowsReuse() {
        var calls = 0
        fun read(store: PrefixStore = PrefixStore(folder.root, "model") { 0L }, close: Boolean = true) {
            store.get("TAGS", intArrayOf(7), 12, {}) { calls++; ByteArray(12) }
            if (close) store.close()
        }
        read()
        val file = File(folder.root, "TAGS")
        file.writeBytes(file.readBytes().also { it[it.lastIndex] = 17 })
        read()
        file.writeBytes(file.readBytes().copyOf(67))
        read()
        file.appendBytes(byteArrayOf(2))
        read()
        read()
        assertEquals(4, calls)
        val unavailable = PrefixStore(folder.newFile(), "model") { 0L }
        read(unavailable, close = false)
        read(unavailable)
        assertEquals(5, calls)
    }

    @Test fun willysBundlesRemainSelectableAndDraftersStayHidden() {
        assertFalse(isModelCompanion("willys-v2-trained-mtp.litertlm"))
        assertFalse(isModelCompanion("willys-v2-stock-mtp.litertlm"))
        assertTrue(isModelCompanion("mtp-gemma-4-E4B-it-Q8_0.gguf"))
    }

    @Test fun gemma4NotesAssistantKeepsTheCompactShoppingContract() {
        for (size in listOf("E2B", "E4B")) {
            val name = "notes-assistant-gemma-4-$size-finetune.litertlm"
            assertTrue(usesCompactShopping(name))
            assertFalse(isModelCompanion(name))
            assertFalse(usesCompactShopping("gemma-4-$size-it.litertlm"))
            assertFalse(usesCompactShopping(name + ".bak"))
        }
        assertTrue(usesCompactShopping("willys-v2-trained-mtp.litertlm"))
    }
}
