package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.GuestPageReader
import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class GuestPageReaderTest {
    private val configuration = """ytcfg.set({"EVENT_ID":"fixture","VISITOR_DATA":"guest","INNERTUBE_CONTEXT_CLIENT_VERSION":"1.fixture","PLAYER_JS_URL":"/s/player/fixture/base.js"});"""
    private val challenge = """window.ytAtN({R:'paired challenge'});"""

    @Test fun completeContextDoesNotWaitForTheRecommendationBody() {
        val input = ByteArrayInputStream((configuration + challenge + "x".repeat(1_000_000)).toByteArray())
        val page = GuestPageReader.read(input, 2_000_000)
        assertTrue(input.available() > 900_000)
        assertEquals("{R:'paired challenge'}", page.browser.challengeLiteral)
        assertEquals("guest", page.context.visitor)
    }

    @Test fun waitsForTheWholeChallengeWhenAChunkEndsInsideIt() {
        val literal = "{R:'" + "é } );".repeat(20_000) + "'}"
        val input = ByteArrayInputStream((configuration + "window.ytAtN($literal);" + "x".repeat(200_000)).toByteArray())
        val page = GuestPageReader.read(input, 1_000_000)
        assertEquals(literal, page.browser.challengeLiteral)
        assertTrue(input.available() > 100_000)
    }

    @Test fun longQuotedDataNeedsOnlyOneFullPrefixParseAndStopsAtTheFirstCompleteBuffer() {
        val literal = "{R:'" + "é".repeat(250_000) + "'}"
        val content = (configuration + "window.ytAtN($literal);").toByteArray()
        val input = ByteArrayInputStream(content + ByteArray(200_000))
        var attempts = 0
        val page = GuestPageReader.read(input, 800_000) { if (it == "guest_fields") attempts++ }
        assertEquals(1, attempts)
        assertEquals(literal, page.browser.challengeLiteral)
        assertTrue(page.bytesRead in content.size until content.size + 8_192)
    }

    @Test fun aChallengeBeforeItsConfigurationIsNotEnough() {
        val page = challenge + "x".repeat(90_000) + configuration
        val parsed = GuestPageReader.read(ByteArrayInputStream(page.toByteArray()), 200_000)
        assertEquals(page.toByteArray().size, parsed.bytesRead)
        assertEquals("guest", parsed.context.visitor)
    }

    @Test fun rejectsTruncatedConsentAndOversizedPages() {
        for (page in listOf("<html>consent</html>", configuration + "window.ytAtN({R:'incomplete")) {
            assertThrows(IOException::class.java) { GuestPageReader.read(ByteArrayInputStream(page.toByteArray()), 10_000) }
        }
        assertThrows(IOException::class.java) {
            GuestPageReader.read(ByteArrayInputStream("x".repeat(20_000).toByteArray()), 10_000)
        }
    }

    @Test fun aLateMarkerCanCrossEveryReadBoundaryWithoutLosingUnicodeConfiguration() {
        val config = configuration.replace("fixture", "caf\u00e9")
        val marker = "window.ytAtN"
        for (split in 1 until marker.length) {
            val prefix = config + "x".repeat(8_192 - split - config.toByteArray().size)
            val bytes = (prefix + challenge + "x".repeat(200_000)).toByteArray()
            val input = ByteArrayInputStream(bytes)
            val page = GuestPageReader.read(input, 300_000)
            assertEquals("{R:'paired challenge'}", page.browser.challengeLiteral)
            assertTrue(page.browser.configuration.contains("caf\u00e9"))
            assertTrue(input.available() > 100_000)
        }
    }
}
