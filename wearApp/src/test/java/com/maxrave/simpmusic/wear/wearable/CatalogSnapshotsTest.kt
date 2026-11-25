package com.maxrave.simpmusic.wear.wearable

import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogKind
import org.junit.Assert.*
import org.junit.Test

class CatalogSnapshotsTest {
    private var time = 1_000L
    private val snapshots = CatalogSnapshots { time }
    private fun items(count: Int) = List(count) { CatalogItem(CatalogKind.PLAYLIST, "PL_$it", "Playlist $it") }

    @Test fun pagingPreservesOrderAndSignalsTheLastPage() {
        val expected = items(85)
        val first = snapshots.store("phone-a", "Results", expected, null, "")
        val second = snapshots.page("phone-a", first.cursor, first.nextOffset)
        val third = snapshots.page("phone-a", second.cursor, second.nextOffset)
        assertEquals(listOf(40, 40, 5), listOf(first, second, third).map { it.items.size })
        assertEquals(expected, first.items + second.items + third.items)
        assertEquals(-1, third.nextOffset)
    }

    @Test fun anotherPhoneCannotReadAPersonalSnapshot() {
        val first = snapshots.store("phone-a", "Library", items(50), null, "")
        assertThrows(IllegalArgumentException::class.java) { snapshots.page("phone-b", first.cursor, 40) }
    }

    @Test fun expirySessionClearAndClockRollbackInvalidateCursors() {
        val first = snapshots.store("phone-a", "Library", items(50), null, "")
        time += 300_000
        assertThrows(IllegalArgumentException::class.java) { snapshots.page("phone-a", first.cursor, 40) }
        val second = snapshots.store("phone-a", "Library", items(50), null, "")
        time--
        assertThrows(IllegalArgumentException::class.java) { snapshots.page("phone-a", second.cursor, 40) }
        val third = snapshots.store("phone-a", "Library", items(50), null, "")
        snapshots.clear()
        assertThrows(IllegalArgumentException::class.java) { snapshots.page("phone-a", third.cursor, 40) }
    }

    @Test fun cacheEvictionAndEntryLimitsStayBounded() {
        val first = snapshots.store("phone-a", "Library", items(1), null, "")
        repeat(6) { snapshots.store("phone-a", "Results", items(1), null, "") }
        assertThrows(IllegalArgumentException::class.java) { snapshots.page("phone-a", first.cursor, 0) }
        var page = snapshots.store("phone-a", "Large playlist", items(300), null, "")
        var count = page.items.size
        assertTrue(page.notice.contains("256"))
        while (page.nextOffset >= 0) {
            page = snapshots.page("phone-a", page.cursor, page.nextOffset)
            count += page.items.size
        }
        assertEquals(256, count)
    }

    @Test fun utf8PayloadBudgetUsesBytesAndDoesNotDropRowsBetweenPages() {
        val expected = items(40).map { it.copy(title = "音".repeat(512), subtitle = "楽".repeat(512), artwork = "https://example.com/" + "x".repeat(1900)) }
        var page = snapshots.store("phone-a", "Unicode results", expected, expected.first(), "")
        assertTrue(page.items.size < 40)
        val received = page.items.toMutableList()
        assertTrue(page.toJson().toString().toByteArray(Charsets.UTF_8).size <= 80_000)
        while (page.nextOffset >= 0) {
            page = snapshots.page("phone-a", page.cursor, page.nextOffset)
            assertTrue(page.toJson().toString().toByteArray(Charsets.UTF_8).size <= 80_000)
            received.addAll(page.items)
        }
        assertEquals(expected, received)
    }
}
