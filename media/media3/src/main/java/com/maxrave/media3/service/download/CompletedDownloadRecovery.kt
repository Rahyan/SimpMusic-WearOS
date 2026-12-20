package com.maxrave.media3.service.download

import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toSongEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Rebuilds metadata only. The caller supplies and revalidates cache-backed audio records. */
internal class CompletedDownloadRecovery(
    private val songs: SongRepository,
    private val stillComplete: suspend (Audio) -> Boolean,
    private val now: () -> LocalDateTime = LocalDateTime::now,
) {
    data class Audio(val id: String, val title: String, val updatedAtMs: Long, val identity: String)

    private val mutex = Mutex()
    private var successfulSnapshot: List<Audio>? = null

    suspend fun recover(audio: List<Audio>, hints: List<Track>, force: Boolean = false): Int = recover(audio, { hints }, force)

    suspend fun recover(audio: List<Audio>, hints: suspend () -> List<Track>, force: Boolean = false): Int = mutex.withLock {
        // Download/status refreshes can be frequent. Revisit the DB only when the index changes.
        if (!force && audio == successfulSnapshot) return@withLock 0
        // Even an identical inventory needs a fresh retry after an interrupted forced scan.
        // Restore the shortcut only after all rows have been checked successfully.
        successfulSnapshot = null
        val existing = audio.map { it.id }.chunked(200).flatMap { songs.getSongsByListVideoId(it).first() }
            .associateBy { it.videoId }
        val missing = audio.filter { existing[it.id]?.downloadState != DownloadState.STATE_DOWNLOADED }
        val metadata = if (missing.any { it.id !in existing }) {
            (songs.getSavedQueue().first().orEmpty().flatMap { it.listTrack } + hints()).associateBy { it.videoId }
        } else emptyMap()
        var changed = 0
        var stable = true
        for (file in missing) {
            val previous = existing[file.id]
            val date = if (file.updatedAtMs > 0) LocalDateTime.ofInstant(Instant.ofEpochMilli(file.updatedAtMs), ZoneId.systemDefault()) else now()
            val known = metadata[file.id]?.toSongEntity()
            val info = if (previous == null && known == null) songs.getSongInfoEntity(file.id).first() else null
            val candidate = previous ?: known?.copy(favoriteAt = null, downloadedAt = date, inLibrary = date) ?: SongEntity(
                videoId = file.id, title = file.title.takeIf { it.isNotBlank() } ?: "Downloaded track (${file.id.take(6)})",
                artistId = info?.authorId?.let(::listOf), artistName = info?.author?.let(::listOf),
                duration = "", durationSeconds = 0, isAvailable = true, isExplicit = false,
                likeStatus = "", videoType = "", category = null, resultType = null,
                favoriteAt = null, downloadedAt = date, inLibrary = date,
            )
            // A removal/restart after the snapshot must not resurrect a download in the library.
            if (!stillComplete(file)) { stable = false; continue }
            if (songs.recoverDownloadedSong(candidate.copy(downloadState = DownloadState.STATE_DOWNLOADED))) changed++
        }
        if (stable) successfulSnapshot = audio.toList()
        changed
    }
}
