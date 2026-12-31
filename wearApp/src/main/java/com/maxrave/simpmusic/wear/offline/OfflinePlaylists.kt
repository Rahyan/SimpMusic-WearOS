package com.maxrave.simpmusic.wear.offline

import android.content.Context
import android.content.SharedPreferences
import android.os.StatFs
import androidx.work.*
import com.maxrave.common.OfflineTrackEstimate
import com.maxrave.common.estimatedOfflineBytes
import com.maxrave.common.planOfflinePlaylists
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class OfflinePlaylist(
    val id: String,
    val title: String,
    val tracks: List<Track>,
    val revision: String,
    val updatedAt: Long = 0,
    val message: String = "Waiting to sync",
    val trackLimit: Int = 0,
    val paused: Boolean = false,
    val partial: Boolean = false,
    val replacements: Map<String, Track> = emptyMap(),
    val replacementChosenAt: Map<String, Long> = emptyMap(),
) {
    fun effective(source: List<Track>): List<Track> = source.map { replacements[it.videoId] ?: it }
    val selectedTracks: List<Track> get() = effective(com.maxrave.common.offlineSelection(tracks, trackLimit))
}

@Serializable
data class OfflinePlaylistState(
    val playlists: List<OfflinePlaylist> = emptyList(),
    val owned: Map<String, Long> = emptyMap(),
    val budgetMb: Int = 0,
    val removeStale: Boolean = false,
    val message: String = "",
    val attempted: Set<String> = emptySet(),
    val dispatchPending: Boolean = false,
)

/** Saved selections and ownership are independent of Room and the manually pinned offline queue. */
class OfflinePlaylists(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("offline_playlists", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun read(): OfflinePlaylistState {
        val raw = prefs.getString("state", null) ?: "{}"
        decoded?.takeIf { it.first == raw }?.let { return it.second }
        return json.decodeFromString<OfflinePlaylistState>(raw).also { decoded = raw to it }
    }

    private fun write(state: OfflinePlaylistState) {
        val raw = json.encodeToString(state)
        check(prefs.edit().putString("state", raw).commit()) { "Could not save offline playlists." }
        decoded = raw to state
    }

    suspend fun collection(id: String): OfflinePlaylist? = mutation.withLock { read().playlists.firstOrNull { it.id == id } }

    // Both browse ids (VL…) and bare ids have been persisted by older clients.
    internal suspend fun forShortcut(id: String): OfflinePlaylist? = withContext(Dispatchers.IO) {
        mutation.withLock {
            val saved = read().playlists
            saved.firstOrNull { it.id == id } ?: saved.firstOrNull {
                it.id == if (id.startsWith("VL")) id.drop(2) else "VL$id"
            }
        }
    }

    suspend fun replaceRecording(id: String, originalId: String, replacement: Track?, expected: String) = withContext(Dispatchers.IO) {
        mutation.withLock {
            val state = read()
            val old = state.playlists.firstOrNull { it.id == id } ?: error("This collection was removed. Refresh downloads.")
            require(old.revision == expected) { "This collection changed. Refresh before choosing a version." }
            require(old.tracks.any { it.videoId == originalId }) { "This track is no longer in the collection." }
            replacement?.let { require(com.maxrave.common.CatalogItem.validId(com.maxrave.common.CatalogKind.SONG, it.videoId) && it.title.isNotBlank()) }
            val previous = old.replacements[originalId]?.videoId ?: originalId
            val choices = if (replacement == null || replacement.videoId == originalId) old.replacements - originalId else old.replacements + (originalId to replacement)
            val chosenAt = if (originalId in choices) old.replacementChosenAt + (originalId to System.currentTimeMillis()) else old.replacementChosenAt - originalId
            val updated = old.copy(replacements = choices, replacementChosenAt = chosenAt, revision = UUID.randomUUID().toString())
            val all = state.playlists.map { if (it.id == id) updated else it }
            val retained = all.any { list -> list.selectedTracks.any { it.videoId == previous } }
            write(state.copy(playlists = all, owned = if (retained) state.owned else state.owned - previous,
                attempted = state.attempted - previous - (replacement?.videoId ?: originalId)))
        }
        requestRefresh()
    }

    fun observe(): Flow<OfflinePlaylistState> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "state" || key == "cleanup_paused") trySend(Unit)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate().map { withContext(Dispatchers.IO) {
        val state = read()
        if (prefs.getBoolean("cleanup_paused", false)) state.copy(message = "Auto cleanup paused. Switch it off to reset safely.") else state
    } }
        .catch { emit(OfflinePlaylistState(message = "Couldn’t read saved playlists. Try reopening the app.")) }

    suspend fun pin(id: String, title: String, tracks: List<Track>, trackLimit: Int = 0, partial: Boolean = false) = withContext(Dispatchers.IO) {
        require(id.isNotBlank() && id.length <= 512 && title.isNotBlank()) { "Playlist details are unavailable." }
        require(tracks.isNotEmpty() && trackLimit >= 0) { "Choose a playlist with at least one track." }
        require(tracks.all { it.videoId.isNotBlank() && it.title.isNotBlank() }) { "Playlist details are incomplete." }
        mutation.withLock {
            val state = read()
            require(!partial || state.playlists.none { it.id == id && !it.partial }) { "Saved complete music is still available. Retry the playlist details." }
            require(state.playlists.size < 8 || state.playlists.any { it.id == id }) { "You can keep up to eight playlists offline." }
            write(state.copy(playlists = state.playlists.filterNot { it.id == id } +
                OfflinePlaylist(id, title.take(512), tracks, UUID.randomUUID().toString(), trackLimit = trackLimit, partial = partial,
                    replacements = state.playlists.firstOrNull { it.id == id }?.replacements.orEmpty().filterKeys { key -> tracks.any { it.videoId == key } },
                    replacementChosenAt = state.playlists.firstOrNull { it.id == id }?.replacementChosenAt.orEmpty().filterKeys { key -> tracks.any { it.videoId == key } }),
                attempted = state.attempted - tracks.map { it.videoId }.toSet(), message = "Waiting to sync"))
        }
        requestRefresh()
    }

    suspend fun unpin(id: String, preserveIds: Set<String> = emptySet()) = withContext(Dispatchers.IO) {
        val pausedRevision = pause(id)
        mutation.withLock {
            val state = read()
            val removed = state.playlists.firstOrNull { it.id == id }
            require(removed == null || pausedRevision == null || removed.revision == pausedRevision) { "This playlist changed. Try stopping it again." }
            if (removed == null && preserveIds.isEmpty()) return@withLock
            val remaining = state.playlists.filterNot { it.id == id }
            val keepOwned = remaining.flatMap { it.selectedTracks }.mapTo(mutableSetOf()) { it.videoId }
            // Stopping sync keeps the files; relinquish ownership rather than deleting them later.
            val promoted = ((removed?.tracks.orEmpty() + removed?.replacements.orEmpty().values).map { it.videoId }.toSet() + preserveIds) - keepOwned
            write(state.copy(playlists = remaining, owned = if (remaining.isEmpty()) emptyMap() else state.owned - promoted))
        }
        requestRefresh()
    }

    suspend fun setTrackLimit(id: String, limit: Int) {
        require(limit >= 0)
        mutation.withLock {
            val state = read()
            write(state.copy(playlists = state.playlists.map { if (it.id == id)
                it.copy(trackLimit = limit, revision = UUID.randomUUID().toString()) else it }))
        }
        requestRefresh()
    }

    suspend fun retry(id: String) {
        mutation.withLock {
            val state = read(); val target = state.playlists.firstOrNull { it.id == id } ?: return@withLock
            write(state.copy(playlists = state.playlists.map { if (it.id == id)
                it.copy(paused = false, revision = UUID.randomUUID().toString()) else it },
                attempted = state.attempted - target.selectedTracks.map { it.videoId }.toSet()))
        }
        requestRefresh()
    }

    /** Stop this collection's remaining automatic requests; completed, shared and queued audio stays. */
    suspend fun pause(id: String): String? = pause(id, null)

    /** Persist one paused snapshot while confirmed clear owns OfflineDispatch.lock. Completed files and ownership stay intact. */
    internal suspend fun pauseAllForBulkClear() = withContext(Dispatchers.IO) {
        mutation.withLock {
            val state = read()
            write(state.copy(playlists = state.playlists.map {
                it.copy(paused = true, revision = UUID.randomUUID().toString(), message = "Paused")
            }, dispatchPending = false, message = "Downloads paused"))
            suspendScheduling()
        }
    }

    private suspend fun pause(id: String, expectedRevision: String?): String? = withContext(Dispatchers.IO + NonCancellable) {
        mutation.withLock {
            val state = read(); val target = state.playlists.firstOrNull { it.id == id } ?: return@withLock null
            if (expectedRevision != null && (target.revision != expectedRevision || !target.paused)) return@withLock null
            val pausedRevision = UUID.randomUUID().toString()
            write(state.copy(playlists = state.playlists.map { if (it.id == id)
                it.copy(paused = true, revision = pausedRevision) else it }))
            val candidates = target.selectedTracks.map { it.videoId }.toSet().intersect(state.owned.keys)
            if (candidates.isEmpty()) return@withLock pausedRevision
            (context as WearSimpMusicApplication).preparePlaybackCaches()
            val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
            val ready = downloads.completedAudioIds()
            val shared = state.playlists.filter { it.id != id && !it.paused }.flatMap { it.selectedTracks }.mapTo(mutableSetOf()) { it.videoId }
            val pinned = OfflineQueue(context); val revision = pinned.revision()
            val protected = shared + (if (pinned.paused()) emptyList() else pinned.tracks().map { it.videoId }) + ready
            val cancelled = mutableSetOf<String>()
            for (videoId in candidates - protected) {
                withContext(Dispatchers.Main.immediate) {
                    val handler = (context as WearSimpMusicApplication).playbackHandler
                    val queued = handler?.player?.currentMediaItem?.mediaId?.removePrefix(com.maxrave.common.MERGING_DATA_TYPE.VIDEO) == videoId ||
                        handler?.queueData?.value?.data?.listTracks.orEmpty().any { it.videoId == videoId }
                    if (!queued && pinned.revision() == revision) {
                        downloads.removeDownload(videoId)
                        cancelled += videoId
                    }
                }
            }
            if (cancelled.isNotEmpty()) write(read().let { it.copy(owned = it.owned - cancelled) })
            pausedRevision
        }
    }

    internal suspend fun reconcilePausedRequests(pending: Set<String>) {
        val targets = mutation.withLock {
            val state = read()
            state.playlists.filter { it.paused && it.selectedTracks.any { track -> track.videoId in pending && track.videoId in state.owned } }
        }
        targets.forEach { pause(it.id, it.revision) }
    }

    internal suspend fun diskReservations(): Map<String, Long> = mutation.withLock {
        val state = read()
        val wanted = state.playlists.filterNot { it.paused }.flatMap { it.selectedTracks }.mapTo(mutableSetOf()) { it.videoId }
        state.owned.filterKeys { it in wanted }
    }

    internal suspend fun protectedDownloadIds(): Set<String> = mutation.withLock {
        read().playlists.filterNot { it.paused }.flatMap { it.selectedTracks }.mapTo(mutableSetOf()) { it.videoId }
    }

    /** Hold ownership stable while the queue drops requests borrowed from a now-paused collection. */
    internal suspend fun cancelUnneededRequests(queueOwned: Set<String>, queueSelection: Set<String>,
        cancel: suspend (Set<String>) -> Set<String>): Set<String> = mutation.withLock {
        val state = read()
        val active = state.playlists.filterNot { it.paused }.flatMap { it.selectedTracks }.mapTo(mutableSetOf()) { it.videoId }
        val eligible = (queueOwned + state.owned.keys.intersect(queueSelection)) - active
        if (eligible.isEmpty()) return@withLock emptySet()
        val removed = cancel(eligible)
        if (removed.any { it in state.owned }) write(state.copy(owned = state.owned - removed))
        removed
    }

    internal suspend fun hasMoreToDispatch(): Boolean = mutation.withLock { read().dispatchPending }

    internal suspend fun continueDispatchIfNeeded(append: Boolean = false) {
        if (!hasMoreToDispatch()) return
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, if (append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<OfflinePlaylistsWorker>().setConstraints(constraints())
                .setInputData(workDataOf("continuation" to true))
                .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES).build())
    }

    /** Mix generations remain referenced together until the new generation is verified ready. */
    suspend fun mixSnapshot(id: String, title: String, tracks: List<Track>) {
        updateMixSnapshot(id, title, tracks, null, false)
    }

    internal suspend fun tryMixSnapshot(id: String, title: String, tracks: List<Track>, expected: String?): Boolean =
        updateMixSnapshot(id, title, tracks, expected, true)

    private suspend fun updateMixSnapshot(id: String, title: String, tracks: List<Track>, expected: String?, guarded: Boolean): Boolean = withContext(Dispatchers.IO) {
        require(id.matches(Regex("mix_[a-f0-9]{32}")) && tracks.size <= 200)
        mutation.withLock {
            val state = read()
            val old = state.playlists.firstOrNull { it.id == id }
            if (guarded && old?.revision != expected) return@withLock false
            require(state.playlists.size < 8 || old != null) { "The offline playlist limit is reached." }
            val ids = tracks.mapTo(mutableSetOf()) { it.videoId }
            write(state.copy(playlists = state.playlists.filterNot { it.id == id } +
                OfflinePlaylist(id, title, tracks.distinctBy { it.videoId }, UUID.randomUUID().toString(), paused = old?.paused ?: false,
                    replacements = old?.replacements.orEmpty().filterKeys { it in ids },
                    replacementChosenAt = old?.replacementChosenAt.orEmpty().filterKeys { it in ids })))
            true
        }
    }

    /** Retire only auto-owned mix files after a complete replacement, preserving all live references. */
    suspend fun retireMixFiles(ids: Set<String>, collectionId: String? = null) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        mutation.withLock {
            if (prefs.getBoolean("cleanup_paused", false)) return@withLock
            var state = read()
            if (com.maxrave.common.WatchOfflinePolicy.enabled || (collectionId != null && state.playlists.any { it.id == collectionId && it.paused })) return@withLock
            val referenced = state.playlists.flatMap { it.tracks + it.replacements.values }.mapTo(mutableSetOf()) { it.videoId }
            val pinned = OfflineQueue(context)
            val revision = pinned.revision()
            val protected = pinned.tracks().mapTo(mutableSetOf()) { it.videoId }
            val candidates = ids.intersect(state.owned.keys) - referenced - protected
            if (candidates.isEmpty()) return@withLock
            val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
            for (id in candidates) {
                val removed = withContext(Dispatchers.Main.immediate) {
                    val handler = (context as WearSimpMusicApplication).playbackHandler
                    val active = handler?.player?.currentMediaItem?.mediaId?.removePrefix(com.maxrave.common.MERGING_DATA_TYPE.VIDEO) == id ||
                        handler?.queueData?.value?.data?.listTracks.orEmpty().any { it.videoId == id }
                    if (active || pinned.revision() != revision) false else { downloads.removeDownload(id); true }
                }
                if (removed) { state = state.copy(owned = state.owned - id); write(state) }
            }
        }
    }

    suspend fun manualDownload(id: String) = withContext(Dispatchers.IO) {
        mutation.withLock {
            try { val state = read(); if (id in state.owned) write(state.copy(owned = state.owned - id)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                // Preserve manual downloads even if the registry cannot be read or updated.
                prefs.edit().putBoolean("cleanup_paused", true).commit()
            }
        }
    }

    suspend fun settings(budgetMb: Int, removeStale: Boolean) = withContext(Dispatchers.IO) {
        require(budgetMb in offlineSizeLimits)
        mutation.withLock {
            val state = read()
            val reset = !removeStale && prefs.getBoolean("cleanup_paused", false)
            write(state.copy(budgetMb = budgetMb, removeStale = removeStale, owned = if (reset) emptyMap() else state.owned))
            if (reset) check(prefs.edit().remove("cleanup_paused").commit())
        }
        requestRefresh()
    }

    fun suspendScheduling() {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(context).cancelUniqueWork(NOW)
    }

    fun chargingOnly(): Boolean = context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE).getBoolean("charging", true)

    fun observePolicy(): Flow<Boolean> = callbackFlow {
        val policy = context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "charging") trySend(chargingOnly()) }
        policy.registerOnSharedPreferenceChangeListener(listener)
        trySend(chargingOnly())
        awaitClose { policy.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    suspend fun requestRefresh() = withContext(Dispatchers.IO) {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return@withContext
        ensureScheduled()
        if (mutation.withLock { read().playlists.isEmpty() }) return@withContext
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<OfflinePlaylistsWorker>().setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES).build())
    }

    suspend fun ensureScheduled() = withContext(Dispatchers.IO) {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return@withContext
        val state = mutation.withLock { read() }
        if (state.playlists.isEmpty()) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            WorkManager.getInstance(context).cancelUniqueWork(NOW)
        } else {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<OfflinePlaylistsWorker>(6, TimeUnit.HOURS).setConstraints(constraints())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build())
        }
    }

    private fun constraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (chargingOnly()) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(chargingOnly()).setRequiresStorageNotLow(true).build()

    suspend fun play(id: String, handler: MediaPlayerHandler) = withContext(Dispatchers.IO) {
        if (id.startsWith("mix_")) {
            val tracks = OfflineMixes(context).readyTracks(id.removePrefix("mix_"))
            withContext(Dispatchers.Main.immediate) {
                handler.resetSongAndQueue()
                handler.setQueueData(QueueData.Data(tracks, tracks.first(), "wear_offline_mix:$id", "Offline mix", PlaylistType.PLAYLIST, null))
                handler.loadMediaItem(tracks.first(), com.maxrave.common.Config.PLAYLIST_CLICK, 0)
            }
            return@withContext
        }
        check(playReady(id, handler)) { "No verified offline tracks are ready yet." }
    }

    internal suspend fun playReady(id: String, handler: MediaPlayerHandler): Boolean = withContext(Dispatchers.IO) {
        mutation.withLock {
            val playlist = read().playlists.firstOrNull { it.id == id } ?: return@withLock false
            val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
            val ready = downloads.verifiedForPlayback()
            val tracks = playlist.selectedTracks.filter { it.videoId in ready }
            if (tracks.isEmpty()) return@withLock false
            withContext(Dispatchers.Main.immediate) {
                handler.resetSongAndQueue()
                handler.setQueueData(QueueData.Data(tracks, tracks.first(), "wear_offline_playlist:$id", playlist.title, PlaylistType.PLAYLIST, null))
                handler.loadMediaItem(tracks.first(), com.maxrave.common.Config.PLAYLIST_CLICK, 0)
            }
            true
        }
    }

    suspend fun sync(refreshMetadata: Boolean = true): Boolean = synchronization.withLock syncLock@ {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return@syncLock true
        val initial = mutation.withLock { read() }
        if (initial.playlists.isEmpty()) return@syncLock true
        val repo: PlaylistRepository = GlobalContext.get().get()
        var refreshFailed = false
        for (playlist in initial.playlists) {
            if (!refreshMetadata || playlist.id.startsWith("mix_") || playlist.id.startsWith("album_") || playlist.paused || playlist.partial) continue
            var failureMessage = "Couldn’t refresh. Keeping saved music."
            try {
                val (refreshedTitle, refreshedTracks) = if (playlist.id.startsWith("local_")) {
                    val local: com.maxrave.domain.repository.LocalPlaylistRepository = GlobalContext.get().get()
                    val id = playlist.id.removePrefix("local_").toLong()
                    val entity = local.getAllLocalPlaylists().first().firstOrNull { it.id == id } ?: error("Playlist removed")
                    val tracks = local.getFullPlaylistTracks(id).map { it.toTrack() }
                    check(tracks.size == entity.tracks.orEmpty().size) { "Incomplete local playlist" }
                    entity.title to tracks
                } else {
                    val result = withTimeoutOrNull(60_000) { repo.getFullPlaylistData(playlist.id).first() } ?: error("Refresh timed out")
                    val full = (result as? Resource.Success)?.data ?: error("Playlist unavailable")
                    check(full.isComplete) { "Incomplete playlist metadata" }
                    full.title to full.tracks
                }
                require(refreshedTracks.all { it.videoId.isNotBlank() && it.title.isNotBlank() })
                mutation.withLock {
                    val state = read()
                    write(state.copy(playlists = state.playlists.map {
                        if (it.id == playlist.id && it.revision == playlist.revision)
                            it.copy(title = refreshedTitle.take(512), tracks = refreshedTracks, replacements = it.replacements.filterKeys { key -> refreshedTracks.any { track -> track.videoId == key } }, replacementChosenAt = it.replacementChosenAt.filterKeys { key -> refreshedTracks.any { track -> track.videoId == key } }, updatedAt = System.currentTimeMillis(), message = "Up to date") else it
                    }))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                refreshFailed = true
                mutation.withLock {
                    val state = read()
                    write(state.copy(playlists = state.playlists.map {
                        if (it.id == playlist.id && it.revision == playlist.revision)
                            it.copy(message = failureMessage) else it
                    }))
                }
            }
        }
        OfflineDispatch.lock.withLock {
        mutation.withLock commitLock@ {
            var state = read()
            if (state.playlists.isEmpty()) return@commitLock
            val app = context as WearSimpMusicApplication
            app.preparePlaybackCaches()
            val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
            val songs: SongRepository = GlobalContext.get().get()
            val inventory = downloads.audioDownloadInventory()
            val ready = downloads.completedAudioIds()
            val tracks = state.playlists.filterNot { it.paused }.flatMap { it.selectedTracks }.distinctBy { it.videoId }
            val estimates = tracks.associate { it.videoId to estimatedOfflineBytes(OfflineTrackEstimate(it.videoId, it.title, it.durationSeconds)) }
            val activeIds = withContext(Dispatchers.Main.immediate) {
                val handler = app.playbackHandler
                handler?.queueData?.value?.data?.listTracks.orEmpty().mapTo(mutableSetOf()) { it.videoId }.apply {
                    handler?.player?.currentMediaItem?.mediaId?.removePrefix(com.maxrave.common.MERGING_DATA_TYPE.VIDEO)?.let(::add)
                }
            }
            val pinned = OfflineQueue(context)
            val pinnedRevision = pinned.revision()
            val pausedIds = state.playlists.filter { it.paused }.flatMap { it.tracks + it.replacements.values }.mapTo(mutableSetOf()) { it.videoId }
            val protected = pinned.tracks().mapTo(mutableSetOf()) { it.videoId } + activeIds + pausedIds
            val reserved = state.owned.mapValues { (id, estimate) ->
                val file = inventory[id]
                if (id in ready && file != null) file.bytes else maxOf(file?.contentLength ?: 0, estimate)
            }
            val failedAttempted = inventory.filter { (id, file) -> file.state == DownloadHandler.STATE_FAILED && id in state.attempted }.keys
            val otherReservations = pinned.diskReservations()
            val window = offlineDispatchWindow(inventory, ready, state.owned.filterKeys { it in estimates }, otherReservations)
            val busy = inventory.filterValues { it.state in activeDownloadStates }.keys + ready + failedAttempted + window.borrowed
            val required = tracks.sortedBy { if (it.videoId in window.replay) 0 else 1 }
                .map { OfflineTrackEstimate(it.videoId, it.title, it.durationSeconds) }
            val cleanup = planOfflinePlaylists(required, state.owned, inventory.keys, busy, protected, reserved,
                offlineBudgetBytes(state.budgetMb), state.removeStale && !prefs.getBoolean("cleanup_paused", false))
            val removed = mutableSetOf<String>()
            for (id in cleanup.removeIds) {
                withContext(Dispatchers.Main.immediate) {
                    val handler = app.playbackHandler
                    val queued = handler?.player?.currentMediaItem?.mediaId?.removePrefix(com.maxrave.common.MERGING_DATA_TYPE.VIDEO) == id ||
                        handler?.queueData?.value?.data?.listTracks.orEmpty().any { it.videoId == id }
                    if (!queued && pinned.revision() == pinnedRevision) { downloads.removeDownload(id); removed += id }
                }
            }
            state = state.copy(owned = state.owned - removed)
            val space = offlineDownloadSpace(inventory, ready, estimates,
                mergeOfflineReservations(state.owned.filterKeys { it in estimates }, otherReservations))
            val plan = planOfflinePlaylists(required, state.owned, inventory.keys, busy, protected, reserved,
                offlineBudgetBytes(state.budgetMb), false,
                storageBytes = StatFs(context.filesDir.absolutePath).availableBytes - OfflineDispatch.FREE_RESERVE,
                storageReservations = space.reservations, remainingBytes = space.remaining, maxDownloads = window.slots,
                pendingRequests = window.replay, maxNewDownloads = window.newSlots)
            val awaitingReservations = plan.waitsForReservations(inventory)
            val byId = tracks.associateBy { it.videoId }
            state = state.copy(owned = plan.ownedEstimates, dispatchPending = plan.batchPending || awaitingReservations,
                attempted = state.attempted.intersect(estimates.keys + state.owned.keys), message = "Preparing download requests…")
            // Reserve the complete batch before dispatch, so an interrupted command can be replayed.
            write(state)
            val dispatched = mutableSetOf<String>()
            try {
                for (id in plan.downloadIds) {
                    val track = byId.getValue(id)
                    if (songs.getSongById(id).first() == null) songs.insertSong(track.toSongEntity()).first()
                    downloads.downloadTrack(id, track.title, track.thumbnails?.lastOrNull()?.url.orEmpty(), audioOnly = true, automatic = true)
                    dispatched += id
                }
            } finally {
                write(state.copy(attempted = state.attempted + dispatched, message = when {
                    awaitingReservations -> "Waiting for current downloads to finish…"
                    plan.storageBlocked -> "Low storage. Free space and retry."
                    plan.budgetBlocked -> "Auto-download budget reached. Raise it or choose No limit."
                    plan.batchPending -> "Preparing more downloads…"
                    refreshFailed -> "Some playlists couldn’t refresh. Saved music is still available."
                    state.playlists.all { it.paused } -> "Downloads paused"
                    chargingOnly() -> "Downloads wait for Wi-Fi and charging"
                    else -> "Download requests sent"
                }))
            }
        }
        }
        !refreshFailed
    }

    companion object {
        @Volatile private var decoded: Pair<String, OfflinePlaylistState>? = null
        private val mutation = Mutex()
        private val synchronization = Mutex()
        private const val PERIODIC = "watch-offline-playlists-periodic"
        private const val NOW = "watch-offline-playlists-refresh"
        fun trimMemory() { decoded = null }
    }
}

class OfflinePlaylistsWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        val store = OfflinePlaylists(applicationContext)
        (applicationContext as WearSimpMusicApplication).restoreDownloadService()
        var first = true
        var refreshed = true
        val finished = refillOfflineBatches {
            refreshed = store.sync(refreshMetadata = first && runAttemptCount == 0 && !inputData.getBoolean("continuation", false)) && refreshed
            first = false
            !store.hasMoreToDispatch()
        }
        if (!finished) { store.continueDispatchIfNeeded(append = true); Result.success() }
        else if (refreshed) Result.success()
        else if (runAttemptCount < 3) Result.retry() else Result.failure()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { if (runAttemptCount < 3) Result.retry() else Result.failure() }
}
