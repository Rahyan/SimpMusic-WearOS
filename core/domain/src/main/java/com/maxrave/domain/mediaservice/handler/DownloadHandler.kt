package com.maxrave.domain.mediaservice.handler

import com.maxrave.domain.data.model.browse.album.Track
import kotlinx.coroutines.flow.StateFlow

interface DownloadHandler {
    suspend fun downloadTrack(
        videoId: String,
        title: String,
        thumbnail: String,
        audioOnly: Boolean = false,
        automatic: Boolean = false,
    )

    /** Verify completed audio against the actual cache, not imported song metadata. */
    suspend fun completedAudioIds(): Set<String>
    suspend fun setWatchDownloadPolicy(chargingOnly: Boolean)
    suspend fun audioDownloadInventory(): Map<String, AudioDownload>

    /** Recover library records for verified local audio. Never starts a transfer. */
    suspend fun recoverCompletedDownloads(metadata: suspend () -> List<Track> = { emptyList() }, force: Boolean = false): Int = 0

    /** Restore the service for already accepted requests without adding them again. */
    suspend fun resumePendingDownloads() = Unit

    /** Temporarily stop transfers without removing files or collection selections. */
    suspend fun setDownloadsSuspended(suspended: Boolean, retryIds: Set<String> = emptySet()) = Unit

    fun removeDownload(videoId: String)

    fun removeAllDownloads()

    val downloads: StateFlow<Map<String, Pair<Download?, Download?>>>

    val downloadTask: StateFlow<Map<String, Int>>

    /**
     * Copy from Media3
     */
    companion object State {
        const val STATE_QUEUED: Int = 0

        /** The download is stopped for a specified [.stopReason].  */
        const val STATE_STOPPED: Int = 1

        /** The download is currently started.  */
        const val STATE_DOWNLOADING: Int = 2

        /** The download completed.  */
        const val STATE_COMPLETED: Int = 3

        /** The download failed.  */
        const val STATE_FAILED: Int = 4

        /** The download is being removed.  */
        const val STATE_REMOVING: Int = 5

        /** The download will restart after all downloaded data is removed.  */
        const val STATE_RESTARTING: Int = 7
    }

    data class Download(
        val state: Int,
    )

    /** Native update time distinguishes an old failed request from a newly selected recording. */
    data class AudioDownload(val state: Int, val bytes: Long, val contentLength: Long, val updateTimeMs: Long = 0)
}
