package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KeepManagerTest {
    @Test fun oldSingleLinkMigratesWithoutChangingCredentialsOrBaseline() {
        val content = KeepContent("Saved title", "Saved body")
        val link = KeepLink("keep", "local", content, 123, mapOf("row" to "keep-row"))
        val old = JSONObject().put("email", "fixture@example.com").put("token", "master").put("device", "device")
            .put("automatic", false).put("link", link.json())
        val account = KeepAccount.read(old)
        assertEquals(listOf(link), account.links)
        assertEquals("master", account.token)
        assertFalse(account.json().has("automatic"))
        // This is catalog freshness, not a polling interval.
        assertEquals(30 * 60_000L, KEEP_SYNC_INTERVAL)
    }
    @Test fun severalLinksAndPendingExportIdsSurviveReopening() {
        val a = KeepLink("a", "local-a", KeepContent("A", "Body"))
        val b = KeepLink("b", "local-b", KeepContent("B", "", emptyList()), itemIds = mapOf("native" to "remote"), pendingCreate = true)
        val account = KeepAccount("email", "master", "device", listOf(a, b), detached = listOf(a.copy(remoteId = "old")))
        val restored = KeepAccount.read(account.json())
        assertEquals(account.links, restored.links)
        assertEquals(account.detached, restored.detached)
        assertTrue(restored.links[1].pendingCreate)
    }
    @Test fun deselectionRemovesOnlyItsTreeAndKeepsSharedCursor() {
        val state = JSONObject().put("keep_version", "cursor").put("scope", JSONArray(listOf("a", "b"))).put("labels", JSONArray())
            .put("nodes", JSONArray(listOf(JSONObject().put("id", "a").put("parentId", "root"),
                JSONObject().put("id", "child-a").put("parentId", "a"), JSONObject().put("id", "b").put("parentId", "root"))))
        val pruned = scopedKeepState(state, setOf("b"))!!
        assertEquals("cursor", pruned.getString("keep_version"))
        assertEquals("b", pruned.getString("scope"))
        assertEquals(1, pruned.getJSONArray("nodes").length())
        assertEquals("b", pruned.getJSONArray("nodes").getJSONObject(0).getString("id"))
        assertNull(scopedKeepState(state, emptySet()))
    }
}
