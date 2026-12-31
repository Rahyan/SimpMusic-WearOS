package com.maxrave.simpmusic.wear.offline

import android.content.Context
import com.maxrave.common.WatchOfflinePolicy
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.context.GlobalContext

// The service may start before the activity has refreshed the offline admission list.
// Recheck complete bytes before starting a saved queue, even after a process restart.
internal suspend fun DownloadHandler.verifiedForPlayback(): Set<String> =
    completedAudioIds().also { WatchOfflinePolicy.readyIds = it }

class OfflineMode(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("watch_offline_mode", Context.MODE_PRIVATE)
    fun enabled() = prefs.getBoolean("enabled", false)
    fun initialize() { WatchOfflinePolicy.enabled = enabled() }
    fun observe(): Flow<Boolean> = callbackFlow {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(enabled()) }
        prefs.registerOnSharedPreferenceChangeListener(listener); trySend(enabled())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    suspend fun refreshReady(forceMetadataRepair: Boolean = false): Set<String> {
        (context as WearSimpMusicApplication).preparePlaybackCaches()
        val downloads = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get<DownloadHandler>() }
        try {
            withContext(Dispatchers.IO) {
                downloads.recoverCompletedDownloads(metadata = {
                    val playlists = OfflinePlaylists(context).observe().first().playlists
                    val queue = OfflineQueue(context)
                    playlists.flatMap { it.tracks + it.replacements.values } + queue.sourceTracks() + queue.tracks()
                }, force = forceMetadataRepair)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { com.maxrave.logger.Logger.w("DownloadRecovery", "Saved music details could not be restored; a later refresh will retry") }
        return downloads.verifiedForPlayback()
    }

    suspend fun setEnabled(enabled: Boolean) = withContext(Dispatchers.IO + NonCancellable) {
        mutation.withLock {
            refreshReady()
            val previous = this@OfflineMode.enabled()
            val downloads = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get<DownloadHandler>() }
            val pending = if (enabled) downloads.audioDownloadInventory().filterValues { it.state in activeDownloadStates }.keys + prefs.getStringSet("pending_download_ids", emptySet()).orEmpty()
                else prefs.getStringSet("pending_download_ids", emptySet()).orEmpty().toSet()
            WatchOfflinePolicy.enabled = enabled
            if (!prefs.edit().putBoolean("enabled", enabled).putStringSet("pending_download_ids", pending)
                    .putBoolean("resume_pending", !enabled).commit()) {
                WatchOfflinePolicy.enabled = previous
                error("Couldn’t save offline mode. Try again.")
            }
            if (enabled) {
                downloads.setDownloadsSuspended(true)
                OfflineQueue(context).suspendScheduling()
                OfflinePlaylists(context).suspendScheduling()
                OfflineMixes(context).suspendScheduling()
                pruneQueue()
            } else {
                (context as WearSimpMusicApplication).restoreDownloadService()
                OfflineQueue(context).ensureScheduled(replace = true)
                OfflinePlaylists(context).requestRefresh()
                OfflineMixes(context).schedule(false)
            }
        }
    }

    fun pendingIds(): Set<String> = prefs.getStringSet("pending_download_ids", emptySet()).orEmpty().toSet()

    suspend fun finishResuming(downloads: DownloadHandler) {
        if (!enabled() && prefs.getBoolean("resume_pending", false)) {
            downloads.setDownloadsSuspended(false, prefs.getStringSet("pending_download_ids", emptySet()).orEmpty().toSet())
            check(prefs.edit().remove("pending_download_ids").remove("resume_pending").commit())
        }
    }

    suspend fun pruneQueue() = withContext(Dispatchers.Main.immediate) {
        val handler = (context as WearSimpMusicApplication).playbackHandler ?: return@withContext
        val ready = WatchOfflinePolicy.readyIds
        val current = handler.player.currentMediaItem?.mediaId?.removePrefix(com.maxrave.common.MERGING_DATA_TYPE.VIDEO)
        if (current !in ready) handler.player.pause()
        val tracks = handler.queueData.value?.data?.listTracks.orEmpty()
        for (index in tracks.indices.reversed()) if (tracks[index].videoId !in ready) handler.removeMediaItem(index)
        // Rebuild a video item as audio when its complete audio is available. Keep position and play intent.
        handler.player.currentMediaItem?.takeIf { current in ready && it.metadata.description == com.maxrave.common.MERGING_DATA_TYPE.VIDEO }?.let { item ->
            handler.player.replaceMediaItem(handler.player.currentMediaItemIndex,
                item.copy(mediaId = current!!, customCacheKey = current, metadata = item.metadata.copy(description = com.maxrave.common.MERGING_DATA_TYPE.SONG)))
        }
    }

    companion object { private val mutation = Mutex() }
}
