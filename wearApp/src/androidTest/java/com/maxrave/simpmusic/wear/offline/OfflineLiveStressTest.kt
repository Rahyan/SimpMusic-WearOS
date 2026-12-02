package com.maxrave.simpmusic.wear.offline

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import com.maxrave.simpmusic.wear.WearMainActivity
import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.models.SectionListRenderer
import com.maxrave.kotlinytmusicscraper.models.response.BrowseResponse
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext
import org.koin.core.qualifier.named
import java.io.File

/** Opt-in, guest-only real-service diagnostic. Its capped sample and state belong to a disposable app. */
class OfflineLiveStressTest {
    @Test fun guestPlaylistDownloadDiagnostic() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "io.github.rahyan.simpmusicwear.offline.dev")
        assumeTrue(args.getString("offlineLiveStress") == "true")
        val app = context.applicationContext as WearSimpMusicApplication
        app.offlineScheduling?.join()
        val koin = GlobalContext.get()
        assertEquals("This diagnostic must not use an account session", DataStoreManager.FALSE,
            koin.get<DataStoreManager>().loggedIn.first())
        val prefs = context.getSharedPreferences("offline_live_stress", Context.MODE_PRIVATE)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val output = File(context.filesDir, "offline-live-stress.json")
        val report = if (output.exists()) JSONObject(output.readText()) else JSONObject()
        when (args.getString("stage")) {
            "metadata" -> {
                val repository = koin.get<PlaylistRepository>()
                val client = repository.javaClass.getDeclaredField("youTube").apply { isAccessible = true }.get(repository) as YouTube
                val results = JSONArray()
                val prior = report.getJSONArray("playlists")
                repeat(prior.length()) { index ->
                    val source = prior.getJSONObject(index)
                    val raw = withTimeoutOrNull(30_000) {
                        client.customQuery(browseId = "VL" + source.getString("id").removePrefix("VL"), setLogin = false).getOrNull()
                    }
                    val primary = raw?.contents?.twoColumnBrowseResultsRenderer?.tabs?.firstOrNull()?.tabRenderer?.content?.sectionListRenderer
                    val secondary = raw?.contents?.twoColumnBrowseResultsRenderer?.secondaryContents?.sectionListRenderer
                    val header = raw?.header?.musicDetailHeaderRenderer ?: raw?.header?.musicEditablePlaylistDetailHeaderRenderer ?:
                        primary?.contents?.firstOrNull()?.musicResponsiveHeaderRenderer ?:
                        primary?.contents?.firstOrNull()?.musicEditablePlaylistDetailHeaderRenderer?.header?.musicResponsiveHeaderRenderer
                    val counts = when (header) {
                        is BrowseResponse.Header.MusicDetailHeaderRenderer -> header.secondSubtitle.runs?.map { it.text }
                        is BrowseResponse.Header.MusicEditablePlaylistDetailHeaderRenderer ->
                            header.header.musicDetailHeaderRenderer?.secondSubtitle?.runs?.map { it.text } ?:
                                header.header.musicResponsiveHeaderRenderer?.secondSubtitle?.runs?.map { it.text }
                        is SectionListRenderer.Content.MusicResponsiveHeaderRenderer -> header.secondSubtitle?.runs?.map { it.text }
                        else -> null
                    }
                    val selected = counts?.let { if (it.size >= 5) it.getOrNull(2) else it.firstOrNull() }
                    val shelves = (primary?.contents.orEmpty() + secondary?.contents.orEmpty()).mapNotNull { it.musicPlaylistShelfRenderer }
                    val decoded = withTimeoutOrNull(30_000) { repository.getFullPlaylistData(source.getString("id")).first().data }
                    val decodedIds = decoded?.tracks.orEmpty().mapTo(mutableSetOf()) { it.videoId }
                    val skipped = JSONArray()
                    shelves.flatMap { it.contents.orEmpty() }.mapNotNull { it.musicResponsiveListItemRenderer }
                        .filter { it.playlistItemData?.videoId !in decodedIds }.forEach { row ->
                            skipped.put(JSONObject().put("id", row.playlistItemData?.videoId ?: "")
                                .put("title", row.flexColumns.firstOrNull()?.musicResponsiveListItemFlexColumnRenderer?.text?.runs.orEmpty().joinToString("") { it.text }))
                        }
                    results.put(JSONObject().put("id", source.getString("id")).put("header", header?.javaClass?.simpleName ?: "none")
                        .put("countTexts", JSONArray(counts.orEmpty())).put("selectedCount", selected ?: "")
                        .put("countMatches", com.maxrave.common.matchesReportedPlaylistCount(selected, source.getInt("decoded")))
                        .put("skippedRows", skipped).put("shelves", shelves.size).put("initialMembers", shelves.sumOf { shelf ->
                            shelf.contents.orEmpty().count { it.musicResponsiveListItemRenderer != null }
                        }))
                }
                report.put("metadata", results)
                output.writeText(report.toString(2))
                println("Public header/count diagnostics recorded for ${results.length()} playlists")
            }
            "discover" -> {
                val query = args.getString("query") ?: "M83 official music videos"
                val sampleSize = (args.getString("sampleSize")?.toIntOrNull() ?: 8).also { require(it in 8..50) }
                val candidates = args.getString("playlistId")?.let { id ->
                    require(id.removePrefix("VL").startsWith("PL"))
                    listOf(Triple(id, "Public fixture", ""))
                } ?: withTimeout(30_000) { koin.get<SearchRepository>().getSearchDataPlaylist(query).first() }.data.orEmpty()
                    .filter { it.browseId.removePrefix("VL").startsWith("PL") }.take(3)
                    .map { Triple(it.browseId, it.title, it.itemCount) }
                assertTrue("No public playlists were returned for the diagnostic query", candidates.isNotEmpty())
                val results = JSONArray()
                var selection: List<Track>? = null
                for (candidate in candidates) {
                    val result = withTimeoutOrNull(45_000) {
                        koin.get<PlaylistRepository>().getFullPlaylistData(candidate.first).first()
                    }
                    val playlist = result?.data
                    results.put(JSONObject().put("id", candidate.first).put("title", playlist?.title ?: candidate.second)
                        .put("searchCount", candidate.third).put("decoded", playlist?.tracks?.size ?: 0)
                        .put("complete", playlist?.isComplete ?: false).put("loaded", playlist != null))
                    val sample = playlist?.tracks.orEmpty().distinctBy { it.videoId }.filter {
                        it.videoId.matches(Regex("[A-Za-z0-9_-]{11}")) && it.title.isNotBlank() &&
                            (it.durationSeconds?.let { seconds -> seconds in 30..900 } == true)
                    }.take(sampleSize)
                    if (selection == null && sample.size == sampleSize) selection = sample
                }
                report.put("query", query).put("playlists", results)
                output.writeText(report.toString(2))
                val tracks = checkNotNull(selection) { "No bounded short-recording sample was available; metadata report retained" }
                check(prefs.edit().putString("tracks", json.encodeToString(tracks)).commit())
                report.put("sample", JSONArray().also { array -> tracks.forEach {
                    array.put(JSONObject().put("id", it.videoId).put("title", it.title))
                } })
                output.writeText(report.toString(2))
                println("Guest discovery: playlists=${results.length()}, distinct sample=${tracks.size}")
            }
            "prepare" -> {
                val tracks = json.decodeFromString<List<Track>>(checkNotNull(prefs.getString("tracks", null)))
                require(tracks.size in 8..50 && tracks.distinctBy { it.videoId }.size == tracks.size)
                val estimated = tracks.sumOf { com.maxrave.common.estimatedOfflineBytes(com.maxrave.common.OfflineTrackEstimate(it.videoId, it.title, it.durationSeconds)) }
                require(estimated <= 512L * 1024 * 1024 && android.os.StatFs(context.filesDir.absolutePath).availableBytes > estimated + OfflineDispatch.FREE_RESERVE)
                withContext(Dispatchers.Main) {
                    context.startActivity(Intent(context, WearMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                if (args.getString("collection") == "playlist") {
                    app.preparePlaybackCaches()
                    withContext(Dispatchers.Main) { koin.get<DownloadHandler>() }.setWatchDownloadPolicy(false)
                    OfflinePlaylists(context).pin("fixture_live_stress", "Live download test", tracks, partial = true)
                } else OfflineQueue(context).prepare(tracks, chargingOnly = false)
                report.put("prepared", true).put("collection", args.getString("collection") ?: "queue")
                output.writeText(report.toString(2))
                println("Requested ${tracks.size} distinct recordings; no playback or radio changes")
                val observeSeconds = (args.getString("observeSeconds")?.toIntOrNull() ?: 0).coerceIn(0, 120)
                if (observeSeconds > 0) {
                    val handler = withContext(Dispatchers.Main) { koin.get<DownloadHandler>() }
                    repeat(observeSeconds / 2) {
                        val inventory = handler.audioDownloadInventory()
                        report.put("progress", JSONArray().also { rows -> tracks.forEach { track ->
                            val file = inventory[track.videoId]
                            rows.put(JSONObject().put("id", track.videoId).put("state", file?.state ?: -1)
                                .put("bytes", file?.bytes ?: 0).put("length", file?.contentLength ?: -1))
                        } })
                        output.writeText(report.toString(2))
                        delay(2_000)
                    }
                }
            }
            "verifyMedia" -> {
                app.preparePlaybackCaches()
                val handler = withContext(Dispatchers.Main) { koin.get<DownloadHandler>() }
                val tracks = json.decodeFromString<List<Track>>(checkNotNull(prefs.getString("tracks", null)))
                val ready = handler.completedAudioIds()
                val selected = tracks.filter { it.videoId in ready }
                assertTrue(selected.isNotEmpty())
                val cache = koin.get<SimpleCache>(named(com.maxrave.common.Config.DOWNLOAD_CACHE))
                val factory = CacheDataSource.Factory().setCache(cache)
                    .setUpstreamDataSourceFactory(PlaceholderDataSource.FACTORY).setCacheWriteDataSinkFactory(null)
                val player = withContext(Dispatchers.Main) {
                    ExoPlayer.Builder(context).setMediaSourceFactory(ProgressiveMediaSource.Factory(factory)).build().apply {
                        setAudioAttributes(AudioAttributes.DEFAULT, false)
                        volume = 0f
                        playWhenReady = false
                    }
                }
                val rows = JSONArray()
                try {
                    suspend fun awaitReady(action: () -> Unit) = withContext(Dispatchers.Main) {
                        val finished = CompletableDeferred<Unit>()
                        val listener = object : Player.Listener {
                            override fun onPlaybackStateChanged(state: Int) {
                                if (state == Player.STATE_READY) finished.complete(Unit)
                            }
                            override fun onPlayerError(error: PlaybackException) { finished.completeExceptionally(error) }
                        }
                        player.addListener(listener)
                        try {
                            action()
                            delay(50)
                            if (player.playbackState == Player.STATE_READY) finished.complete(Unit)
                            withTimeout(15_000) { finished.await() }
                        } finally { player.removeListener(listener) }
                    }
                    for (track in selected) {
                        report.put("mediaCheckCurrentId", track.videoId).put("pausedCacheMediaChecks", rows)
                        output.writeText(report.toString(2))
                        awaitReady {
                            player.setMediaItem(MediaItem.Builder().setUri("https://offline.invalid/${track.videoId}")
                                .setMediaId(track.videoId).setCustomCacheKey(track.videoId).build())
                            player.prepare()
                        }
                        val duration = withContext(Dispatchers.Main) {
                            assertTrue("No audio track for ${track.videoId}", player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO })
                            assertFalse(player.playWhenReady)
                            player.duration
                        }
                        if (duration > 0) for (percent in listOf(70, 95)) awaitReady { player.seekTo(duration * percent / 100) }
                        rows.put(JSONObject().put("id", track.videoId).put("durationMs", duration).put("seekChecked", duration > 0))
                    }
                } finally { withContext(Dispatchers.Main + NonCancellable) { player.release() } }
                report.put("pausedCacheMediaChecks", rows)
                    .put("mediaChecksSkippedIds", JSONArray(tracks.filterNot { it.videoId in ready }.map { it.videoId }))
                output.writeText(report.toString(2))
                println("Prepared ${rows.length()} cached audio files and sought where duration is known; player stayed paused, muted and without audio focus")
            }
            "releaseProbe" -> {
                app.preparePlaybackCaches()
                val handler = withContext(Dispatchers.Main) { koin.get<DownloadHandler>() }
                val tracks = json.decodeFromString<List<Track>>(checkNotNull(prefs.getString("tracks", null))).take(8)
                val freshId = "dX3k_QDnzHE"
                require(tracks.size == 8 && tracks.any { it.videoId == freshId })
                // Remove one disposable cached file, then leave a paused selection for the minified UI.
                withContext(Dispatchers.Main) { handler.removeDownload(freshId) }
                withTimeout(30_000) {
                    while (freshId in handler.audioDownloadInventory() || freshId in handler.completedAudioIds()) delay(250)
                }
                val store = OfflinePlaylists(context)
                handler.setWatchDownloadPolicy(false)
                store.pin("fixture_release_probe", "Release download test", tracks, partial = true)
                store.pause("fixture_release_probe")
                withTimeout(30_000) {
                    while (freshId in handler.audioDownloadInventory() || freshId in handler.completedAudioIds()) delay(250)
                }
                val ready = handler.completedAudioIds()
                assertEquals(7, tracks.count { it.videoId in ready })
                report.put("releaseProbe", JSONObject().put("freshId", freshId).put("readyBeforeUpdate", 7)
                    .put("total", 8).put("paused", true))
                output.writeText(report.toString(2))
                println("Paused 7/8-ready selection prepared; only the disposable Midnight City cache was removed")
            }
            "inspect" -> {
                app.preparePlaybackCaches()
                val handler = withContext(Dispatchers.Main) { koin.get<DownloadHandler>() }
                val tracks = json.decodeFromString<List<Track>>(checkNotNull(prefs.getString("tracks", null)))
                val ready = handler.completedAudioIds(); val inventory = handler.audioDownloadInventory()
                val rows = JSONArray()
                tracks.forEach { track ->
                    val file = inventory[track.videoId]
                    rows.put(JSONObject().put("id", track.videoId).put("ready", track.videoId in ready)
                        .put("state", file?.state ?: -1).put("bytes", file?.bytes ?: 0).put("length", file?.contentLength ?: -1))
                }
                report.put("downloads", rows)
                output.writeText(report.toString(2))
                println("Real files: ready=${tracks.count { it.videoId in ready }}, failed=${tracks.count { inventory[it.videoId]?.state == DownloadHandler.STATE_FAILED }}")
            }
            "verifyCache" -> {
                app.preparePlaybackCaches()
                val handler = withContext(Dispatchers.Main) { koin.get<DownloadHandler>() }
                val tracks = json.decodeFromString<List<Track>>(checkNotNull(prefs.getString("tracks", null)))
                val inventory = handler.audioDownloadInventory()
                val selected = if (args.getString("allowTerminalFailures") == "true") {
                    assertTrue("Wait for all files to reach a terminal state", tracks.all {
                        inventory[it.videoId]?.state in setOf(DownloadHandler.STATE_COMPLETED, DownloadHandler.STATE_FAILED)
                    })
                    val failed = tracks.filter { inventory[it.videoId]?.state == DownloadHandler.STATE_FAILED }
                    report.put("cacheVerificationSkippedFailures", JSONArray(failed.map { it.videoId }))
                    tracks.filter { inventory[it.videoId]?.state == DownloadHandler.STATE_COMPLETED }
                } else tracks
                assertTrue("No completed files to verify", selected.isNotEmpty())
                val cache = koin.get<SimpleCache>(named(com.maxrave.common.Config.DOWNLOAD_CACHE))
                // PlaceholderDataSource throws on every upstream open: a hole cannot be silently fetched.
                val factory = CacheDataSource.Factory().setCache(cache)
                    .setUpstreamDataSourceFactory(PlaceholderDataSource.FACTORY).setCacheWriteDataSinkFactory(null)
                val rows = JSONArray()
                withContext(Dispatchers.IO) {
                    for (track in selected) {
                        val file = checkNotNull(inventory[track.videoId])
                        assertEquals(DownloadHandler.STATE_COMPLETED, file.state)
                        assertTrue("Missing content length for ${track.videoId}", file.contentLength > 0)
                        val length = file.contentLength
                        val buffer = ByteArray(32 * 1024)
                        for (position in listOf(0L, length * 7 / 10, length * 95 / 100)) {
                            val expected = if (position == 0L) length else minOf(64L * 1024, length - position)
                            val source = factory.createDataSource()
                            var read = 0L
                            try {
                                source.open(DataSpec.Builder().setUri(Uri.parse("https://offline.invalid/${track.videoId}"))
                                    .setKey(track.videoId).setPosition(position).setLength(expected).build())
                                while (read < expected) {
                                    val count = source.read(buffer, 0, minOf(buffer.size.toLong(), expected - read).toInt())
                                    assertTrue("Cache ended early for ${track.videoId} at ${position + read}", count > 0)
                                    read += count
                                }
                            } finally { source.close() }
                            assertEquals(expected, read)
                        }
                        rows.put(JSONObject().put("id", track.videoId).put("verifiedBytes", length).put("seekFractions", JSONArray(listOf(0.7, 0.95))))
                    }
                }
                report.put("cacheOnlyReads", rows)
                output.writeText(report.toString(2))
                println("Verified ${rows.length()} complete files and seek ranges with upstream disabled")
            }
            else -> error("Choose discover, prepare or inspect")
        }
    }
}
