package com.maxrave.simpmusic.wear.offline

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor.AutoCloseInputStream
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.maxrave.common.*
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import com.maxrave.simpmusic.wear.ui.screens.SongDetailsScreen
import com.maxrave.simpmusic.wear.ui.theme.WearTheme
import com.maxrave.simpmusic.wear.tile.MusicShortcuts
import com.maxrave.simpmusic.wear.wearable.WatchCatalog
import com.maxrave.simpmusic.wear.wearable.WatchMusicTools
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.*
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module

/** Controlled transfers in a disposable install. No actual account, media or radio operations. */
class OfflineExperienceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var originalDownloads: DownloadHandler
    private lateinit var originalSongs: SongRepository
    private val ready = mutableSetOf<String>()
    private val inventory = mutableMapOf<String, DownloadHandler.AudioDownload>()
    private val songs = mutableMapOf<String, SongEntity>()
    private val requests = mutableListOf<String>()
    private val individualRequests = mutableSetOf<String>()
    private val metadataAtDispatch = mutableMapOf<String, SongEntity?>()
    private val removed = mutableListOf<String>()
    private val resumed = mutableSetOf<String>()
    private var transfersSuspended = false
    private lateinit var downloads: DownloadHandler
    private val names = listOf("offline_playlists", "offline_queue", "offline_artist_mixes", "watch_offline_mode", "watch_download_policy", "music_tile_shortcuts")
    private fun track(n: Int) = Track(album = null, artists = null, duration = "1:00", durationSeconds = 60,
        isAvailable = true, isExplicit = false, likeStatus = null, thumbnails = null, title = "Fixture $n",
        videoId = "v" + n.toString().padStart(10, '0'), videoType = null, category = null, feedbackTokens = null, resultType = null, year = null)
    private fun file(n: Int, state: Int = DownloadHandler.STATE_COMPLETED, bytes: Long = 100, length: Long = 100) {
        val t = track(n); songs[t.videoId] = t.toSongEntity()
        inventory[t.videoId] = DownloadHandler.AudioDownload(state, bytes, length)
        if (state == DownloadHandler.STATE_COMPLETED) ready += t.videoId
    }
    private fun payload(id: String, revision: String) = JSONObject().put("id", id).put("revision", revision)
    private suspend fun reject(block: suspend () -> Unit) {
        try { block(); fail("Expected stale/invalid request to fail") } catch (_: IllegalArgumentException) { }
    }
    @Before fun isolate() = runBlocking {
        assumeTrue(context.packageName == "io.github.rahyan.simpmusicwear.experience.dev" ||
            (context.packageName == "io.github.rahyan.simpmusicwear.offline.dev" &&
                InstrumentationRegistry.getArguments().getString("expectedModel") == android.os.Build.MODEL))
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineExperience") == "true")
        val app = context.applicationContext as WearSimpMusicApplication
        app.offlineScheduling?.join(); app.preparePlaybackCaches()
        WorkManager.getInstance(context).cancelAllWork().result.get()
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, params: WorkerParameters): ListenableWorker =
                object : Worker(appContext, params) { override fun doWork() = Result.success() }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder()
            .setExecutor(SynchronousExecutor()).setWorkerFactory(factory).build())
        names.forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        WatchOfflinePolicy.enabled = false; WatchOfflinePolicy.readyIds = emptySet()
        originalDownloads = withContext(Dispatchers.Main) { GlobalContext.get().get() }
        originalSongs = GlobalContext.get().get()
        downloads = object : DownloadHandler by originalDownloads {
            override suspend fun completedAudioIds() = ready.toSet()
            override suspend fun audioDownloadInventory() = inventory.toMap()
            override suspend fun setDownloadsSuspended(suspended: Boolean, retryIds: Set<String>) {
                transfersSuspended = suspended
                if (suspended) inventory.replaceAll { _, f -> if (f.state in activeDownloadStates) f.copy(state = DownloadHandler.STATE_FAILED) else f }
                else { resumed += retryIds; retryIds.forEach { id -> inventory[id]?.takeIf { it.state == DownloadHandler.STATE_FAILED }?.let { inventory[id] = it.copy(state = DownloadHandler.STATE_QUEUED) } } }
            }
            override suspend fun resumePendingDownloads() = Unit
            override suspend fun setWatchDownloadPolicy(chargingOnly: Boolean) {
                context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE).edit().putBoolean("charging", chargingOnly).commit()
            }
            override suspend fun downloadTrack(videoId: String, title: String, thumbnail: String, audioOnly: Boolean, automatic: Boolean) {
                WatchOfflinePolicy.requireOnline()
                if (videoId !in individualRequests) assertTrue(audioOnly)
                metadataAtDispatch[videoId] = songs[videoId]
                requests += videoId
                inventory[videoId] = DownloadHandler.AudioDownload(DownloadHandler.STATE_QUEUED, 0, -1)
            }
            override fun removeDownload(videoId: String) { removed += videoId; inventory.remove(videoId); ready.remove(videoId) }
        }
        val fakeSongs = object : SongRepository by originalSongs {
            override fun getSongById(id: String) = flowOf(songs[id])
            override fun getDownloadedSongs() = flowOf(songs.values.toList())
            override fun insertSong(songEntity: SongEntity): Flow<Long> = flow {
                emit(if (songs.putIfAbsent(songEntity.videoId, songEntity) == null) 1L else -1L)
            }
        }
        loadKoinModules(module { single<DownloadHandler> { downloads }; single<SongRepository> { fakeSongs } })
    }
    @After fun restore() {
        if (!::originalDownloads.isInitialized) return
        WorkManager.getInstance(context).cancelAllWork().result.get()
        names.forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        WatchOfflinePolicy.enabled = false; WatchOfflinePolicy.readyIds = emptySet()
        loadKoinModules(module { single<DownloadHandler> { originalDownloads }; single<SongRepository> { originalSongs } })
    }
    @Test fun replacementSurvivesRefreshWithoutChangingOriginalMetadata() = runBlocking {
        val p = OfflinePlaylists(context); p.pin("fixture", "Selection", listOf(track(1), track(2)))
        p.replaceRecording("fixture", track(1).videoId, track(9), p.collection("fixture")!!.revision)
        p.pin("fixture", "Refreshed", listOf(track(2), track(1), track(3)))
        val saved = OfflinePlaylists(context).collection("fixture")!!
        assertEquals(listOf(2, 1, 3).map { track(it).videoId }, saved.tracks.map { it.videoId })
        assertEquals(listOf(2, 9, 3).map { track(it).videoId }, saved.selectedTracks.map { it.videoId })
    }
    @Test fun replacementScopeDoesNotLeakIntoOtherCollections() = runBlocking {
        val p = OfflinePlaylists(context); p.pin("first", "First", listOf(track(1))); p.pin("second", "Second", listOf(track(1)))
        p.replaceRecording("first", track(1).videoId, track(9), p.collection("first")!!.revision)
        assertEquals(track(1), p.collection("second")!!.selectedTracks.single()); assertTrue(removed.isEmpty())
    }
    @Test fun resetReturnsToOriginalAndKeepsCompletedFiles() = runBlocking {
        val p = OfflinePlaylists(context); p.pin("fixture", "Fixture", listOf(track(1))); file(1); file(9)
        p.replaceRecording("fixture", track(1).videoId, track(9), p.collection("fixture")!!.revision)
        p.replaceRecording("fixture", track(1).videoId, null, p.collection("fixture")!!.revision)
        assertEquals(track(1), p.collection("fixture")!!.selectedTracks.single()); assertTrue(removed.isEmpty()); assertEquals(2, ready.size)
    }
    @Test fun staleReplacementCannotOverwriteNewChoice() = runBlocking {
        val p = OfflinePlaylists(context); p.pin("fixture", "Fixture", listOf(track(1)))
        val rev = p.collection("fixture")!!.revision; p.replaceRecording("fixture", track(1).videoId, track(9), rev)
        reject { p.replaceRecording("fixture", track(1).videoId, track(8), rev) }
        assertEquals(track(9), p.collection("fixture")!!.selectedTracks.single())
    }
    @Test fun refreshDropsChoicesOnlyForRemovedOriginals() = runBlocking {
        val p = OfflinePlaylists(context); p.pin("fixture", "Fixture", listOf(track(1), track(2)))
        p.replaceRecording("fixture", track(1).videoId, track(9), p.collection("fixture")!!.revision)
        p.pin("fixture", "Fixture", listOf(track(2)))
        assertTrue(p.collection("fixture")!!.replacements.isEmpty()); assertTrue(removed.isEmpty())
    }
    @Test fun queueChoicePreservesOrderSurvivesReprepareAndClears() = runBlocking {
        val q = OfflineQueue(context); q.prepare(listOf(track(1), track(2), track(3)), true)
        q.replaceRecording(track(2).videoId, track(9), q.revision())
        assertEquals(listOf(1, 9, 3).map { track(it).videoId }, q.tracks().map { it.videoId })
        q.prepare(listOf(track(3), track(2)), true)
        assertEquals(listOf(3, 9).map { track(it).videoId }, OfflineQueue(context).tracks().map { it.videoId })
        q.clear(); assertTrue(q.replacements().isEmpty()); assertTrue(removed.isEmpty())
    }
    @Test fun queueRejectsStaleChoiceAndKeepsPrefixLimit() = runBlocking {
        val q = OfflineQueue(context); q.prepare((1..60).map(::track), true, limit = 50)
        val rev = q.revision(); q.replaceRecording(track(2).videoId, track(99), rev)
        reject { q.replaceRecording(track(1).videoId, track(98), rev) }
        assertEquals(50, q.tracks().size); assertEquals(track(99), q.tracks()[1])
    }
    @Test fun modePersistsAndResumesOnlyInterruptedTransfers() = runBlocking {
        file(1, DownloadHandler.STATE_DOWNLOADING, 10, 100); file(2, DownloadHandler.STATE_FAILED, 0, -1); file(3)
        val mode = OfflineMode(context); mode.setEnabled(true)
        assertTrue(transfersSuspended); assertTrue(OfflineMode(context).enabled()); assertTrue(WatchOfflinePolicy.enabled)
        assertEquals(setOf(track(1).videoId), mode.pendingIds()); mode.setEnabled(true)
        mode.setEnabled(false)
        assertFalse(transfersSuspended); assertFalse(OfflineMode(context).enabled())
        assertEquals(setOf(track(1).videoId), resumed); assertTrue(mode.pendingIds().isEmpty())
        assertEquals(DownloadHandler.STATE_FAILED, inventory[track(2).videoId]!!.state); assertTrue(track(3).videoId in ready)
    }
    @Test fun modeDoesNotUnpauseSavedSelections() = runBlocking {
        val p = OfflinePlaylists(context); p.pin("fixture", "Fixture", listOf(track(1))); p.pause("fixture")
        val q = OfflineQueue(context); q.prepare(listOf(track(2)), true); q.pause()
        OfflineMode(context).setEnabled(true); OfflineMode(context).setEnabled(false)
        assertTrue(p.collection("fixture")!!.paused); assertTrue(q.paused()); assertTrue(requests.isEmpty())
    }
    @Test fun modePreventsSchedulersAndDispatch() = runBlocking {
        val q = OfflineQueue(context); q.prepare(listOf(track(1)), true); OfflineMode(context).setEnabled(true)
        assertTrue(q.dispatch(q.revision())); assertTrue(OfflinePlaylists(context).sync(false)); assertTrue(OfflineMixes(context).refresh())
        assertTrue(requests.isEmpty())
    }
    @Test fun individualDownloadKeepsPlaybackMetadataBeforeDispatch() = runBlocking {
        val newTrack = track(1)
        val existingTrack = track(2)
        val existing = existingTrack.toSongEntity().copy(
            title = "Existing recording", liked = true, totalPlayTime = 42,
        )
        songs[existingTrack.videoId] = existing
        file(3) // An unrelated completed download.
        file(4, state = DownloadHandler.STATE_DOWNLOADING, bytes = 10, length = 100)
        file(5, state = DownloadHandler.STATE_FAILED, bytes = 10, length = 100)

        individualRequests += setOf(newTrack.videoId, existingTrack.videoId)
        val player = withContext(Dispatchers.Main) { GlobalContext.get().get<MediaPlayerHandler>() }
        for (selection in listOf(newTrack, existingTrack)) {
            val intent = Intent().setClassName(context, "com.maxrave.simpmusic.wear.WearPreviewActivity")
            ActivityScenario.launch<ComponentActivity>(intent).use { scenario ->
                scenario.onActivity { activity ->
                    activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    activity.setContent {
                        WearTheme {
                            SongDetailsScreen(selection, player, onBack = {}, onPlayRequested = {}, onOpenNowPlaying = {})
                        }
                    }
                }
                clickDownloadButton()
                withTimeout(5_000) {
                    while (withContext(Dispatchers.Main) { selection.videoId !in requests }) delay(20)
                }
            }
        }

        assertEquals("Persist the unplayed track before dispatch", newTrack.title, metadataAtDispatch[newTrack.videoId]?.title)
        assertEquals(existing, metadataAtDispatch[existingTrack.videoId])
        assertEquals(existing, songs[existingTrack.videoId])

        // Simulate the download worker verifying complete audio. Reopen the library with fresh objects.
        for (selection in listOf(newTrack, existingTrack)) {
            inventory[selection.videoId] = DownloadHandler.AudioDownload(DownloadHandler.STATE_COMPLETED, 100, 100)
            ready += selection.videoId
        }
        val reopened = OfflineLibrary(context).tracks().associateBy { it.videoId }
        assertEquals(setOf(newTrack.videoId, existingTrack.videoId, track(3).videoId), reopened.keys)
        assertEquals(newTrack.title, reopened.getValue(newTrack.videoId).title)
    }

    private fun clickDownloadButton() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val width = context.resources.displayMetrics.widthPixels
        val height = context.resources.displayMetrics.heightPixels
        fun input(command: String) = AutoCloseInputStream(automation.executeShellCommand("input $command"))
            .use { it.readBytes() }
        fun nodes(node: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
            yield(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let { yieldAll(nodes(it)) }
        }
        var labels = emptyList<String>()
        repeat(20) {
            instrumentation.waitForIdleSync()
            // A charging watch can enter ambient mode between instrumented activities.
            // Never send a tap or scroll to a different app while waiting for our screen.
            val root = automation.rootInActiveWindow
            if (root == null || root.packageName?.toString() != context.packageName) {
                Thread.sleep(300)
                return@repeat
            }
            val visible = nodes(root).filter { it.isVisibleToUser }.toList()
            labels = visible.mapNotNull { it.text?.toString() }
            val label = visible.firstOrNull { it.text?.toString() == "Download" }
            if (label != null) {
                val bounds = Rect().also(label::getBoundsInScreen)
                if (bounds.centerY() in height / 6..height * 4 / 5) {
                    var button: AccessibilityNodeInfo? = label
                    while (button != null && !button.isClickable) button = button.parent
                    if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
                    input("tap ${bounds.centerX().coerceIn(width / 4, width * 3 / 4)} ${bounds.centerY()}")
                    return
                }
            }
            input("swipe ${width / 2} ${height * 4 / 5} ${width / 2} ${height / 4} 350")
            Thread.sleep(350)
        }
        fail("Download action was not visible on the song details screen: $labels")
    }

    @Test fun libraryExcludesUnverifiedAndFailedDatabaseRows() = runBlocking {
        file(1); file(2, DownloadHandler.STATE_DOWNLOADING); file(3, DownloadHandler.STATE_FAILED)
        assertEquals(listOf(track(1).videoId), OfflineLibrary(context).tracks().map { it.videoId }); assertEquals(setOf(track(1).videoId), WatchOfflinePolicy.readyIds)
    }
    @Test fun centrePagesBeyondOneHundredAndReportsActualBytes() = runBlocking {
        OfflineQueue(context).prepare((1..135).map(::track), true)
        file(1); file(2, DownloadHandler.STATE_DOWNLOADING, 37, 100); file(3, DownloadHandler.STATE_FAILED, 11, -1)
        val c = WatchDownloads(context); var offset = 0; val ids = mutableListOf<String>()
        do {
            val page = c.status(JSONObject().put("id", "queue").put("offset", offset)); val rows = page.getJSONArray("tracks")
            assertTrue(rows.length() <= 20)
            repeat(rows.length()) { ids += rows.getJSONObject(it).getJSONObject("original").getString("id") }
            offset = page.getInt("nextOffset")
            if (ids.size == 20) {
                val summary = page.getJSONArray("collections").getJSONObject(0)
                assertEquals(135, summary.getInt("total")); assertEquals(148L, summary.getLong("bytes"))
                assertEquals(1, summary.getInt("ready")); assertEquals(1, summary.getInt("failed")); assertEquals(37L, rows.getJSONObject(1).getLong("bytes"))
            }
        } while (offset >= 0)
        assertEquals((1..135).map { track(it).videoId }, ids)
    }
    @Test fun individualFilesAreVisibleAndRetryIsExplicit() = runBlocking {
        file(1); file(2, DownloadHandler.STATE_FAILED)
        val c = WatchDownloads(context); val status = c.status(JSONObject().put("id", "files"))
        assertEquals(2, status.getJSONArray("tracks").length()); assertTrue(requests.isEmpty())
        c.action(JSONObject().put("action", "retry_file").put("videoId", track(2).videoId)); assertEquals(listOf(track(2).videoId), requests)
    }
    @Test fun centreRejectsStaleCollectionRevision() = runBlocking {
        val p = OfflinePlaylists(context); p.pin("fixture", "Fixture", listOf(track(1)))
        val rev = p.collection("fixture")!!.revision; p.setTrackLimit("fixture", 50)
        reject { WatchDownloads(context).action(payload("fixture", rev).put("action", "pause")) }; assertFalse(p.collection("fixture")!!.paused)
    }
    @Test fun centreClearlyReportsModeAndBlocksRetry() = runBlocking {
        OfflineQueue(context).prepare(listOf(track(1)), true); file(1, DownloadHandler.STATE_DOWNLOADING)
        OfflineMode(context).setEnabled(true)
        assertTrue(WatchDownloads(context).status().getJSONArray("collections").getJSONObject(0).getString("message").contains("Offline mode"))
        try { WatchDownloads(context).action(JSONObject().put("action", "retry_all")); fail("Offline downloads must not start") } catch (_: java.io.IOException) { }
        assertTrue(requests.isEmpty())
    }
    @Test fun shuffleDefaultRespectsExistingPinsAndExplicitClear() {
        val store = MusicShortcuts(context); assertEquals(SHUFFLE_DOWNLOADS_ID, store.get(0)!!.id)
        val pin = CatalogItem(CatalogKind.PLAYLIST, "local_7", "My selection"); store.set(0, pin)
        assertEquals(pin, MusicShortcuts(context).get(0)); store.set(0, null); assertNull(MusicShortcuts(context).get(0))
        store.set(2, CatalogItem(CatalogKind.PLAYLIST, SHUFFLE_DOWNLOADS_ID, "Shuffle downloads")); assertEquals(SHUFFLE_DOWNLOADS_ID, MusicShortcuts(context).get(2)!!.id)
    }
    @Test fun offlineCatalogSearchesVerifiedLocalMusicAndBlocksNewDownloads() = runBlocking {
        file(1); file(2, DownloadHandler.STATE_FAILED); OfflineMode(context).setEnabled(true)
        val catalog = WatchCatalog(context); val page = catalog.browse("fixture-node", CatalogRequest(CatalogOperation.SEARCH, "Fixture", CatalogKind.SONG))
        assertEquals(listOf(track(1).videoId), page.items.map { it.id })
        try { catalog.command(CatalogItem(CatalogKind.SONG, track(2).videoId, "Fixture 2"), CatalogCommand.DOWNLOAD); fail("No streaming in offline mode") } catch (_: java.io.IOException) { }
        assertTrue(requests.isEmpty())
    }
    @Test fun cursorCannotBeReusedAfterModeChanges() = runBlocking {
        (1..60).forEach { file(it) }; OfflineMode(context).setEnabled(true)
        val c = WatchCatalog(context); val page = c.browse("fixture-node", CatalogRequest(CatalogOperation.HOME))
        assertTrue(page.nextOffset > 0); assertTrue(page.cursor.isNotBlank()); OfflineMode(context).setEnabled(false)
        reject { c.browse("fixture-node", CatalogRequest(CatalogOperation.PAGE, cursor = page.cursor, offset = page.nextOffset)) }
    }
    @Test fun bridgeStatusRemainsBoundedForLongUnicodeMetadata() = runBlocking {
        OfflineQueue(context).prepare((1..135).map { track(it).copy(title = "Long \u4e2d\u6587 ".repeat(200)) }, true)
        val result = WatchMusicTools(context).execute(JSONObject().put("operation", "DOWNLOADS").put("id", "queue"))
        assertTrue(result.toString().toByteArray().size < 80_000); assertEquals(20, result.getJSONArray("tracks").length())
    }
    @Test fun mixPlaysChosenVerifiedFileAndRetainsOriginalIdentity() = runBlocking {
        val id = "a".repeat(32); val original = track(1)
        val mix = OfflineMix(id, "Fixture mix", listOf("M83"), 30, 128, "mix-revision", pending = listOf(original))
        context.getSharedPreferences("offline_artist_mixes", Context.MODE_PRIVATE).edit().putString("mixes", Json.encodeToString(listOf(mix))).commit()
        val p = OfflinePlaylists(context); p.mixSnapshot("mix_$id", mix.title, listOf(original))
        p.replaceRecording("mix_$id", original.videoId, track(9), p.collection("mix_$id")!!.revision); file(9)
        assertEquals(listOf(track(9)), OfflineMixes(context).readyTracks(id))
        assertEquals(original, OfflineMixes(context).list().single().tracks.single()); assertEquals(track(9), p.collection("mix_$id")!!.selectedTracks.single())
    }
    @Test fun centreNeverLabelsUnverifiedCacheAsAvailableOffline() = runBlocking {
        file(1); ready.clear()
        val result = WatchDownloads(context).status(JSONObject().put("id", "files"))
        val row = result.getJSONArray("tracks").getJSONObject(0)
        assertEquals(DownloadHandler.STATE_FAILED, row.getInt("state"))
        assertEquals(0, result.getJSONArray("collections").getJSONObject(0).getInt("ready"))
    }

    @Test fun artworkGuardAppliesToEveryScreenAndPreservesOnlineRequestPolicy() = runBlocking {
        val seen = mutableListOf<coil3.request.CachePolicy>()
        val app = context.applicationContext as WearSimpMusicApplication
        val loader = app.newImageLoader(context)
        val guard = loader.components.interceptors.first()
        fun terminal(request: coil3.request.ImageRequest): coil3.intercept.Interceptor.Chain =
            object : coil3.intercept.Interceptor.Chain {
                override val request = request
                override val size = coil3.size.Size.ORIGINAL
                override fun withRequest(request: coil3.request.ImageRequest) = terminal(request)
                override fun withSize(size: coil3.size.Size) = this
                override suspend fun proceed(): coil3.request.ImageResult {
                    seen += request.networkCachePolicy
                    return coil3.request.ErrorResult(image = null, request = request, throwable = java.io.IOException("Controlled terminal image chain"))
                }
            }
        try {
            val request = coil3.request.ImageRequest.Builder(context).data("https://offline.invalid/artwork")
                .networkCachePolicy(coil3.request.CachePolicy.READ_ONLY).build()
            WatchOfflinePolicy.enabled = true; guard.intercept(terminal(request))
            WatchOfflinePolicy.enabled = false; guard.intercept(terminal(request))
            assertEquals(listOf(coil3.request.CachePolicy.DISABLED, coil3.request.CachePolicy.READ_ONLY), seen)
        } finally { loader.shutdown() }
    }

    private fun saveMixFixture(id: String, old: List<Track>, pending: List<Track>) {
        val mix = OfflineMix(id, "Fixture mix", listOf("M83"), 30, 128, "mix-revision", tracks = old, pending = pending)
        context.getSharedPreferences("offline_artist_mixes", Context.MODE_PRIVATE).edit().putString("mixes", Json.encodeToString(listOf(mix))).commit()
    }
    @Test fun mixSnapshotsPreservePauseAndSavedChoiceTime() = runBlocking {
        val id = "mix_" + "a".repeat(32); val p = OfflinePlaylists(context)
        p.mixSnapshot(id, "Fixture", listOf(track(1), track(2)))
        p.replaceRecording(id, track(1).videoId, track(9), p.collection(id)!!.revision)
        val chosenAt = p.collection(id)!!.replacementChosenAt
        p.pause(id); p.mixSnapshot(id, "Refreshed", listOf(track(1), track(3)))
        val result = p.collection(id)!!
        assertTrue(result.paused); assertEquals(track(9), result.replacements[track(1).videoId])
        assertEquals(chosenAt, result.replacementChosenAt)
    }
    @Test fun mixPublicationCannotOverwriteARecordingChosenSinceItsSnapshot() = runBlocking {
        val id = "mix_" + "a".repeat(32); val p = OfflinePlaylists(context)
        p.mixSnapshot(id, "Fixture", listOf(track(1), track(2)))
        val old = p.collection(id)!!
        p.replaceRecording(id, track(1).videoId, track(9), old.revision)
        assertFalse(p.tryMixSnapshot(id, "Stale generation", listOf(track(3)), old.revision))
        assertEquals(listOf(track(1), track(2)), p.collection(id)!!.tracks)
        assertEquals(track(9), p.collection(id)!!.replacements[track(1).videoId])
    }
    @Test fun mixRotationRetiresActualOwnedReplacementAndKeepsManualFiles() = runBlocking {
        val id = "a".repeat(32); val p = OfflinePlaylists(context)
        p.mixSnapshot("mix_$id", "Fixture", listOf(track(1), track(2)))
        p.replaceRecording("mix_$id", track(1).videoId, track(9), p.collection("mix_$id")!!.revision)
        file(9); file(2); file(3)
        val state = p.observe().first()
        context.getSharedPreferences("offline_playlists", Context.MODE_PRIVATE).edit()
            .putString("state", Json.encodeToString(state.copy(owned = mapOf(track(9).videoId to 100L)))).commit()
        saveMixFixture(id, listOf(track(1)), listOf(track(2)))
        assertEquals(listOf(track(2)), OfflineMixes(context).readyTracks(id))
        assertTrue(track(9).videoId in removed)
        assertTrue(track(9).videoId in OfflineMixes(context).list().single().retired)
        assertTrue(track(3).videoId in ready); assertFalse(track(3).videoId in removed)
    }
    @Test fun anOldFailureCannotDiscardANewRecordingChoiceBeforeRetry() = runBlocking {
        val id = "a".repeat(32); val p = OfflinePlaylists(context)
        p.mixSnapshot("mix_$id", "Fixture", listOf(track(3), track(1)))
        file(3); file(9, DownloadHandler.STATE_FAILED)
        inventory[track(9).videoId] = inventory.getValue(track(9).videoId).copy(updateTimeMs = 1)
        p.replaceRecording("mix_$id", track(1).videoId, track(9), p.collection("mix_$id")!!.revision)
        saveMixFixture(id, listOf(track(3)), listOf(track(1)))
        assertEquals(listOf(track(3)), OfflineMixes(context).readyTracks(id))
        assertEquals(listOf(track(1)), OfflineMixes(context).list().single().pending)
        // A failure from the new request is terminal, so the verified previous generation stays.
        inventory[track(9).videoId] = inventory.getValue(track(9).videoId).copy(updateTimeMs = System.currentTimeMillis() + 1_000)
        assertEquals(listOf(track(3)), OfflineMixes(context).readyTracks(id))
        assertTrue(OfflineMixes(context).list().single().pending.isEmpty())
    }
    @Test fun artistMixesUseTheirOwnLengthInsteadOfAConflictingPrefixLimit() = runBlocking {
        val id = "mix_" + "a".repeat(32); val p = OfflinePlaylists(context)
        p.mixSnapshot(id, "Fixture", listOf(track(1), track(2)))
        val summary = WatchDownloads(context).status().getJSONArray("collections").getJSONObject(0)
        assertFalse(summary.getBoolean("canSetLimit"))
        reject { WatchDownloads(context).action(payload(id, p.collection(id)!!.revision).put("action", "limit").put("limit", 50)) }
        assertEquals(0, p.collection(id)!!.trackLimit)
    }

    @Test fun shuffleShortcutPreviewIsLocalEvenWhenOnlineBrowsingIsEnabled() = runBlocking {
        file(1); file(2, DownloadHandler.STATE_FAILED)
        val item = CatalogItem(CatalogKind.PLAYLIST, SHUFFLE_DOWNLOADS_ID, "Shuffle downloads")
        val catalog = WatchCatalog(context)
        assertEquals(listOf(track(1).videoId), catalog.resolveTracks(item).map { it.videoId })
        val page = catalog.browse("fixture-node", CatalogRequest(CatalogOperation.OPEN, item = item))
        assertEquals(listOf(track(1).videoId), page.items.map { it.id })
        reject { catalog.command(item, CatalogCommand.DOWNLOAD) }
        assertTrue(requests.isEmpty())
    }

    @Test fun pausedMixDoesNotPublishOrRetireACompletedReplacementGeneration() = runBlocking {
        val id = "a".repeat(32); val p = OfflinePlaylists(context)
        p.mixSnapshot("mix_$id", "Fixture", listOf(track(1), track(2)))
        file(1); file(2)
        val state = p.observe().first()
        context.getSharedPreferences("offline_playlists", Context.MODE_PRIVATE).edit()
            .putString("state", Json.encodeToString(state.copy(owned = mapOf(track(1).videoId to 100L)))).commit()
        saveMixFixture(id, listOf(track(1)), listOf(track(2))); p.pause("mix_$id")
        OfflineMixes(context).status()
        assertEquals(listOf(track(1)), OfflineMixes(context).list().single().tracks)
        assertEquals(listOf(track(2)), OfflineMixes(context).list().single().pending)
        assertTrue(removed.isEmpty()); assertTrue(p.collection("mix_$id")!!.paused)
    }

}
