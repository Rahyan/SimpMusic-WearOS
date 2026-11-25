package com.maxrave.common

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CompanionCatalogTest {
    private val song = CatalogItem(CatalogKind.SONG, "0123456789_", "A track", "An artist", "https://i.ytimg.com/cover")

    @Test fun collectionAndPageRequestsSurviveTheWire() {
        val open = CatalogRequest(CatalogOperation.OPEN, item = song)
        assertEquals(open, CatalogRequest.fromJson(JSONObject(open.toJson().toString())))
        val page = CatalogRequest(CatalogOperation.PAGE, cursor = "snapshot-1", offset = 40)
        assertEquals(page, CatalogRequest.fromJson(page.toJson()))
    }

    @Test fun searchDoesNotAcceptBlankOrUnboundedQueries() {
        listOf("", "   ", "x".repeat(201)).forEach { query ->
            assertThrows(IllegalArgumentException::class.java) {
                CatalogRequest.fromJson(CatalogRequest(CatalogOperation.SEARCH, query).toJson())
            }
        }
    }

    @Test fun unknownOperationsAndMalformedIdentifiersAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { CatalogRequest.fromJson(JSONObject().put("operation", "DELETE")) }
        listOf("", "https://example.com", "../track", "short", "0123456789_&cookie=x").forEach { id ->
            assertThrows(IllegalArgumentException::class.java) { CatalogItem.fromJson(song.copy(id = id).toJson()) }
        }
    }

    @Test fun artworkAndMetadataAreBoundedBeforeCrossingTheBridge() {
        val decoded = CatalogItem.fromJson(song.copy(title = "x".repeat(1000), subtitle = "y".repeat(1000),
            artwork = "http://insecure.example/cover", section = "z".repeat(1000)).toJson())
        assertEquals(512, decoded.title.length)
        assertEquals(512, decoded.subtitle.length)
        assertEquals(120, decoded.section.length)
        assertEquals("", decoded.artwork)
    }

    @Test fun aPageWithMoreResultsRequiresABoundedCursorAndOffset() {
        val valid = CatalogPage("Results", listOf(song), "snapshot", 40, song)
        assertEquals(valid, CatalogPage.fromJson(valid.toJson()))
        listOf(valid.copy(cursor = ""), valid.copy(cursor = "x".repeat(65)), valid.copy(nextOffset = 257)).forEach {
            assertThrows(IllegalArgumentException::class.java) { CatalogPage.fromJson(it.toJson()) }
        }
    }

    @Test fun oversizedResponseCannotAllocateAnUnboundedResultList() {
        val json = CatalogPage("Results", emptyList()).toJson().put("items", JSONArray().also { array -> repeat(41) { array.put(song.toJson()) } })
        assertThrows(IllegalArgumentException::class.java) { CatalogPage.fromJson(json) }
    }
}
