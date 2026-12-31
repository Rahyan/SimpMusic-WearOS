package com.maxrave.simpmusic.wear.offline

import android.content.Context
import android.os.StatFs
import androidx.work.*
import com.maxrave.common.Config
import com.maxrave.common.WatchOfflinePack
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toSongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.TimeUnit

/** One pinned queue with bounded, replayable download batches and verified ready files. */
class OfflineQueue(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("offline_queue", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private fun allTracks(): List<Track> {
        val raw = prefs.getString("tracks", "[]")!!
        decoded?.takeIf { it.first == raw }?.let { return it.second }
        return runCatching { json.decodeFromString<List<Track>>(raw) }.getOrDefault(emptyList()).also { decoded = raw to it }
    }
    fun sourceTracks(): List<Track> = com.maxrave.common.offlineSelection(allTracks(), trackLimit())
    fun replacements(): Map<String, Track> = runCatching { json.decodeFromString<Map<String, Track>>(prefs.getString("replacements", "{}")!!) }.getOrDefault(emptyMap())
    fun tracks(): List<Track> { val choices = replacements(); return sourceTracks().map { choices[it.videoId] ?: it } }

    suspend fun replaceRecording(originalId: String, replacement: Track?, expected: String) = withContext(Dispatchers.IO) {
        mutation.withLock {
            require(revision() == expected && allTracks().any { it.videoId == originalId }) { "The saved queue changed. Refresh downloads." }
            replacement?.let { require(com.maxrave.common.CatalogItem.validId(com.maxrave.common.CatalogKind.SONG, it.videoId) && it.title.isNotBlank()) }
            val old = replacements(); val previous = old[originalId]?.videoId ?: originalId
            val next = if (replacement == null || replacement.videoId == originalId) old - originalId else old + (originalId to replacement)
            check(prefs.edit().putString("replacements", json.encodeToString(next)).putString("revision", UUID.randomUUID().toString())
                .putString("reservations", json.encodeToString(reservations() - previous))
                .putStringSet("attempted", prefs.getStringSet("attempted", emptySet()).orEmpty() - previous - (replacement?.videoId ?: originalId)).commit())
            if (!paused()) enqueue(revision(), true)
        }
    }
    fun trackLimit() = prefs.getInt("track_limit", 0).coerceAtLeast(0)
    fun budgetMb() = prefs.getInt("budget_mb", 0).coerceAtLeast(0)
    fun paused() = prefs.getBoolean("paused", false)
    private fun reservations(): Map<String, Long> = json.decodeFromString(prefs.getString("reservations", "{}")!!)
    internal fun diskReservations(): Map<String, Long> = if (paused()) emptyMap() else reservations()
    fun revision(): String = prefs.getString("revision", "").orEmpty()
    fun chargingOnly(): Boolean = context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE)
        .getBoolean("charging", prefs.getBoolean("charging", true))
    fun message(value: String) { check(prefs.edit().putString("message", value).commit()) }
    suspend fun <T> withRevision(expected: String, block: suspend () -> T): T? = mutation.withLock {
        if (revision() != expected) null else block()
    }
    suspend fun prepare(tracks: List<Track>, chargingOnly: Boolean, limit: Int = trackLimit(), budgetMb: Int = budgetMb()) = withContext(Dispatchers.IO) {
        mutation.withLock {
            com.maxrave.common.validateOfflineQueue(tracks.map { com.maxrave.common.OfflineTrackEstimate(it.videoId, it.title, it.durationSeconds) })
            require(limit >= 0 && budgetMb in offlineSizeLimits)
            val choices = replacements()
            val selected = com.maxrave.common.offlineSelection(tracks, limit).mapTo(mutableSetOf()) { choices[it.videoId]?.videoId ?: it.videoId }
            cancelPending(selected)
            val next = UUID.randomUUID().toString()
            check(prefs.edit().putString("tracks", json.encodeToString(tracks)).putString("revision", next)
                .putInt("track_limit", limit).putInt("budget_mb", budgetMb).putBoolean("paused", false)
                .putString("replacements", json.encodeToString(replacements().filterKeys { key -> tracks.any { it.videoId == key } }))
                .putString("reservations", json.encodeToString(reservations().filterKeys { it in selected }))
                .putStringSet("attempted", emptySet()).putBoolean("charging", chargingOnly)
                .putString("message", if (chargingOnly) "Downloads wait for Wi-Fi and charging" else "Preparing download requests…").commit())
            updateDownloadPolicy(chargingOnly)
            enqueue(next, true)
        }
    }
    suspend fun retry(chargingOnly: Boolean) = withContext(Dispatchers.IO) {
        mutation.withLock {
            require(tracks().isNotEmpty()) { "Prepare an offline queue first." }
            val next = UUID.randomUUID().toString()
            check(prefs.edit().putString("revision", next).putBoolean("paused", false).putStringSet("attempted", emptySet())
                .putBoolean("charging", chargingOnly).putString("message", "Preparing download requests…").commit())
            updateDownloadPolicy(chargingOnly)
            enqueue(next, true)
        }
    }
    suspend fun configure(limit: Int? = null, budgetMb: Int? = null) = withContext(Dispatchers.IO) {
        require((limit == null || limit >= 0) && (budgetMb == null || budgetMb in offlineSizeLimits))
        mutation.withLock {
            val nextLimit = limit ?: trackLimit()
            val nextBudget = budgetMb ?: this@OfflineQueue.budgetMb()
            val choices = replacements()
            val selected = com.maxrave.common.offlineSelection(allTracks(), nextLimit).mapTo(mutableSetOf()) { choices[it.videoId]?.videoId ?: it.videoId }
            cancelPending(selected)
            val next = UUID.randomUUID().toString()
            check(prefs.edit().putInt("track_limit", nextLimit).putInt("budget_mb", nextBudget).putString("revision", next)
                .putString("reservations", json.encodeToString(reservations().filterKeys { it in selected }))
                .putStringSet("attempted", emptySet()).commit())
            if (!paused()) enqueue(next, true)
        }
    }
    private suspend fun pauseLocked() {
        check(prefs.edit().putBoolean("paused", true).putString("revision", UUID.randomUUID().toString()).commit())
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        cancelPending(emptySet())
    }
    suspend fun pause() = withContext(Dispatchers.IO) { mutation.withLock { pauseLocked() } }

    /** Confirmed clear owns OfflineDispatch.lock; the manager will remove every request, so no per-file reconciliation is needed. */
    internal suspend fun pauseForBulkClear() = withContext(Dispatchers.IO) {
        mutation.withLock {
            check(prefs.edit().putBoolean("paused", true).putString("revision", UUID.randomUUID().toString())
                .putString("message", "Downloads paused").commit())
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }
    }
    internal suspend fun reconcilePausedRequests(pending: Set<String>) = withContext(Dispatchers.IO) {
        mutation.withLock {
            if (paused() && reservations().keys.any { it in pending }) pauseLocked()
        }
    }
    suspend fun clear() = withContext(Dispatchers.IO) {
        mutation.withLock {
            pauseLocked()
            check(prefs.edit().putString("tracks", "[]").putString("replacements", "{}").putString("reservations", "{}").putStringSet("attempted", emptySet())
                .putString("revision", UUID.randomUUID().toString()).commit())
        }
    }
    /** An explicit individual download must not later be cancelled with this queue. */
    suspend fun manualDownload(id: String) = mutation.withLock {
        check(prefs.edit().putString("reservations", json.encodeToString(reservations() - id)).commit())
    }
    private suspend fun cancelPending(keep: Set<String>) = withContext(NonCancellable) {
        val cancelled = OfflinePlaylists(context).cancelUnneededRequests(reservations().keys - keep,
            tracks().mapTo(mutableSetOf()) { it.videoId } - keep) { candidates ->
            (context as com.maxrave.simpmusic.wear.WearSimpMusicApplication).preparePlaybackCaches()
            val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
            val ready = downloads.completedAudioIds()
            val removed = mutableSetOf<String>()
            for (id in candidates - ready) withContext(Dispatchers.Main.immediate) {
                val handler = (context as com.maxrave.simpmusic.wear.WearSimpMusicApplication).playbackHandler
                val current = handler?.player?.currentMediaItem?.mediaId?.removePrefix(com.maxrave.common.MERGING_DATA_TYPE.VIDEO)
                if (current != id && handler?.queueData?.value?.data?.listTracks.orEmpty().none { it.videoId == id }) {
                    downloads.removeDownload(id)
                    removed += id
                }
            }
            removed
        }
        if (cancelled.isNotEmpty()) check(prefs.edit().putString("reservations", json.encodeToString(reservations() - cancelled)).commit())
    }
    private suspend fun updateDownloadPolicy(chargingOnly: Boolean) {
        (context as com.maxrave.simpmusic.wear.WearSimpMusicApplication).preparePlaybackCaches()
        val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
        downloads.setWatchDownloadPolicy(chargingOnly)
    }
    fun suspendScheduling() { WorkManager.getInstance(context).cancelUniqueWork(WORK) }

    fun ensureScheduled(replace: Boolean = false) {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return
        if (!paused() && allTracks().isNotEmpty()) enqueue(revision(), replace)
    }
    private fun request(revision: String): OneTimeWorkRequest {
        val constraints = Constraints.Builder().setRequiredNetworkType(if (chargingOnly()) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(chargingOnly()).setRequiresStorageNotLow(true).build()
        return OneTimeWorkRequestBuilder<OfflineQueueWorker>().setInputData(workDataOf("revision" to revision))
            .setConstraints(constraints).setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES).build()
    }
    private fun enqueue(revision: String, replace: Boolean) {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request(revision))
    }
    internal suspend fun continueDispatch(expected: String) = mutation.withLock {
        if (revision() == expected && !paused()) {
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request(expected))
        }
    }
    suspend fun readyTracks(handler: DownloadHandler): List<Track> {
        val ready = handler.completedAudioIds()
        return tracks().filter { it.videoId in ready }
    }
    suspend fun status(handler: DownloadHandler): WatchOfflinePack = mutation.withLock {
        val tracks = tracks(); val readyIds = handler.completedAudioIds(); val inventory = handler.audioDownloadInventory()
        val ready = tracks.filter { it.videoId in readyIds }
        val failed = tracks.count { inventory[it.videoId]?.state == DownloadHandler.STATE_FAILED }
        val active = tracks.count { inventory[it.videoId]?.state == DownloadHandler.STATE_DOWNLOADING && it.videoId !in readyIds }
        val storedMessage = prefs.getString("message", "Waiting for downloads").orEmpty()
        WatchOfflinePack(revision(), tracks.size, ready.size,
            ready.sumOf { (it.durationSeconds ?: 0).coerceAtLeast(0).toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            chargingOnly(), when {
                tracks.isEmpty() -> "Prepare a queue to listen without your phone."
                ready.size == tracks.size -> "Ready to go"
                paused() -> "Paused. Completed files stay available."
                storedMessage.startsWith("Low storage") || storedMessage.startsWith("Queue size limit") -> storedMessage
                failed > 0 -> "$failed downloads need retrying"
                else -> storedMessage
            }, active = active, failed = failed, paused = paused(), trackLimit = trackLimit(), budgetMb = budgetMb(), sourceTotal = allTracks().size)
    }
    internal suspend fun dispatch(expected: String): Boolean = OfflineDispatch.lock.withLock {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return@withLock true
        mutation.withLock dispatchLock@ {
            if (revision() != expected || paused()) return@dispatchLock true
            (context as com.maxrave.simpmusic.wear.WearSimpMusicApplication).preparePlaybackCaches()
            val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
            val songs: SongRepository = GlobalContext.get().get()
            val tracks = tracks().distinctBy { it.videoId }; val byId = tracks.associateBy { it.videoId }
            val ready = downloads.completedAudioIds(); val inventory = downloads.audioDownloadInventory()
            val attempted = prefs.getStringSet("attempted", emptySet()).orEmpty().toSet()
            val estimates = tracks.associate { it.videoId to com.maxrave.common.estimatedOfflineBytes(com.maxrave.common.OfflineTrackEstimate(it.videoId, it.title, it.durationSeconds)) }
            val existing = reservations()
            val otherReservations = OfflinePlaylists(context).diskReservations()
            val window = offlineDispatchWindow(inventory, ready, existing, otherReservations)
            val space = offlineDownloadSpace(inventory, ready, estimates, mergeOfflineReservations(existing, otherReservations))
            val busy = ready + window.borrowed + inventory.filter { (id, file) -> file.state in activeDownloadStates ||
                (file.state == DownloadHandler.STATE_FAILED && id in attempted) }.keys
            val plan = com.maxrave.common.planOfflinePlaylists(
                tracks.sortedBy { if (it.videoId in window.replay) 0 else 1 }
                    .map { com.maxrave.common.OfflineTrackEstimate(it.videoId, it.title, it.durationSeconds) }, existing, inventory.keys,
                busy, emptySet(), existing.mapValues { (id, estimate) -> if (id in ready) inventory[id]?.bytes ?: estimate else maxOf(inventory[id]?.contentLength ?: 0, estimate) },
                offlineBudgetBytes(budgetMb()), false,
                storageBytes = StatFs(context.filesDir.absolutePath).availableBytes - OfflineDispatch.FREE_RESERVE,
                storageReservations = space.reservations, remainingBytes = space.remaining,
                maxDownloads = window.slots, pendingRequests = window.replay, maxNewDownloads = window.newSlots)
            val awaitingReservations = plan.waitsForReservations(inventory)
            check(prefs.edit().putString("reservations", json.encodeToString(plan.ownedEstimates)).commit())
            val dispatched = mutableSetOf<String>()
            try {
                for (id in plan.downloadIds) {
                    val track = byId.getValue(id)
                    if (songs.getSongById(id).first() == null) songs.insertSong(track.toSongEntity()).first()
                    // Explicitly pin these files without firing the individual-download cancellation callback.
                    OfflinePlaylists(context).manualDownload(id)
                    downloads.downloadTrack(id, track.title, track.thumbnails?.lastOrNull()?.url.orEmpty(), audioOnly = true, automatic = true)
                    dispatched += id
                }
            } finally {
                check(prefs.edit().putStringSet("attempted", attempted + dispatched).putString("message", when {
                    awaitingReservations -> "Waiting for current downloads to finish…"
                    plan.storageBlocked -> "Low storage. Free space and retry."
                    plan.budgetBlocked -> "Queue size limit reached. Raise it or choose No limit."
                    plan.batchPending -> "Preparing more downloads…"
                    chargingOnly() -> "Downloads wait for Wi-Fi and charging"
                    else -> "Download requests sent"
                }).commit())
            }
            !plan.batchPending && !awaitingReservations
        }
    }
    suspend fun play(handler: MediaPlayerHandler) = mutation.withLock {
        val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
        val ready = withContext(Dispatchers.IO) {
            val verified = downloads.verifiedForPlayback()
            tracks().filter { it.videoId in verified }
        }
        require(ready.isNotEmpty()) { "No verified offline tracks are ready yet." }
        withContext(Dispatchers.Main.immediate) {
            handler.resetSongAndQueue()
            handler.setQueueData(QueueData.Data(ready, ready.first(), "wear_offline_queue", "Offline queue", PlaylistType.PLAYLIST, null))
            handler.loadMediaItem(ready.first(), Config.PLAYLIST_CLICK, 0)
        }
    }
    companion object {
        private val mutation = Mutex()
        @Volatile private var decoded: Pair<String, List<Track>>? = null
        private const val WORK = "watch-offline-queue"
        fun trimMemory() { decoded = null }
    }
}

class OfflineQueueWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val store = OfflineQueue(applicationContext)
        val expected = inputData.getString("revision") ?: return Result.failure()
        return try {
            if (store.revision() != expected || store.paused()) return Result.success()
            (applicationContext as com.maxrave.simpmusic.wear.WearSimpMusicApplication).restoreDownloadService()
            if (!refillOfflineBatches { store.dispatch(expected) }) store.continueDispatch(expected)
            Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            store.withRevision(expected) { store.message("Couldn’t schedule all downloads · Retry") }
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}

fun WatchOfflinePack.toJson(): JSONObject = JSONObject().put("revision", revision).put("total", total).put("ready", ready)
    .put("readySeconds", readySeconds).put("chargingOnly", chargingOnly).put("message", message)
    .put("active", active).put("failed", failed).put("paused", paused).put("trackLimit", trackLimit).put("budgetMb", budgetMb)
    .put("sourceTotal", sourceTotal)
