package com.maxrave.simpmusic.wear

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogKind
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.simpmusic.wear.offline.*
import com.maxrave.simpmusic.wear.tile.MusicShortcuts
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import java.util.concurrent.TimeUnit

/** Isolated persistence checks using simulated downloads; no radio or account changes. */
class OfflineMixesTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val mixId = "a".repeat(32)
    private val otherId = "b".repeat(32)
    private var isolated = false
    @After fun cleanFixtures() {
        if (!isolated) return
        WorkManager.getInstance(context).cancelAllWork().result.get(10, TimeUnit.SECONDS)
        listOf("offline_artist_mixes", "offline_playlists", "music_tile_shortcuts", "offline_queue").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @Before fun isolate() {
        assumeTrue(isIsolatedTestPackage(context.packageName))
        assumeTrue(InstrumentationRegistry.getArguments().getString("listeningTools") == "true")
        isolated = true
        // Finish/cancel the real startup scheduler before exposing synthetic fixtures.
        runBlocking { (context.applicationContext as WearSimpMusicApplication).offlineScheduling?.join() }
        WorkManager.getInstance(context).cancelAllWork().result.get(10, TimeUnit.SECONDS)
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                object : Worker(appContext, workerParameters) { override fun doWork() = Result.success() }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder()
            .setExecutor(SynchronousExecutor()).setWorkerFactory(factory).build())
        listOf("offline_artist_mixes", "offline_playlists", "music_tile_shortcuts", "offline_queue").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    private fun payload(id: String = mixId) = JSONObject().put("id", id).put("title", "Night drive").put("artists", "M83")
        .put("minutes", 30).put("budgetMb", 128).put("revision", "")
    private suspend fun rejected(block: suspend () -> Unit) {
        try { block(); fail("Expected invalid or stale change to fail") } catch (_: IllegalArgumentException) { }
    }
    @Test fun savedMixSurvivesNewInstanceAndStaleEditsAreRejected() = runBlocking {
        val store = OfflineMixes(context); val initial = store.save(payload())
        assertEquals(initial, OfflineMixes(context).list().single())
        assertEquals(initial, store.save(payload()))
        store.requestRefresh(mixId)
        rejected { store.save(payload().put("title", "Changed").put("revision", initial.revision)) }
        rejected { store.remove(mixId, initial.revision) }
        assertEquals("Night drive", store.list().single().title)
    }
    @Test fun invalidArtistsAndExcessMixesDoNotOverwriteSavedConfigurations() = runBlocking {
        val store = OfflineMixes(context)
        rejected { store.save(payload().put("artists", "A,B,C,D")) }
        rejected { store.save(payload().put("minutes", 120)) }
        store.save(payload()); store.save(payload(otherId)); store.save(payload("c".repeat(32)))
        rejected { store.save(payload("d".repeat(32))) }
        assertEquals(3, store.list().size)
    }
    private fun track(n: Int) = Track(album = null, artists = null, duration = "1:00", durationSeconds = 60, isAvailable = true,
        isExplicit = false, likeStatus = null, thumbnails = null, title = "Track $n", videoId = "v" + n.toString().padStart(10, '0'),
        videoType = null, category = null, feedbackTokens = null, resultType = null, year = null)
    @Test fun incompleteGenerationKeepsOldSelectionAndOnlyCompleteFilesBecomePlayable() = runBlocking {
        val app = context.applicationContext as WearSimpMusicApplication
        app.preparePlaybackCaches()
        val original = withContext(Dispatchers.Main) { GlobalContext.get().get<DownloadHandler>() }
        val old = track(1); val next = listOf(track(2), track(3))
        var completed = setOf(old.videoId, next.first().videoId)
        val removed = mutableListOf<String>()
        val fake = object : DownloadHandler by original {
            override suspend fun resumePendingDownloads() = Unit
            override suspend fun completedAudioIds() = completed
            override suspend fun audioDownloadInventory() = (listOf(old) + next).associate {
                it.videoId to DownloadHandler.AudioDownload(if (it.videoId in completed) DownloadHandler.STATE_COMPLETED else DownloadHandler.STATE_DOWNLOADING, 100, 100)
            }
            override fun removeDownload(videoId: String) { removed += videoId }
        }
        loadKoinModules(module { single<DownloadHandler> { fake } })
        try {
            val entry = OfflineMix(mixId, "Night drive", listOf("M83"), 30, 128, "revision", tracks = listOf(old), pending = next)
            context.getSharedPreferences("offline_artist_mixes", Context.MODE_PRIVATE).edit().putString("mixes", Json.encodeToString(listOf(entry))).commit()
            val snapshots = OfflinePlaylistState(listOf(OfflinePlaylist("mix_$mixId", entry.title, listOf(old) + next, "revision")),
                owned = (listOf(old) + next).associate { it.videoId to 100L })
            context.getSharedPreferences("offline_playlists", Context.MODE_PRIVATE).edit().putString("state", Json.encodeToString(snapshots)).commit()
            val store = OfflineMixes(context)
            assertEquals(listOf(old), store.readyTracks(mixId))
            assertEquals(next, store.list().single().pending)
            assertTrue(removed.isEmpty())
            assertEquals(1, store.status().single().preparingReady)
            assertEquals(1, store.status().single().playableCount)
            val registry = context.getSharedPreferences("offline_playlists", Context.MODE_PRIVATE)
            registry.edit().putBoolean("cleanup_paused", true).commit()
            completed = (listOf(old) + next).mapTo(mutableSetOf()) { it.videoId }
            assertEquals(next, store.readyTracks(mixId))
            assertTrue(store.list().single().pending.isEmpty())
            assertTrue("A registry safety pause protects old files too", removed.isEmpty())
            registry.edit().remove("cleanup_paused").commit()
            assertEquals(next, store.readyTracks(mixId))
            assertEquals(listOf(old.videoId), removed)
            assertEquals(next, OfflinePlaylists(context).observe().first().playlists.single().tracks)
            completed = emptySet()
            assertEquals(0, store.status().single().playableCount)
            assertTrue(store.status().single().message.contains("missing"))
        } finally { loadKoinModules(module { single<DownloadHandler> { original } }) }
    }
    @Test fun firstMixCanPlayWhilePreparingAndTerminalFailuresDoNotBlockIt() = runBlocking {
        val app = context.applicationContext as WearSimpMusicApplication
        app.preparePlaybackCaches()
        val original = withContext(Dispatchers.Main) { GlobalContext.get().get<DownloadHandler>() }
        val next = listOf(track(2), track(3))
        var failed = false
        val fake = object : DownloadHandler by original {
            override suspend fun resumePendingDownloads() = Unit
            override suspend fun completedAudioIds() = setOf(next.first().videoId)
            override suspend fun audioDownloadInventory() = mapOf(next.last().videoId to DownloadHandler.AudioDownload(
                if (failed) DownloadHandler.STATE_FAILED else DownloadHandler.STATE_DOWNLOADING, 0, -1))
            override fun removeDownload(videoId: String) { }
        }
        loadKoinModules(module { single<DownloadHandler> { fake } })
        try {
            val entry = OfflineMix(mixId, "Night drive", listOf("M83"), 30, 128, "revision", pending = next)
            context.getSharedPreferences("offline_artist_mixes", Context.MODE_PRIVATE).edit().putString("mixes", Json.encodeToString(listOf(entry))).commit()
            context.getSharedPreferences("offline_playlists", Context.MODE_PRIVATE).edit().putString("state", Json.encodeToString(
                OfflinePlaylistState(listOf(OfflinePlaylist("mix_$mixId", entry.title, next, "revision"))))).commit()
            val store = OfflineMixes(context)
            assertEquals(listOf(next.first()), store.readyTracks(mixId))
            assertEquals(next, store.list().single().pending)
            assertEquals(60, store.status().single().availableSeconds)
            failed = true
            val status = store.status().single()
            assertTrue(status.mix.pending.isEmpty())
            assertEquals(1, status.mix.skipped)
            assertEquals(listOf(next.first()), status.mix.tracks)
            assertEquals(listOf(next.first()), OfflinePlaylists(context).observe().first().playlists.single().tracks)
            assertTrue(status.message.contains("1 unavailable track skipped"))
        } finally { loadKoinModules(module { single<DownloadHandler> { original } }) }
    }
    @Test fun allFailedReplacementSettlesWithoutLosingOldMusicOrBlockingAnEmptyMix() = runBlocking {
        val app = context.applicationContext as WearSimpMusicApplication
        app.preparePlaybackCaches()
        val original = withContext(Dispatchers.Main) { GlobalContext.get().get<DownloadHandler>() }
        val old = track(1); val next = listOf(track(2), track(3))
        val fake = object : DownloadHandler by original {
            override suspend fun resumePendingDownloads() = Unit
            override suspend fun completedAudioIds() = setOf(old.videoId)
            override suspend fun audioDownloadInventory() = next.associate { it.videoId to DownloadHandler.AudioDownload(DownloadHandler.STATE_FAILED, 0, -1) }
            override fun removeDownload(videoId: String) { }
        }
        loadKoinModules(module { single<DownloadHandler> { fake } })
        try {
            for (current in listOf(listOf(old), emptyList())) {
                val entry = OfflineMix(mixId, "Night drive", listOf("M83"), 30, 128, "revision", tracks = current, pending = next)
                context.getSharedPreferences("offline_artist_mixes", Context.MODE_PRIVATE).edit().putString("mixes", Json.encodeToString(listOf(entry))).commit()
                context.getSharedPreferences("offline_playlists", Context.MODE_PRIVATE).edit().putString("state", Json.encodeToString(
                    OfflinePlaylistState(listOf(OfflinePlaylist("mix_$mixId", entry.title, current + next, "revision"))))).commit()
                val status = OfflineMixes(context).status().single()
                assertTrue(status.mix.pending.isEmpty())
                assertEquals(current, status.mix.tracks)
                assertEquals(current.size, status.playableCount)
                assertEquals(current, OfflinePlaylists(context).observe().first().playlists.single().tracks)
                assertTrue(status.message.contains(if (current.isEmpty()) "No tracks could download" else "Saved music is still available"))
            }
        } finally { loadKoinModules(module { single<DownloadHandler> { original } }) }
    }
    @Test fun removingMixKeepsDownloadOwnershipSafeAndDoesNotReturnAtRefresh() = runBlocking {
        val store = OfflineMixes(context); val initial = store.save(payload())
        context.getSharedPreferences("offline_artist_mixes", Context.MODE_PRIVATE).edit()
            .putString("mixes", Json.encodeToString(listOf(initial.copy(tracks = listOf(track(1)), retired = listOf(track(2).videoId))))).commit()
        val state = OfflinePlaylistState(listOf(OfflinePlaylist("mix_$mixId", initial.title, listOf(track(1)), "revision"),
            OfflinePlaylist("another-playlist", "Other music", listOf(track(3)), "revision")),
            owned = (1..3).associate { track(it).videoId to 100L })
        context.getSharedPreferences("offline_playlists", Context.MODE_PRIVATE).edit().putString("state", Json.encodeToString(state)).commit()
        store.remove(mixId, initial.revision)
        val remaining = OfflinePlaylists(context).observe().first()
        assertTrue(store.list().isEmpty()); assertEquals("another-playlist", remaining.playlists.single().id)
        assertEquals(setOf(track(3).videoId), remaining.owned.keys)
        assertTrue(store.refresh()); assertTrue(store.list().isEmpty())
    }
    @Test fun shortcutPersistsWithoutRecoveryContextAndRejectsArtists() {
        val store = MusicShortcuts(context)
        val target = CatalogItem(CatalogKind.SONG, track(1).videoId, "Midnight City", replaces = track(2).videoId)
        store.set(2, target)
        assertEquals(target.copy(replaces = ""), MusicShortcuts(context).get(2))
        assertThrows(IllegalArgumentException::class.java) { store.set(4, target) }
        assertThrows(IllegalArgumentException::class.java) { store.set(0, CatalogItem(CatalogKind.ARTIST, "UC_artist", "M83")) }
        store.set(2, null); assertNull(MusicShortcuts(context).get(2))
    }
}
