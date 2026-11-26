package com.maxrave.simpmusic.companion

import com.maxrave.common.CatalogPage
import org.junit.Assert.*
import org.junit.Test

class CatalogResponseCacheTest {
    private var now = 1_000L
    private val cache = CatalogResponseCache { now }
    private fun page(name: String) = CatalogPage(name, emptyList(), "cursor", 40)

    @Test fun backNavigationReusesTheLoadedPage() {
        val loaded = page("Songs")
        cache["songs"] = loaded
        assertSame(loaded, cache["songs"])
        assertNull(cache["albums"])
    }

    @Test fun cachedCursorsExpireBeforeTheWatchDeadline() {
        cache["songs"] = page("Songs")
        now += 239_999
        assertNotNull(cache["songs"])
        now++
        assertNull(cache["songs"])
    }

    @Test fun loadingAnotherPageDoesNotExtendTheOriginalCursorLifetime() {
        cache["songs"] = page("First page")
        now += 200_000
        cache["songs"] = page("Second page")
        assertEquals("Second page", cache["songs"]?.title)
        now += 40_000
        assertNull(cache["songs"])
    }

    @Test fun refreshGetsANewCursorLifetime() {
        cache["songs"] = page("Before refresh")
        now += 200_000
        cache.remove("songs")
        cache["songs"] = page("After refresh")
        now += 40_000
        assertEquals("After refresh", cache["songs"]?.title)
    }

    @Test fun rebootOrClockRollbackDropsAnOldCursor() {
        cache["songs"] = page("Songs")
        now--
        assertNull(cache["songs"])
    }

    @Test fun browsingManyRoutesEvictsTheOldestWithoutEvictingOnPageAppend() {
        repeat(12) { cache["route$it"] = page("Page $it") }
        cache["route0"] = page("More rows")
        assertNotNull(cache["route1"])
        cache["route12"] = page("New route")
        assertNull(cache["route0"])
        assertNotNull(cache["route1"])
        assertNotNull(cache["route12"])
    }
}
