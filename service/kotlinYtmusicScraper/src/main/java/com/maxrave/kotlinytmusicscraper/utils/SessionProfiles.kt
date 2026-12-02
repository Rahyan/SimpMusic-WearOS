package com.maxrave.kotlinytmusicscraper.utils

import io.ktor.client.request.HttpRequestBuilder

/** An explicit cookie lookup must not inherit the active session's branded-profile header. */
internal fun HttpRequestBuilder.applySessionProfileHeaders(pageId: String?, authenticated: Boolean, customCookie: String?) {
    if (authenticated && customCookie == null && !pageId.isNullOrBlank()) {
        headers.append("X-Goog-Authuser", "0")
        headers.append("X-Goog-Pageid", pageId)
    }
}
