package com.maxrave.simpmusic.companion

import com.maxrave.common.CatalogPage

/** Keep back navigation cheap without retaining a watch cursor past its lifetime. */
internal class CatalogResponseCache(private val now: () -> Long) {
    private data class Entry(val created: Long, val page: CatalogPage)
    private val entries = LinkedHashMap<String, Entry>()

    operator fun get(route: String): CatalogPage? {
        val entry = entries[route] ?: return null
        if (now() - entry.created !in 0L until 240_000L) {
            entries.remove(route)
            return null
        }
        return entry.page
    }

    operator fun set(route: String, page: CatalogPage) {
        val created = entries[route]?.created ?: now()
        if (route !in entries && entries.size >= 12) entries.remove(entries.keys.first())
        entries[route] = Entry(created, page)
    }

    fun remove(route: String) { entries.remove(route) }
    fun clear() { entries.clear() }
}
