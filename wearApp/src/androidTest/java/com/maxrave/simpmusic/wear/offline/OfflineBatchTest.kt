package com.maxrave.simpmusic.wear.offline

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module

/** Controlled playlists and simulated bytes on a dedicated disposable package; no actual media requests. */
class OfflineBatchTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var originalDownloads: DownloadHandler
    private lateinit var originalSongs: SongRepository
    private val inventory = mutableMapOf<String, DownloadHandler.AudioDownload>()
    private val ready = mutableSetOf<String>()
    private val failIds = mutableSetOf<String>()
    private val requested = mutableListOf<String>()
    private val removed = mutableListOf<String>()
    private var fileBytes = 100L
    private var completeImmediately = true
    private var indexRequests = true
    private var throwBeforeRequest: Int? = null
    private var cancelAfterRequest: Int? = null
    private var afterRequest: (suspend (String) -> Unit)? = null
    private var afterRemove: ((String) -> Unit)? = null
    private var resumeCalls = 0
    private lateinit var fake: DownloadHandler
    private fun track(n: Int) = Track(album = null, artists = null, duration = "1:00", durationSeconds = 60, isAvailable = true,
        isExplicit = false, likeStatus = null, thumbnails = null, title = "Fixture $n", videoId = "v" + n.toString().padStart(10, '0'),
        videoType = null, category = null, feedbackTokens = null, resultType = null, year = null)

    @Before fun prepare() = runBlocking {
        assumeTrue(context.packageName in setOf("io.github.rahyan.simpmusicwear.offline.dev", "io.github.rahyan.simpmusicwear.experience.dev"))
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineBatches") == "true")
        val app = context.applicationContext as WearSimpMusicApplication
        app.offlineScheduling?.join()
        WorkManager.getInstance(context).cancelAllWork().result.get(10, java.util.concurrent.TimeUnit.SECONDS)
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters): ListenableWorker =
                object : Worker(appContext, params) { override fun doWork() = Result.success() }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder()
            .setExecutor(SynchronousExecutor()).setWorkerFactory(factory).build())
        for (name in listOf("offline_playlists", "offline_queue", "offline_artist_mixes", "watch_download_policy"))
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        app.preparePlaybackCaches()
        originalDownloads = withContext(Dispatchers.Main) { GlobalContext.get().get() }
        originalSongs = GlobalContext.get().get()
        fake = object : DownloadHandler by originalDownloads {
            override suspend fun resumePendingDownloads() { resumeCalls++ }
            override suspend fun completedAudioIds() = ready.toSet()
            override suspend fun audioDownloadInventory() = inventory.toMap()
            override suspend fun setWatchDownloadPolicy(chargingOnly: Boolean) {
                context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE).edit().putBoolean("charging", chargingOnly).commit()
                com.maxrave.common.WatchOfflineDownloadEvents.onPolicyChanged?.invoke()
            }
            override suspend fun downloadTrack(videoId: String, title: String, thumbnail: String, audioOnly: Boolean, automatic: Boolean) {
                assertTrue(audioOnly); assertTrue(automatic)
                requested += videoId
                if (requested.size == throwBeforeRequest) throw java.io.IOException("Controlled dispatch interruption")
                if (indexRequests) {
                    if (videoId in failIds) inventory[videoId] = DownloadHandler.AudioDownload(DownloadHandler.STATE_FAILED, 0, -1)
                    else if (completeImmediately) finish(videoId)
                    else inventory[videoId] = DownloadHandler.AudioDownload(DownloadHandler.STATE_QUEUED, 0, -1)
                }
                afterRequest?.invoke(videoId)
                if (requested.size == cancelAfterRequest) throw CancellationException("Controlled process interruption")
            }
            override fun removeDownload(videoId: String) { removed += videoId; inventory.remove(videoId); ready.remove(videoId); afterRemove?.invoke(videoId) }
        }
        val songs = object : SongRepository by originalSongs {
            override fun getSongById(id: String) = flowOf(track(1).copy(videoId = id).toSongEntity())
        }
        loadKoinModules(module { single<DownloadHandler> { fake }; single<SongRepository> { songs } })
    }
    @After fun restore() {
        if (::originalDownloads.isInitialized) {
            try {
                WorkManager.getInstance(context).cancelAllWork().result.get(10, java.util.concurrent.TimeUnit.SECONDS)
                for (name in listOf("offline_playlists", "offline_queue", "offline_artist_mixes", "watch_download_policy"))
                    context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            } finally {
                loadKoinModules(module {
                    single<DownloadHandler> { originalDownloads }; single<SongRepository> { originalSongs }
                })
            }
        }
    }
    private suspend fun drain(store: OfflineQueue) {
        repeat(100) { if (store.dispatch(store.revision())) return }
        fail("A finite controlled queue must finish dispatching")
    }
    private fun finish(id: String) {
        ready += id
        inventory[id] = DownloadHandler.AudioDownload(DownloadHandler.STATE_COMPLETED, fileBytes, fileBytes)
    }
    private fun finishPending() = inventory.filterValues { it.state in activeDownloadStates }.keys.toList().forEach(::finish)

    @Test fun outstandingRequestsStayBoundedWhileDownloadsAreSlow() = runBlocking {
        completeImmediately = false
        val store = OfflineQueue(context)
        store.prepare((1..41).map(::track), true)
        repeat(3) { assertFalse(store.dispatch(store.revision())) }
        assertEquals(20, inventory.size); assertEquals(20, requested.size)
        finishPending()
        assertFalse(store.dispatch(store.revision()))
        assertEquals(20, inventory.values.count { it.state in activeDownloadStates })
        finishPending(); completeImmediately = true; drain(store)
        assertEquals(41, ready.size); assertEquals(41, requested.size)
    }

    @Test fun queueWaitsForReservedEstimatesToSettleBeforeDeclaringTheBudgetReached() = runBlocking {
        completeImmediately = false
        val store = OfflineQueue(context)
        store.prepare((1..20).map { track(it).copy(durationSeconds = 600) }, true, budgetMb = 256)
        assertFalse("In-flight files may finish below their estimates; remaining songs still need a continuation", store.dispatch(store.revision()))
        assertTrue(requested.size in 1..19)
        finishPending(); completeImmediately = true; drain(store)
        assertEquals(20, ready.size); assertEquals(20, requested.size)
    }

    @Test fun playlistWaitsForReservedEstimatesToSettleBeforeDeclaringTheBudgetReached() = runBlocking {
        completeImmediately = false
        val store = OfflinePlaylists(context)
        store.settings(256, false)
        store.pin("budget-fixture", "Budget fixture", (1..20).map { track(it).copy(durationSeconds = 600) }, partial = true)
        store.sync(refreshMetadata = false)
        assertTrue("A budget blocked by unfinished estimates must be revisited", store.hasMoreToDispatch())
        finishPending(); completeImmediately = true
        repeat(3) { store.sync(refreshMetadata = false) }
        assertEquals(20, ready.size); assertEquals(20, requested.size)
    }

    @Test fun queueRechecksFreeSpaceAfterOutstandingFilesFinishSmallerThanEstimated() = runBlocking {
        val available = android.os.StatFs(context.filesDir.absolutePath).availableBytes - OfflineDispatch.FREE_RESERVE
        val seconds = (available / 3 / 32_000).toInt()
        assumeTrue(seconds in 1..86_400)
        completeImmediately = false
        val store = OfflineQueue(context)
        store.prepare((1..8).map { track(it).copy(durationSeconds = seconds) }, true)
        assertFalse("Storage reservations from in-flight files must not end the job early", store.dispatch(store.revision()))
        assertTrue(requested.size in 1..7)
        finishPending(); completeImmediately = true; drain(store)
        assertEquals(8, ready.size)
    }

    @Test fun dispatchExceptionReplaysPersistedReservationsWithoutLosingLaterSongs() = runBlocking {
        completeImmediately = false; throwBeforeRequest = 5
        var store = OfflineQueue(context)
        store.prepare((1..41).map(::track), true)
        try { store.dispatch(store.revision()); fail("Expected controlled interruption") }
        catch (_: java.io.IOException) { }
        assertEquals(4, inventory.size)
        OfflineQueue.trimMemory(); store = OfflineQueue(context)
        throwBeforeRequest = null
        assertFalse(store.dispatch(store.revision()))
        assertEquals(20, inventory.size)
        finishPending(); completeImmediately = true; drain(store)
        assertEquals(41, ready.size); assertEquals(41, requested.toSet().size)
    }

    @Test fun cancellationAfterAcceptingACommandDoesNotLoseOrDuplicateItsFile() = runBlocking {
        completeImmediately = false; cancelAfterRequest = 5
        val store = OfflineQueue(context)
        store.prepare((1..41).map(::track), true)
        try { store.dispatch(store.revision()); fail("Expected controlled cancellation") }
        catch (_: CancellationException) { }
        assertEquals(5, inventory.size)
        cancelAfterRequest = null
        finishPending(); completeImmediately = true
        OfflineQueue.trimMemory(); drain(OfflineQueue(context))
        assertEquals(41, ready.size); assertEquals(41, requested.size)
    }

    @Test fun delayedIndexReplayStaysWithinTheSameBatchAcrossAStoreRestart() = runBlocking {
        completeImmediately = false; indexRequests = false
        var store = OfflineQueue(context)
        store.prepare((1..41).map(::track), true)
        repeat(3) { assertFalse(store.dispatch(store.revision())) }
        assertTrue(inventory.isEmpty()); assertEquals(20, requested.toSet().size)
        indexRequests = true
        requested.toSet().forEach { inventory[it] = DownloadHandler.AudioDownload(DownloadHandler.STATE_QUEUED, 0, -1) }
        OfflineQueue.trimMemory(); store = OfflineQueue(context)
        assertFalse(store.dispatch(store.revision()))
        finishPending(); completeImmediately = true; drain(store)
        assertEquals(41, ready.size); assertEquals(41, requested.toSet().size)
    }

    @Test fun replacingAQueueRejectsItsOldWorkerAndKeepsOverlappingRequests() = runBlocking {
        completeImmediately = false
        val store = OfflineQueue(context)
        store.prepare((1..30).map(::track), true)
        val old = store.revision()
        assertFalse(store.dispatch(old))
        store.prepare((11..40).map(::track), true)
        val before = requested.size
        assertTrue(store.dispatch(old)); assertEquals(before, requested.size)
        assertEquals((1..10).map { track(it).videoId }.toSet(), removed.toSet())
        finishPending(); completeImmediately = true; drain(store)
        assertEquals((11..40).map { track(it).videoId }.toSet(), ready)
    }

    @Test fun delayedIndexCannotDoubleTheBatchAcrossQueueAndPlaylistWorkers() = runBlocking {
        completeImmediately = false; indexRequests = false
        val queue = OfflineQueue(context)
        val playlists = OfflinePlaylists(context)
        queue.prepare((1..41).map(::track), true)
        playlists.pin("parallel-delayed-index", "Parallel fixture", (101..141).map(::track), partial = true)
        assertFalse(queue.dispatch(queue.revision()))
        playlists.sync(refreshMetadata = false)
        assertEquals("Commands awaiting indexing also occupy the shared batch", 20, requested.toSet().size)
        indexRequests = true
        requested.toSet().forEach { inventory[it] = DownloadHandler.AudioDownload(DownloadHandler.STATE_QUEUED, 0, -1) }
        finishPending(); completeImmediately = true
        repeat(6) { queue.dispatch(queue.revision()); playlists.sync(refreshMetadata = false) }
        assertEquals(82, ready.size)
    }

    @Test fun reorderingUnindexedRequestsReplaysThemBeforeAddingMoreFiles() = runBlocking {
        completeImmediately = false; indexRequests = false
        val queue = OfflineQueue(context)
        queue.prepare((1..41).map(::track), true)
        assertFalse(queue.dispatch(queue.revision()))
        queue.prepare((41 downTo 1).map(::track), true)
        assertFalse(queue.dispatch(queue.revision()))
        assertEquals(20, requested.toSet().size)
        queue.clear(); requested.clear()
        val playlists = OfflinePlaylists(context)
        playlists.pin("reordered", "Reordered", (1..41).map(::track), partial = true)
        playlists.sync(refreshMetadata = false)
        playlists.pin("reordered", "Reordered", (41 downTo 1).map(::track), partial = true)
        playlists.sync(refreshMetadata = false)
        assertEquals(20, requested.toSet().size)
    }

    @Test fun loweringBudgetBeforeIndexingCannotFillTheBatchAgainWithExistingFailedFiles() = runBlocking {
        assumeTrue(android.os.StatFs(context.filesDir.absolutePath).availableBytes > 600L * 1024 * 1024)
        completeImmediately = false; indexRequests = false
        val store = OfflineQueue(context)
        val long = (1..41).map { track(it).copy(durationSeconds = 600) }
        val manual = (101..120).map(::track)
        manual.forEach { inventory[it.videoId] = DownloadHandler.AudioDownload(DownloadHandler.STATE_FAILED, 0, -1) }
        store.prepare(long + manual, true, budgetMb = 512)
        assertFalse(store.dispatch(store.revision()))
        assertEquals(20, requested.toSet().size)
        store.configure(budgetMb = 256)
        store.dispatch(store.revision())
        assertEquals("Budget-blocked reservations still occupy the global window", 20, requested.toSet().size)
    }

    @Test fun clearingDuringDispatchWaitsForItAndCancelsOnlyItsUnfinishedRequests() = runBlocking {
        completeImmediately = false
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        afterRequest = { if (requested.size == 5) { entered.complete(Unit); release.await() } }
        val store = OfflineQueue(context)
        store.prepare((1..50).map(::track), true)
        val old = store.revision()
        withTimeout(15_000) {
            val dispatching = async(Dispatchers.Default) { store.dispatch(old) }
            entered.await()
            val clearing = async(Dispatchers.Default) { store.clear() }
            release.complete(Unit)
            dispatching.await(); clearing.await()
        }
        assertTrue(store.tracks().isEmpty()); assertTrue(inventory.isEmpty())
        assertEquals(20, removed.size); assertTrue(store.dispatch(old))
    }

    @Test fun anIndividualRequestAndASharedQueueSurvivePausingTheirOriginalPlaylist() = runBlocking {
        completeImmediately = false
        val tracks = (1..5).map(::track)
        val playlists = OfflinePlaylists(context)
        playlists.pin("shared-source", "Shared", tracks, partial = true)
        playlists.sync(refreshMetadata = false)
        com.maxrave.common.WatchOfflineDownloadEvents.onManualDownload!!.invoke(tracks[0].videoId)
        OfflineQueue(context).prepare(listOf(tracks[1]), true)
        playlists.pause("shared-source")
        assertEquals(tracks.drop(2).map { it.videoId }.toSet(), removed.toSet())
        assertTrue(tracks[0].videoId in inventory); assertTrue(tracks[1].videoId in inventory)
    }

    @Test fun losingACacheFileDoesNotTrustItsCompletedIndexOrRedownloadOtherReadyFiles() = runBlocking {
        val store = OfflineQueue(context)
        store.prepare((1..3).map(::track), true); drain(store)
        ready -= track(2).videoId
        assertEquals(2, store.status(fake).ready)
        store.retry(true); drain(store)
        assertEquals(3, store.status(fake).ready); assertEquals(4, requested.size)
        assertEquals(2, requested.count { it == track(2).videoId })
    }

    @Test fun pausingTheLastSharedSelectionStopsTheUnfinishedFileInEitherOrder() = runBlocking {
        completeImmediately = false
        val playlists = OfflinePlaylists(context)
        val queue = OfflineQueue(context)
        playlists.pin("shared-one", "Shared one", listOf(track(1)), partial = true)
        playlists.sync(refreshMetadata = false)
        queue.prepare(listOf(track(1)), true)
        playlists.pause("shared-one")
        assertTrue("The active queue still needs this request", track(1).videoId in inventory)
        queue.pause()
        assertFalse("Nothing needs the request once both selections are paused", track(1).videoId in inventory)

        playlists.pin("shared-two", "Shared two", listOf(track(2)), partial = true)
        playlists.sync(refreshMetadata = false)
        queue.prepare(listOf(track(2)), true)
        queue.pause()
        assertTrue("The active playlist still needs this request", track(2).videoId in inventory)
        playlists.pause("shared-two")
        assertFalse("Pausing the last active owner must stop the request", track(2).videoId in inventory)
    }

    @Test fun leavingTheScreenDuringPauseDoesNotLeaveHalfItsRequestsRunning() = runBlocking {
        completeImmediately = false
        val queue = OfflineQueue(context)
        queue.prepare((1..25).map(::track), true)
        queue.dispatch(queue.revision())
        lateinit var pausing: Job
        afterRemove = { if (removed.size == 3) pausing.cancel() }
        pausing = launch(start = CoroutineStart.LAZY) { queue.pause() }
        pausing.start(); pausing.join()
        assertTrue(queue.paused()); assertTrue("Queue pause must finish after its UI scope is cancelled", inventory.isEmpty())
        assertEquals(25, queue.tracks().size)

        removed.clear()
        val playlists = OfflinePlaylists(context)
        playlists.pin("leaving-screen", "Leaving screen", (101..125).map(::track), partial = true)
        playlists.sync(refreshMetadata = false)
        pausing = launch(start = CoroutineStart.LAZY) { playlists.pause("leaving-screen") }
        pausing.start(); pausing.join()
        assertTrue("Playlist pause must finish after its UI scope is cancelled", inventory.isEmpty())
        assertEquals(20, removed.size)
    }

    @Test fun recoveryRestartsAcceptedFilesWithoutAddingThemAgain() = runBlocking {
        completeImmediately = false
        val store = OfflineQueue(context)
        store.prepare((1..8).map(::track), true); store.dispatch(store.revision())
        val before = requested.toList()
        (context.applicationContext as WearSimpMusicApplication).restoreDownloadService()
        assertEquals(1, resumeCalls); assertEquals(before, requested)
        assertEquals(8, inventory.size)
    }

    @Test fun recoveryFinishesAnInterruptedPauseBeforeRestartingOtherDownloads() = runBlocking {
        completeImmediately = false
        val store = OfflineQueue(context)
        store.prepare((1..8).map(::track), true); store.dispatch(store.revision())
        // Simulate process death after the pause intent was committed but before remove commands ran.
        context.getSharedPreferences("offline_queue", Context.MODE_PRIVATE).edit().putBoolean("paused", true).commit()
        (context.applicationContext as WearSimpMusicApplication).restoreDownloadService()
        assertTrue(store.paused()); assertTrue(inventory.isEmpty())
        assertTrue(store.diskReservations().isEmpty())
    }

    @Test fun recoveryPreservesManuallyPromotedAndSharedFilesWhenAPlaylistWasPaused() = runBlocking {
        completeImmediately = false
        val tracks = (1..4).map(::track)
        val playlists = OfflinePlaylists(context)
        playlists.pin("interrupted-pause", "Interrupted pause", tracks, partial = true)
        playlists.sync(refreshMetadata = false)
        com.maxrave.common.WatchOfflineDownloadEvents.onManualDownload!!.invoke(tracks[0].videoId)
        OfflineQueue(context).prepare(listOf(tracks[1]), true)
        val state = playlists.observe().first()
        context.getSharedPreferences("offline_playlists", Context.MODE_PRIVATE).edit().putString("state",
            Json.encodeToString(state.copy(playlists = state.playlists.map { it.copy(paused = true) }))).commit()
        (context.applicationContext as WearSimpMusicApplication).restoreDownloadService()
        assertEquals(tracks.drop(2).map { it.videoId }.toSet(), removed.toSet())
        assertTrue(tracks[0].videoId in inventory); assertTrue(tracks[1].videoId in inventory)
        assertEquals(1, resumeCalls)
    }

    @Test fun aThousandAndOneSongsAreDispatchedInBatchesWithoutAPackCeiling() = runBlocking {
        val store = OfflineQueue(context)
        store.prepare((1..1001).map(::track), true)
        drain(store)
        assertEquals(1001, requested.size); assertEquals(1001, requested.toSet().size)
        assertEquals(1001, store.status(fake).ready)
        assertEquals(0, store.trackLimit()); assertEquals(0, store.budgetMb())
        assertTrue(removed.isEmpty())
    }
    @Test fun terminalFailureDoesNotStarveLaterSongsAndRetryDoesNotRedownloadReadyFiles() = runBlocking {
        val store = OfflineQueue(context); failIds += track(1).videoId
        store.prepare((1..45).map(::track), true); drain(store)
        assertEquals(45, requested.size); assertEquals(44, ready.size)
        failIds.clear(); store.retry(true); drain(store)
        assertEquals(46, requested.size); assertEquals(45, ready.size)
        assertEquals(2, requested.count { it == track(1).videoId })
    }
    @Test fun raisingAnOptionalBudgetContinuesTheSameQueue() = runBlocking {
        fileBytes = 60L * 32_000
        val store = OfflineQueue(context)
        store.prepare((1..200).map(::track), true, budgetMb = 256); drain(store)
        assertEquals(139, ready.size)
        assertTrue(store.status(fake).message.contains("Queue size limit"))
        store.configure(0, 0); drain(store)
        assertEquals(200, ready.size); assertEquals(200, requested.size)
    }
    @Test fun cancellingProtectsSharedCompletedAndIndividualRequests() = runBlocking {
        val tracks = (1..4).map(::track)
        OfflinePlaylists(context).pin("shared", "Shared fixture", listOf(tracks[1]), partial = true)
        ready += tracks[2].videoId
        tracks.forEach { inventory[it.videoId] = DownloadHandler.AudioDownload(
            if (it.videoId in ready) DownloadHandler.STATE_COMPLETED else DownloadHandler.STATE_QUEUED, 100, 100) }
        context.getSharedPreferences("offline_queue", Context.MODE_PRIVATE).edit()
            .putString("tracks", Json.encodeToString(tracks))
            .putString("reservations", Json.encodeToString(tracks.take(3).associate { it.videoId to 100L })).commit()
        OfflineQueue(context).pause()
        assertEquals(listOf(tracks[0].videoId), removed)
        assertTrue(tracks[1].videoId in inventory); assertTrue(tracks[2].videoId in ready)
        assertTrue("Individual request must stay", tracks[3].videoId in inventory)
    }
    @Test fun changingOneLimitPreservesTheOtherEvenBeforeTheUiRefreshes() = runBlocking {
        val store = OfflineQueue(context)
        store.prepare((1..500).map(::track), true)
        store.pause()
        store.configure(limit = 50)
        store.configure(budgetMb = 256)
        assertEquals(50, store.trackLimit()); assertEquals(256, store.budgetMb())
        assertTrue(store.paused()); assertEquals(50, store.tracks().size)
        assertEquals(500, store.status(fake).sourceTotal)
        assertTrue(requested.isEmpty())
    }
    @Test fun autoPlaylistsUseTheSameBoundedDispatcher() = runBlocking {
        val store = OfflinePlaylists(context)
        store.pin("fixture", "Five hundred", (1..500).map(::track), partial = true)
        repeat(30) { store.sync(refreshMetadata = false) }
        assertEquals(500, ready.size); assertEquals(500, requested.size)
        assertFalse(store.hasMoreToDispatch())
    }
}
