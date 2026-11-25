package com.maxrave.simpmusic.companion

import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogKind
import java.net.URI
import java.net.URLDecoder

/** Parse identifiers only. Shared text can never select an arbitrary network endpoint. */
internal fun parseMusicShareLink(text: String): CatalogItem? {
    if (text.length > 16_384) return null
    return Regex("https?://[^\\s<>]+", RegexOption.IGNORE_CASE).findAll(text).take(8).firstNotNullOfOrNull { match ->
        runCatching {
            val uri = URI(match.value.trimEnd('.', ',', ')', ']', '}', '!', ';'))
            require(uri.userInfo == null && uri.port in listOf(-1, 80, 443))
            val host = uri.host?.lowercase() ?: return@runCatching null
            require(host in setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "www.youtu.be"))
            val params = uri.rawQuery.orEmpty().split('&').mapNotNull { part ->
                val pair = part.split('=', limit = 2)
                if (pair.size != 2) null else URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair[1], "UTF-8")
            }.groupBy({ it.first }, { it.second })
            // Ambiguous repeated keys are not silently interpreted as a different song.
            require(params.values.all { values -> values.distinct().size == 1 })
            val path = uri.path.orEmpty().trim('/')
            val videoId = when {
                host.endsWith("youtu.be") -> path.takeIf { '/' !in it }
                path == "watch" -> params["v"]?.firstOrNull()
                path.startsWith("shorts/") || path.startsWith("live/") -> path.substringAfter('/').takeIf { '/' !in it }
                else -> null
            }
            if (videoId != null) {
                require(CatalogItem.validId(CatalogKind.SONG, videoId))
                CatalogItem(CatalogKind.SONG, videoId, "Shared track")
            } else {
                require(path == "playlist")
                val playlistId = params["list"]?.firstOrNull() ?: return@runCatching null
                require(CatalogItem.validId(CatalogKind.PLAYLIST, playlistId))
                CatalogItem(CatalogKind.PLAYLIST, playlistId, "Shared playlist")
            }
        }.getOrNull()
    }
}
