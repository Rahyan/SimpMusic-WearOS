package com.maxrave.kotlinytmusicscraper.utils

import java.io.IOException
import kotlinx.serialization.json.Json

/** Public guest page configuration. Never reads the account session or browser cookies. */
internal data class GuestWebContext(val visitor: String, val clientVersion: String, val playerUrl: String) {
    companion object {
        fun parse(html: String): GuestWebContext {
            fun field(vararg names: String): String = names.firstNotNullOfOrNull { name ->
                Regex("\"${Regex.escape(name)}\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\")")
                    .find(html)?.groupValues?.get(1)?.let { Json.decodeFromString<String>(it) }
            }?.takeIf { it.isNotBlank() && it.length <= 16_384 }
                ?: throw IOException("Guest web configuration is incomplete")
            val player = field("PLAYER_JS_URL", "jsUrl")
            val address = when {
                player.startsWith("/s/player/") -> "https://www.youtube.com$player"
                player.startsWith("https://www.youtube.com/s/player/") -> player
                else -> throw IOException("Unexpected public player origin")
            }
            if (!address.endsWith(".js")) throw IOException("Unexpected public player resource")
            return GuestWebContext(field("VISITOR_DATA", "visitorData"),
                field("INNERTUBE_CONTEXT_CLIENT_VERSION"), address)
        }

        fun signatureTimestamp(code: String): Int =
            Regex("(?:signatureTimestamp|sts)\\s*[:=]\\s*([0-9]{5,8})(?![0-9])")
                .find(code)?.groupValues?.get(1)?.toIntOrNull()
                ?: throw IOException("Public player timestamp is unavailable")
    }
}
