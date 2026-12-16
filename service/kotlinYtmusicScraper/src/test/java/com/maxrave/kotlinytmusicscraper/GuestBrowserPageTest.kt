package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.GuestBrowserPage
import java.io.IOException
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class GuestBrowserPageTest {
    @Test fun skipsNonLiteralCallsAndFindsThePairedPageData() {
        val page = GuestBrowserPage.parse("""ytcfg.set(data);ytcfg.set({"small":true});ytcfg.set({"EVENT_ID":"fixture","nested":{"value":1}});window.ytAtN(response);window.ytAtN({R:'encoded',});""")
        assertEquals("fixture", Json.parseToJsonElement(page.configuration).jsonObject.getValue("EVENT_ID").jsonPrimitive.content)
        assertEquals("{R:'encoded',}", page.challengeLiteral)
    }
    @Test fun bracesAndCallTerminatorsInsideStringsDoNotEndTheObject() {
        val literal = """{R:{program:"a } ); { \\\" z",nested:{value:1}}}"""
        val page = GuestBrowserPage.parse("""ytcfg.set({"EVENT_ID":"fixture"});window.ytAtN($literal);trailing();""")
        assertEquals(literal, page.challengeLiteral)
    }
    @Test fun singleQuotedEncodedDataIsPreservedForTheDataParser() {
        val literal = """{'R':'\x7b"data":"it\\\'s }"\x7d'}"""
        val page = GuestBrowserPage.parse("""ytcfg.set({"EVENT_ID":"fixture"});window.ytAtN($literal);""")
        assertEquals(literal, page.challengeLiteral)
    }
    @Test fun missingEventContextOrChallengeFailsClosed() {
        assertThrows(IOException::class.java) { GuestBrowserPage.parse("""ytcfg.set({"other":1});window.ytAtN({R:{}});""") }
        assertThrows(IOException::class.java) { GuestBrowserPage.parse("""ytcfg.set({"EVENT_ID":"fixture"});""") }
    }
    @Test fun incompleteOrOversizedObjectsAreNotAccepted() {
        assertThrows(IOException::class.java) { GuestBrowserPage.parse("""ytcfg.set({"EVENT_ID":"fixture"});window.ytAtN({R:'unterminated);""") }
        assertThrows(IOException::class.java) { GuestBrowserPage.parse("""ytcfg.set({"EVENT_ID":"fixture"});window.ytAtN({R:'""" + "a".repeat(2_000_001) + "'});") }
    }
    @Test fun preservesTheExactConfigurationLiteralForNativeJsonValidation() {
        val configuration = """{"EVENT_ID":"fixture", "escaped":"line\nvalue", "flags":{"a":1}}"""
        assertEquals(configuration, GuestBrowserPage.parse("ytcfg.set($configuration);window.ytAtN({R:'fixture'});").configuration)
    }
    @Test fun waitsForACompleteChallengeBeforeReadingConfiguration() {
        assertThrows(IOException::class.java) {
            GuestBrowserPage.parse("""ytcfg.set({"EVENT_ID":"fixture"});window.ytAtN({R:'incomplete""")
        }
    }
    @Test fun longQuotedDataAndEvenOrOddEscapesDoNotChangeObjectBounds() {
        val configuration = """{"EVENT_ID":"fixture","large":"""" + "{);".repeat(250_000) + """","last":"ends\\"}"""
        val challenge = """{R:'escaped\'quote } then \\ tail',nested:{value:1}}"""
        val page = GuestBrowserPage.parse("ytcfg.set($configuration);window.ytAtN($challenge);extra();")
        assertEquals(configuration, page.configuration)
        assertEquals(challenge, page.challengeLiteral)
    }
}
