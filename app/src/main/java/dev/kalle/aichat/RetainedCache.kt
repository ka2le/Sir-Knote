package dev.kalle.aichat

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

internal const val PROMPT_IDLE_MS = 5 * 60_000L

/** Small LRU with idle expiry; callers serialize access and own the clock. */
internal class RetainedCache<K, V>(private val capacity: Int, private val ttlMs: Long,
    private val now: () -> Long, private val dispose: (V) -> Unit = {}) {
    private data class Entry<V>(val value: V, var used: Long)
    private val entries = linkedMapOf<K, Entry<V>>()
    private val populated = MutableStateFlow(false)

    /** Observe only the occupancy signal here. The owner locks the engine before pruning. */
    suspend fun maintain(pruneUnderLock: suspend () -> Unit): Nothing = populated.collectLatest { active ->
        if (active) while (true) {
            delay(60_000)
            pruneUnderLock()
        }
    }

    fun prune() {
        val time = now()
        entries.keys.toList().forEach { key ->
            if (time - entries.getValue(key).used >= ttlMs) remove(key)
        }
    }
    fun keys(): List<K> { prune(); return entries.keys.toList() }
    operator fun get(key: K): V? {
        prune()
        val entry = entries.remove(key) ?: return null
        entry.used = now(); entries[key] = entry
        return entry.value
    }
    fun put(key: K, value: V) {
        prune(); remove(key)
        entries[key] = Entry(value, now())
        while (entries.size > capacity) remove(entries.keys.first())
        populated.value = entries.isNotEmpty()
    }
    private fun remove(key: K) {
        val removed = entries.remove(key) ?: return
        if (entries.isEmpty()) populated.value = false
        dispose(removed.value)
    }
    fun clear() { entries.keys.toList().forEach(::remove) }
}
