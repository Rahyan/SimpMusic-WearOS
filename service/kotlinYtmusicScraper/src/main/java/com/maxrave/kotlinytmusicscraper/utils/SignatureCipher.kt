package com.maxrave.kotlinytmusicscraper.utils

import io.ktor.http.URLBuilder
import io.ktor.http.parseQueryString

/** A signature and an optional throttling challenge are independent URL fields. */
internal fun decodeSignatureCipherUrl(
    cipher: String,
    signature: (String) -> String,
    throttling: (String) -> String,
): String {
    val parameters = parseQueryString(cipher)
    val url = URLBuilder(requireNotNull(parameters["url"]) { "Missing format URL" })
    val challenge = requireNotNull(parameters["s"]) { "Missing signature challenge" }
    url.parameters[parameters["sp"] ?: "signature"] = signature(challenge).also {
        require(it.isNotBlank()) { "Empty signature result" }
    }
    url.parameters["n"]?.let { challenge ->
        url.parameters["n"] = throttling(challenge).also {
            require(it.isNotBlank()) { "Empty throttling result" }
        }
    }
    return url.toString()
}
