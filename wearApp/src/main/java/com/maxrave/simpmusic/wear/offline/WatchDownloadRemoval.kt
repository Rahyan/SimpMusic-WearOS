package com.maxrave.simpmusic.wear.offline

import android.content.Context
import com.maxrave.common.Config
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.domain.repository.SongRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import org.koin.core.context.GlobalContext

internal data class DownloadRemovalState(val running: Boolean = false, val error: String = "", val revision: Long = 0)

/** A confirmed clear survives Activity recreation. Lock waits and removal have a cooperative deadline; cleanup has its own cooperative deadline. */
internal object WatchDownloadRemoval {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(DownloadRemovalState())
    val state = mutable.asStateFlow()

    fun dismissError() { mutable.update { it.copy(error = "") } }

    @androidx.annotation.MainThread
    fun clear(context: Context, player: MediaPlayerHandler) {
        if (mutable.value.running) return
        mutable.update { it.copy(running = true, error = "") }
        val application = context.applicationContext
        scope.launch {
            var failure = ""
            var resume: DownloadHandler? = null
            try {
                withTimeout(30_000) {
                    // Match worker lock order. No automatic batch can be added while files are removed.
                    OfflineDispatch.lock.withLock {
                        OfflineQueue(application).pauseForBulkClear()
                        OfflinePlaylists(application).pauseAllForBulkClear()
                        val downloads: DownloadHandler = GlobalContext.get().get()
                        val songs: SongRepository = GlobalContext.get().get()
                        val known = withContext(Dispatchers.IO) {
                            (songs.getDownloadedSongs().first().orEmpty() + songs.getDownloadingSongs().first().orEmpty() +
                                songs.getPreparingSongs().first()).distinctBy { it.videoId }
                        }
                        player.player.pause()
                        // Stop closes active readers while retaining the queue and position.
                        player.player.stop()
                        resume = downloads
                        downloads.setDownloadsSuspended(true)
                        downloads.removeAllDownloads()
                        while (downloads.audioDownloadInventory().isNotEmpty()) delay(150)
                        withContext(Dispatchers.IO) {
                            GlobalContext.get().get<CacheRepository>().clearCache(Config.DOWNLOAD_CACHE)
                            known.forEach { songs.updateDownloadState(it.videoId, DownloadState.STATE_NOT_DOWNLOADED) }
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                failure = "Clearing took too long. Check the remaining files before retrying."
            } catch (cancelled: CancellationException) {
                failure = "Clearing was interrupted. Check the remaining files before retrying."
                throw cancelled
            } catch (_: Exception) {
                failure = "Couldn’t clear downloaded audio. Check the remaining files and try again."
            } finally {
                // Attempt manager recovery even when the clear deadline expired. This cleanup is independently timed,
                // and happens after releasing OfflineDispatch.lock rather than waiting for per-file ownership cleanup.
                val downloads = resume
                if (downloads != null) withContext(NonCancellable) {
                    try {
                        withTimeout(5_000) { downloads.setDownloadsSuspended(false) }
                    } catch (_: Exception) {
                        failure = if (failure.isBlank())
                            "Audio was cleared, but download recovery could not be confirmed. Check waiting downloads and retry."
                        else "$failure Download recovery could not be confirmed."
                    }
                }
                mutable.update { it.copy(running = false, error = failure, revision = it.revision + 1) }
            }
        }
    }
}
