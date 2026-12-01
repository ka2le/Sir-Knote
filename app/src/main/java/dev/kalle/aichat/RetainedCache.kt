package dev.kalle.aichat

/** Small LRU with idle expiry; callers serialize access and own the clock. */
internal class RetainedCache<K, V>(private val capacity: Int, private val ttlMs: Long,
    private val now: () -> Long, private val dispose: (V) -> Unit = {}) {
    private data class Entry<V>(val value: V, var used: Long)
    private val entries = linkedMapOf<K, Entry<V>>()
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
    }
    private fun remove(key: K) { entries.remove(key)?.let { dispose(it.value) } }
    fun clear() { entries.keys.toList().forEach(::remove) }
}
