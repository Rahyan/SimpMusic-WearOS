package com.maxrave.kotlinytmusicscraper.utils

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** Only this fallback's anonymous response cookies, bounded in memory and never persisted. */
internal class GuestCookieJar(private val nowMs: () -> Long = System::currentTimeMillis) : CookieJar {
    private val cookies = LinkedHashMap<Triple<String, String, String>, Cookie>()
    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (url.scheme != "https" || !(url.host == "youtube.com" || url.host.endsWith(".youtube.com"))) return
        this.cookies.entries.removeAll { it.value.expiresAt <= nowMs() }
        for (cookie in cookies) {
            if (cookie.name.length > 256 || cookie.value.length > 4_096) continue
            if (!(cookie.domain == "youtube.com" || cookie.domain.endsWith(".youtube.com"))) continue
            val key = Triple(cookie.domain, cookie.path, cookie.name)
            this.cookies.remove(key)
            if (cookie.expiresAt > nowMs()) this.cookies[key] = cookie
        }
        while (this.cookies.size > 32) this.cookies.remove(this.cookies.keys.first())
    }
    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
        cookies.entries.removeAll { it.value.expiresAt <= nowMs() }
        return cookies.values.filter { it.matches(url) }
    }
    @Synchronized fun clear() = cookies.clear()
}
