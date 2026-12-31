package com.maxrave.simpmusic.wear.offline

import android.content.Context
import androidx.work.*
import com.maxrave.common.*
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class OfflineMix(
    val id: String, val title: String, val artists: List<String>, val minutes: Int, val budgetMb: Int,
    val revision: String, val tracks: List<Track> = emptyList(), val pending: List<Track> = emptyList(),
    val retired: List<String> = emptyList(), val requestedAt: Long = 0, val builtFor: Long = -1,
    val day: Long = -1, val message: String = "Waiting for Wi-Fi and charging", val skipped: Int = 0,
)

data class OfflineMixStatus(val mix: OfflineMix, val preparingReady: Int, val playableCount: Int, val message: String, val availableSeconds: Int)

/** Publish verified audio once downloads settle, keeping the old selection while transfers are active. */
class OfflineMixes(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("offline_artist_mixes", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun read(): List<OfflineMix> = json.decodeFromString(prefs.getString("mixes", "[]")!!)
    private fun write(value: List<OfflineMix>) { check(prefs.edit().putString("mixes", json.encodeToString(value)).commit()) }
    suspend fun list(): List<OfflineMix> = lock.withLock { read() }

    suspend fun save(payload: JSONObject): OfflineMix {
        val id = payload.getString("id")
        val title = payload.getString("title").trim()
        val artists = payload.getString("artists").split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val minutes = payload.getInt("minutes"); val budget = payload.getInt("budgetMb")
        require(id.matches(Regex("[a-f0-9]{32}")) && title.length in 1..80 && artists.size in 1..3 && artists.all { it.length <= 80 }) { "Choose a name and one to three artists." }
        require(minutes in setOf(30, 60, 90) && budget in setOf(0, 64, 128, 256)) { "Choose a supported mix length and size." }
        val result = lock.withLock {
            val all = read(); val old = all.firstOrNull { it.id == id }
            require(old != null || all.size < 3) { "You can prepare up to three mixes." }
            if (old != null && payload.optString("revision").isEmpty() && old.title == title && old.artists == artists && old.minutes == minutes && old.budgetMb == budget) return@withLock old
            require(old == null || old.revision == payload.optString("revision")) { "The mix changed. Refresh before saving." }
            val next = OfflineMix(id, title, artists, minutes, budget, UUID.randomUUID().toString(), tracks = old?.tracks.orEmpty(),
                retired = (old?.retired.orEmpty() + old?.pending.orEmpty().map { it.videoId }).distinct().takeLast(1000), requestedAt = System.currentTimeMillis())
            write(all.filterNot { it.id == id } + next); next
        }
        schedule(true)
        return result
    }

    suspend fun remove(id: String, revision: String) {
        lock.withLock {
            val all = read(); val old = all.firstOrNull { it.id == id } ?: return@withLock
            require(old.revision == revision) { "The mix changed. Refresh before removing it." }
            OfflinePlaylists(context).unpin("mix_$id", old.retired.toSet())
            write(all.filterNot { it.id == id })
        }
        schedule(false)
    }

    suspend fun requestRefresh(id: String) {
        lock.withLock {
            val all = read(); require(all.any { it.id == id }) { "This mix no longer exists." }
            write(all.map { if (it.id == id) it.copy(revision = UUID.randomUUID().toString(), requestedAt = System.currentTimeMillis(),
                pending = emptyList(), retired = (it.retired + it.pending.map { t -> t.videoId }).distinct().takeLast(1000),
                message = "Waiting for Wi-Fi and charging", skipped = 0) else it })
        }
        schedule(true)
    }

    fun suspendScheduling() {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(context).cancelUniqueWork(NOW)
    }

    suspend fun schedule(now: Boolean) {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return
        val manager = WorkManager.getInstance(context)
        if (list().isEmpty()) { manager.cancelUniqueWork(PERIODIC); manager.cancelUniqueWork(NOW); return }
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true).setRequiresStorageNotLow(true).build()
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<OfflineMixWorker>(6, TimeUnit.HOURS).setConstraints(constraints).build())
        if (now) manager.enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<OfflineMixWorker>().setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build())
    }

    private suspend fun completed(): Set<String> {
        (context as WearSimpMusicApplication).preparePlaybackCaches()
        val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
        return downloads.verifiedForPlayback()
    }

    private data class MixDownloads(val ready: Set<String>, val failed: Set<String>, val failureTimes: Map<String, Long> = emptyMap())

    private suspend fun downloadState(): MixDownloads {
        val ready = completed()
        val downloads: DownloadHandler = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get() }
        val failures = downloads.audioDownloadInventory().filterValues { it.state == DownloadHandler.STATE_FAILED }
        return MixDownloads(ready, failures.keys, failures.mapValues { it.value.updateTimeMs })
    }

    private suspend fun mappedState(id: String, raw: MixDownloads): MixDownloads =
        mappedState(OfflinePlaylists(context).collection("mix_$id"), raw)

    private fun mappedState(snapshot: OfflinePlaylist?, raw: MixDownloads): MixDownloads {
        val choices = snapshot?.replacements.orEmpty()
        val chosenAt = snapshot?.replacementChosenAt.orEmpty()
        return MixDownloads((raw.ready - choices.keys) + choices.filterValues { it.videoId in raw.ready }.keys,
            (raw.failed - choices.keys) + choices.filter { (original, replacement) ->
                replacement.videoId in raw.failed && (raw.failureTimes[replacement.videoId] ?: 0) >= (chosenAt[original] ?: 0)
            }.keys, raw.failureTimes)
    }

    private suspend fun finishPending(id: String, state: MixDownloads? = null): OfflineMix {
        val raw = state ?: downloadState()
        val snapshots = OfflinePlaylists(context)
        var retired = emptySet<String>()
        val result = lock.withLock {
            val all = read(); val mix = all.firstOrNull { it.id == id } ?: error("This mix no longer exists.")
            retired = mix.retired.toSet()
            val snapshot = snapshots.collection("mix_$id")
            if (com.maxrave.common.WatchOfflinePolicy.enabled || snapshot?.paused == true) {
                retired = emptySet()
                return@withLock mix
            }
            val downloads = mappedState(snapshot, raw)
            val selection = completedMixSelection(mix.pending.map { it.videoId }, downloads.ready, downloads.failed)
                ?: return@withLock mix
            // If every new recording failed, preserve the previous generation and allow the next refresh.
            val nextTracks = mix.pending.filter { it.videoId in selection.ids }.ifEmpty { mix.tracks }
            val nextIds = nextTracks.mapTo(mutableSetOf()) { it.videoId }
            val retiredOriginals = (mix.retired + mix.tracks.map { it.videoId } + mix.pending.map { it.videoId }).toSet() - nextIds
            val nextRetired = retiredOriginals + retiredOriginals.mapNotNull { snapshot?.replacements?.get(it)?.videoId }
            // Keep retirement intent durable across process death and while old music is queued.
            val message = when {
                selection.ids.isEmpty() && nextTracks.isNotEmpty() -> "Couldn’t download this selection. Saved music is still available."
                selection.ids.isEmpty() -> "No tracks could download. Refresh the mix to try another selection."
                selection.skipped > 0 -> "Ready · ${selection.skipped} unavailable ${if (selection.skipped == 1) "track" else "tracks"} skipped"
                else -> "Ready to go"
            }
            val next = mix.copy(tracks = nextTracks, pending = emptyList(), retired = nextRetired.toList().takeLast(1000),
                message = message, skipped = selection.skipped)
            // Hold the mix mutation lock through the offline snapshot update to prevent stale generations.
            if (!snapshots.tryMixSnapshot("mix_$id", next.title, next.tracks, snapshot?.revision)) return@withLock mix
            retired = nextRetired
            write(all.map { if (it.id == id) next else it }); next
        }
        if (retired.isNotEmpty()) OfflinePlaylists(context).retireMixFiles(retired, "mix_$id")
        return result
    }

    suspend fun readyTracks(id: String): List<Track> {
        val downloads = downloadState(); val mix = finishPending(id, downloads)
        return playableTracks(mix, downloads.ready).also { require(it.isNotEmpty()) { "No verified music is ready in this mix yet. Check its status in the companion." } }
    }

    private suspend fun playableTracks(mix: OfflineMix, ready: Set<String>): List<Track> {
        val mapped = mappedState(mix.id, MixDownloads(ready, emptySet()))
        val ids = playableMixIds(mix.tracks.map { it.videoId }, mix.pending.map { it.videoId }, mapped.ready).toSet()
        val selected = (mix.tracks + mix.pending).distinctBy { it.videoId }.filter { it.videoId in ids }
        return OfflinePlaylists(context).collection("mix_${mix.id}")?.effective(selected) ?: selected
    }

    suspend fun status(): List<OfflineMixStatus> {
        val entries = list()
        if (entries.isEmpty()) return emptyList()
        val downloads = downloadState()
        val ready = downloads.ready
        val downloadMessage = OfflinePlaylists(context).observe().first().message.takeIf {
            it.startsWith("Low storage") || it.startsWith("Auto-download budget") || it.startsWith("Auto cleanup paused")
        }
        return entries.map { entry ->
            val mix = finishPending(entry.id, downloads)
            val effective = mappedState(entry.id, downloads)
            val message = when {
                com.maxrave.common.WatchOfflinePolicy.enabled -> "Offline mode · refreshes paused"
                OfflinePlaylists(context).collection("mix_${mix.id}")?.paused == true -> "Paused. Saved music stays available."
                mix.pending.isNotEmpty() && downloadMessage != null -> downloadMessage
                mix.pending.any { it.videoId in effective.failed } -> "Some tracks couldn’t download. Finishing the remaining tracks."
                mix.pending.isEmpty() && mix.tracks.any { it.videoId !in effective.ready } -> "Some saved files are missing. Refresh the mix to prepare them again."
                else -> mix.message
            }
            val playable = playableTracks(mix, ready)
            OfflineMixStatus(mix, (if (mix.pending.isNotEmpty()) mix.pending else mix.tracks).count { it.videoId in effective.ready },
                playable.size, message, playable.sumOf { it.durationSeconds ?: 0 })
        }
    }

    suspend fun refresh(): Boolean = refreshLock.withLock {
        if (com.maxrave.common.WatchOfflinePolicy.enabled) return@withLock true
        var waiting = false
        for (entry in list()) {
            try {
                if (OfflinePlaylists(context).collection("mix_${entry.id}")?.paused == true) continue
                val mix = finishPending(entry.id)
                if (mix.pending.isNotEmpty()) {
                    OfflinePlaylists(context).retireMixFiles(mix.retired.toSet(), "mix_${mix.id}")
                    waiting = true; continue
                }
                val today = LocalDate.now().toEpochDay()
                if (mix.day == today && mix.builtFor == mix.requestedAt) continue
                val search: SearchRepository = GlobalContext.get().get()
                val pool = mutableListOf<Pair<Int, Track>>()
                for ((group, artist) in mix.artists.withIndex()) {
                    val result = withTimeout(15_000) { search.getSearchDataSong(artist).first() }
                    val songs = (result as? Resource.Success)?.data ?: error("Artist search failed")
                    pool += songs.map { group to it.toTrack() }.filter { (_, track) ->
                        track.artists.orEmpty().any { it.name.isNotBlank() && (it.name.contains(artist, true) || artist.contains(it.name, true)) }
                    }
                }
                val quality = DownloadAudioQuality.fromWire(context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE)
                    .getString(DownloadAudioQuality.KEY, null))
                val selection = selectOfflineMix(pool.map { (group, t) -> MixCandidate(t.videoId, t.title, t.durationSeconds, group) },
                    mix.minutes, mix.budgetMb, today xor mix.requestedAt, mix.tracks.mapTo(mix.retired.toMutableSet()) { it.videoId }, quality)
                require(selection.ids.isNotEmpty()) { "No complete tracks found" }
                val byId = pool.map { it.second }.associateBy { it.videoId }
                val pending = selection.ids.map { byId.getValue(it) }
                lock.withLock {
                    val all = read(); val current = all.firstOrNull { it.id == mix.id }
                    if (current?.revision != mix.revision) return@withLock
                    val next = mix.copy(pending = pending, day = today, builtFor = mix.requestedAt, skipped = 0,
                        message = "Preparing ${selection.seconds / 60} min${if (selection.budgetLimited) " · mix size limit reached" else ""}")
                    OfflinePlaylists(context).mixSnapshot("mix_${mix.id}", mix.title, (mix.tracks + pending).distinctBy { it.videoId })
                    write(all.map { if (it.id == mix.id) next else it })
                    waiting = true
                }
                // Abandoned partial generations can be retired before preparing another one.
                // The current generation is still referenced by the snapshot above.
                OfflinePlaylists(context).retireMixFiles(mix.retired.toSet(), "mix_${mix.id}")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                lock.withLock {
                    val all = read(); write(all.map { if (it.id == entry.id && it.revision == entry.revision)
                        it.copy(message = when {
                            error.message?.startsWith("The offline playlist limit") == true -> "The watch keeps up to eight offline collections. Stop syncing a playlist and refresh this mix."
                            error.message == "No complete tracks found" -> "No suitable tracks found. Check the artist names and refresh."
                            it.tracks.isEmpty() -> "Couldn’t prepare this mix. Refresh to try again."
                            else -> "Couldn’t refresh. Saved music is still available."
                        }) else it })
                }
            }
        }
        if (waiting) {
            val store = OfflinePlaylists(context)
            store.sync(refreshMetadata = false)
            store.continueDispatchIfNeeded()
        }
        !waiting
    }

    companion object {
        private val lock = Mutex(); private val refreshLock = Mutex()
        private const val PERIODIC = "offline-artist-mixes-periodic"
        private const val NOW = "offline-artist-mixes-now"
    }
}

class OfflineMixWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        (applicationContext as com.maxrave.simpmusic.wear.WearSimpMusicApplication).restoreDownloadService()
        if (OfflineMixes(applicationContext).refresh() || runAttemptCount >= 6) Result.success() else Result.retry()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { if (runAttemptCount < 3) Result.retry() else Result.failure() }
}
