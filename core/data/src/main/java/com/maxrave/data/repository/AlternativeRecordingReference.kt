package com.maxrave.data.repository

import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogKind
import com.maxrave.common.VersionCandidate
import com.maxrave.domain.data.model.browse.album.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class AlternativeRecordingReference(val source: CatalogItem, val candidate: VersionCandidate) {
    val query: String get() = (candidate.title + " " + candidate.artist).trim().take(200)
}

/** Recover from an unavailable recording using metadata already on the device, never its player endpoint. */
suspend fun alternativeRecordingReference(
    requested: CatalogItem,
    queuedTracks: List<Track>,
    readLocal: suspend (String) -> Track?,
): AlternativeRecordingReference {
    require(requested.kind == CatalogKind.SONG && CatalogItem.validId(CatalogKind.SONG, requested.id)) {
        "Choose a valid track to find another recording."
    }
    fun Track.usable() = videoId == requested.id && title.isNotBlank()
    val queued = queuedTracks.firstOrNull { it.usable() }
    val known = queued ?: try {
        readLocal(requested.id)?.takeIf { it.usable() }.also { currentCoroutineContext().ensureActive() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }
    val title = (known?.title?.takeIf { it.isNotBlank() } ?: requested.title).trim().take(512)
    require(title.isNotBlank()) { "Track details are missing. Search for the song by name instead." }
    val artist = known?.artists?.map { it.name.trim() }?.filter { it.isNotBlank() }?.joinToString()
        ?.takeIf { it.isNotBlank() } ?: requested.subtitle.trim()
    val artwork = (known?.thumbnails?.lastOrNull()?.url?.takeIf { it.startsWith("https://") }
        ?: requested.artwork.takeIf { it.startsWith("https://") }).orEmpty().take(2048)
    val source = requested.copy(title = title, subtitle = artist.take(512), artwork = artwork, replaces = "")
    return AlternativeRecordingReference(source, VersionCandidate(source.id, source.title, source.subtitle,
        known?.durationSeconds?.takeIf { it > 0 }))
}
