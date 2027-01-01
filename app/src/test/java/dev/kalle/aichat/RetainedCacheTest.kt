package dev.kalle.aichat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class RetainedCacheTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun maintenanceSleepsWhenEmptyAndResumesAfterExpiryOrClear() = runTest {
        val minute = 60_000L
        val closed = mutableListOf<String>()
        val cache = RetainedCache<String, String>(4, 5 * minute, { currentTime }, { closed += it })
        var ticks = 0
        val job = backgroundScope.launch { cache.maintain { ticks++; cache.prune() } }
        fun minutes(count: Int) { advanceTimeBy(count * minute); runCurrent() }

        minutes(60)
        assertEquals(0, ticks)
        cache.put("a", "first")
        minutes(4)
        assertEquals("first", cache["a"])
        minutes(4)
        assertTrue(closed.isEmpty())
        minutes(1)
        assertEquals(listOf("first"), closed)
        minutes(60)
        assertEquals(9, ticks)

        cache.put("b", "second")
        minutes(1)
        cache.clear()
        minutes(60)
        assertEquals(10, ticks)
        cache.put("c", "third")
        minutes(5)
        assertEquals(listOf("first", "second", "third"), closed)
        assertEquals(15, ticks)
        cache.put("d", "fourth")
        runCurrent()
        job.cancel()
        minutes(6)
        assertEquals(15, ticks)
    }

    @Test fun idleExpiryAndEvictionCloseOnlyDiscardedContexts() {
        var time = 0L
        val closed = mutableListOf<String>()
        val cache = RetainedCache<String, String>(2, 100, { time }, { closed += it })
        cache.put("a", "first"); cache.put("b", "second")
        time = 50
        assertEquals("first", cache["a"])
        cache.put("c", "third")
        assertEquals(listOf("second"), closed)
        time = 100
        assertEquals("first", cache["a"])
        time = 150
        cache.prune()
        assertEquals(listOf("a"), cache.keys())
        assertEquals(listOf("second", "third"), closed)
        cache.clear(); cache.clear()
        assertEquals(listOf("second", "third", "first"), closed)
    }

    @Test fun reopeningAndUndoReuseAPersistedClassification() {
        var saved: String? = null
        var time = 1000L
        fun cache() = SavedSortCache({ saved }, { saved = it }, { time })
        val note = Note(checklist = true, title = "Groceries", items = listOf(CheckItem(text = "Milk")))
        val route = Note(checklist = true, title = "Store", items = listOf(CheckItem(text = "Dairy")))
        fun key(n: Note, system: String = "system", model: String = "model", r: Note = route) =
            sortCacheKey(model, system, ShoppingSort(n, r).prompt(PromptTemplate.SORT_REQUEST.system), n.items.map { it.section })
        val originalKey = key(note)
        cache().put(originalKey, "{\"item_1\":\"Dairy\"}")
        val reopened = cache()
        val undone = note.copy(revision = 20, taggedRevision = 19, updated = 12345)
        val answer = reopened.get(key(undone))!!
        assertTrue(ShoppingSort(undone, route).parse(answer).fields.isEmpty())
        assertNull(reopened.get(key(note.copy(items = listOf(CheckItem(text = "Bread"))))))
        assertNull(reopened.get(key(note, system = "new context or prompt")))
        assertNull(reopened.get(key(note, model = "other model or MTP setting")))
        assertNull(reopened.get(key(note, r = route.copy(body = "Changed route"))))
        assertNull(reopened.get(key(note.copy(items = note.items.map { it.copy(section = true) }))))
        time += 7 * 24 * 60 * 60 * 1000L
        assertNull(cache().get(originalKey))
    }

    @Test fun savedResultsAreBoundedAndCorruptDataIsIgnored() {
        var saved: String? = "invalid json"
        val cache = SavedSortCache({ saved }, { saved = it }, { 123L })
        assertNull(cache.get("unknown"))
        repeat(33) { cache.put("key$it", "answer$it") }
        val restored = SavedSortCache({ saved }, { saved = it }, { 123L })
        assertNull(restored.get("key0"))
        assertEquals("answer32", restored.get("key32"))
    }

    @Test fun appliedSortReindexesCachedMatchesByStableRowIdentity() {
        val milk = CheckItem(text = "Milk")
        val apples = CheckItem(text = "Apples")
        val duplicate = CheckItem(text = "Milk")
        val checked = CheckItem(text = "Bread", checked = true)
        val note = Note(checklist = true, items = listOf(milk, apples, duplicate, checked))
        val route = Note(checklist = true, items = listOf(CheckItem(text = "Fruit"), CheckItem(text = "Dairy")))
        val sort = ShoppingSort(note, route)
        val answer = """{"item_1":"Dairy","item_2":"Fruit","item_3":"Dairy"}"""
        val ordered = note.copy(items = listOf(apples, milk, duplicate, checked))
        val rebased = sort.rebase(answer, ordered)
        assertEquals("Fruit", JSONObject(rebased).getString("item_1"))
        assertEquals("Dairy", JSONObject(rebased).getString("item_2"))
        assertEquals("Dairy", JSONObject(rebased).getString("item_3"))
        assertFalse(JSONObject(rebased).has("item_4"))
        assertTrue(ShoppingSort(ordered, route).parse(rebased).fields.isEmpty())
        var saved: String? = null
        val key = sortCacheKey("model", "system", ShoppingSort(ordered, route).prompt(PromptTemplate.SORT_REQUEST.system), ordered.items.map { it.section })
        SavedSortCache({ saved }, { saved = it }).put(key, rebased)
        val restored = SavedSortCache({ saved }, { saved = it }).get(key)!!
        assertTrue(ShoppingSort(ordered, route).parse(restored).fields.isEmpty())
        assertEquals("{}", sort.rebase("{}", ordered))
        assertEquals("", sort.rebase("", ordered))
    }

    @Test fun pageInstructionsExtendExactlyTheCachedDocumentAndStayValidJson() {
        val doc = Note(checklist = false, body = "Cedar is the codename.\n".repeat(100), title = "Project \"notes\"").actionDocument(false)
        for (instruction in listOf("Summarize", "\"quotes\", \\slashes,\nnewlines", "")) {
            val request = doc.prompt(instruction)
            assertTrue(request.startsWith(doc.promptPrefix()))
            assertEquals(instruction, JSONObject(request).getString("instruction"))
            assertEquals(doc.fields.getValue("body"), JSONObject(request).getJSONObject("editable_fields").getString("body"))
        }
    }
}
