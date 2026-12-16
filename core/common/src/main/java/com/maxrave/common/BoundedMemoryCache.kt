package com.maxrave.common

/** Small synchronized LRU for process-local metadata. Callers retain their own expiry policy. */
class BoundedMemoryCache<K, V>(private val capacity: Int) {
    init { require(capacity > 0) }
    private val entries = LinkedHashMap<K, V>(capacity, .75f, true)
    @Synchronized operator fun get(key: K): V? = entries[key]
    @Synchronized operator fun set(key: K, value: V) {
        entries[key] = value
        while (entries.size > capacity) entries.entries.iterator().run { next(); remove() }
    }
    @Synchronized fun remove(key: K): V? = entries.remove(key)
    @Synchronized fun removeWhere(predicate: (K) -> Boolean) { entries.keys.removeAll(predicate) }
    /** One decision under the lock prevents simultaneous callers launching duplicate work. */
    @Synchronized fun replaceIf(key: K, value: V, predicate: (V?) -> Boolean): Boolean {
        if (!predicate(entries[key])) return false
        set(key, value)
        return true
    }
    @get:Synchronized val size: Int get() = entries.size
}
