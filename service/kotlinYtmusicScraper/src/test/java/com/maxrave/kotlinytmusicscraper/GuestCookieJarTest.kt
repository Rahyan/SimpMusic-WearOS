package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.GuestCookieJar
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class GuestCookieJarTest {
    private val music = "https://music.youtube.com/".toHttpUrl()
    private fun cookie(name: String = "visitor", expires: Long = Long.MAX_VALUE) = Cookie.Builder()
        .name(name).value("anonymous-fixture").domain("youtube.com").path("/").secure().expiresAt(expires).build()
    @Test fun anonymousCookiesFollowTheirDomainAndNeverGoToMediaOrOtherSites() {
        val jar = GuestCookieJar()
        jar.saveFromResponse(music, listOf(cookie()))
        assertEquals(1, jar.loadForRequest("https://www.youtube.com/youtubei/v1/player".toHttpUrl()).size)
        assertTrue(jar.loadForRequest("https://fixture.googlevideo.com/audio".toHttpUrl()).isEmpty())
        assertTrue(jar.loadForRequest("https://youtube.com.evil.example/".toHttpUrl()).isEmpty())
        assertTrue(jar.loadForRequest("http://music.youtube.com/".toHttpUrl()).isEmpty())
    }
    @Test fun expiringOrRetiringAContextRemovesItsCookies() {
        var now = 1L
        val jar = GuestCookieJar { now }
        jar.saveFromResponse(music, listOf(cookie(expires = 5)))
        now = 6
        assertTrue(jar.loadForRequest(music).isEmpty())
        jar.saveFromResponse(music, listOf(cookie()))
        jar.clear()
        assertTrue(jar.loadForRequest(music).isEmpty())
    }
    @Test fun cookieStorageIsBoundedAndOtherOriginsCannotPopulateIt() {
        val jar = GuestCookieJar()
        jar.saveFromResponse("https://example.org/".toHttpUrl(), listOf(cookie()))
        assertTrue(jar.loadForRequest(music).isEmpty())
        jar.saveFromResponse(music, (1..100).map { cookie("visitor$it") })
        assertEquals(32, jar.loadForRequest(music).size)
    }
    @Test fun oversizedValuesCannotKeepUnboundedGuestData() {
        val jar = GuestCookieJar()
        jar.saveFromResponse(music, listOf(Cookie.Builder().name("visitor").value("x".repeat(4_097)).domain("youtube.com").path("/").secure().build()))
        assertTrue(jar.loadForRequest(music).isEmpty())
    }
}
