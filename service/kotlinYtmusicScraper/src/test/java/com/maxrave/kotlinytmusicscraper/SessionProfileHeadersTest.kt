package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.applySessionProfileHeaders
import io.ktor.client.request.HttpRequestBuilder
import org.junit.Assert.*
import org.junit.Test

class SessionProfileHeadersTest {
    @Test fun newCookieLookupDoesNotInheritPreviousBrand() {
        val request = HttpRequestBuilder().apply { applySessionProfileHeaders("old-brand", true, "SAPISID=fixture") }
        assertNull(request.headers["X-Goog-Pageid"]); assertNull(request.headers["X-Goog-Authuser"])
    }
    @Test fun activeSessionStillUsesItsExplicitProfile() {
        val request = HttpRequestBuilder().apply { applySessionProfileHeaders("selected-brand", true, null) }
        assertEquals("selected-brand", request.headers["X-Goog-Pageid"]); assertEquals("0", request.headers["X-Goog-Authuser"])
    }
    @Test fun guestRequestDoesNotCarryProfileHeaders() {
        val request = HttpRequestBuilder().apply { applySessionProfileHeaders("old-brand", false, null) }
        assertNull(request.headers["X-Goog-Pageid"])
    }
    @Test fun blankPrimaryProfileDoesNotSendAnEmptyPageHeader() {
        val request = HttpRequestBuilder().apply { applySessionProfileHeaders("", true, null) }
        assertNull(request.headers["X-Goog-Pageid"])
    }
}
