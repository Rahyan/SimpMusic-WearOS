package com.maxrave.simpmusic.companion

import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogKind
import com.maxrave.common.CatalogOperation
import com.maxrave.common.CatalogRequest
import java.net.URI
import java.net.URLDecoder

internal const val MAX_MUSIC_INPUT_LENGTH = 16_384

/** Links may be longer than the catalogue's bounded text-search query. */
internal fun musicInputRequest(text: String, kind: CatalogKind): CatalogRequest {
    require(text.length <= MAX_MUSIC_INPUT_LENGTH) { "Paste just the song or playlist link." }
    parseMusicShareLink(text)?.let { return CatalogRequest(CatalogOperation.OPEN, item = it) }
    require(!text.contains(Regex("https?://", RegexOption.IGNORE_CASE))) {
        "Paste a YouTube or YouTube Music song or playlist link."
    }
    val query = text.trim()
    require(query.length in 1..200) { "Enter a search of 1–200 characters." }
    return CatalogRequest(CatalogOperation.SEARCH, query, kind)
}

/** Parse identifiers only. Shared text can never select an arbitrary network endpoint. */
internal fun parseMusicShareLink(text: String): CatalogItem? {
    if (text.length > MAX_MUSIC_INPUT_LENGTH) return null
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
