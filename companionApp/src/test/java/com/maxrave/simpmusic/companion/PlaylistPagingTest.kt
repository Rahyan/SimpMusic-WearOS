package com.maxrave.simpmusic.companion

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistPagingTest {
    private fun page(offset: Int, total: Int) = JSONObject().put("id", 1L).put("paged", true)
        .put("revision", "original").put("editable", true).put("total", total).put("offset", offset)
        .put("tracks", JSONArray((offset until minOf(offset + 100, total)).map { JSONObject().put("position", it) }))
        .apply { if (offset + 100 < total) put("nextOffset", offset + 100) }

    @Test fun repeatedPagesPreserveAllPositions() = runBlocking {
        for (size in listOf(0, 100, 101, 569, 10000)) {
            val result = readPlaylistPages(page(0, size)) { page(it.getInt("offset"), size) }
            val rows = result.getJSONArray("tracks")
            assertEquals(size, rows.length())
            repeat(size) { assertEquals(it, rows.getJSONObject(it).getInt("position")) }
        }
    }

    @Test fun noTruncatedOrStaleEdits() = runBlocking {
        for (change in listOf("revision", "id", "offset", "total")) {
            assertTrue(runCatching { readPlaylistPages(page(0, 150)) { page(100, 150).put(change, 333) } }.isFailure)
        }
        assertTrue(runCatching { readPlaylistPages(page(0, 99).put("total", 100)) { error("unexpected") } }.isFailure)
        assertTrue(runCatching { readPlaylistPages(page(0, 200)) { page(100, 200).put("tracks", JSONArray()) } }.isFailure)
    }
}
