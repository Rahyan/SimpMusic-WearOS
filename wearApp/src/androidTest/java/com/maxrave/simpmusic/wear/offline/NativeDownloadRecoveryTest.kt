package com.maxrave.simpmusic.wear.offline

import android.net.Uri
import androidx.media3.datasource.*
import androidx.media3.datasource.cache.*
import androidx.media3.exoplayer.offline.*
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Intent
import android.os.Build
import com.maxrave.common.*
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.utils.toTrack
import com.maxrave.simpmusic.wear.WearMainActivity
import com.maxrave.simpmusic.wear.tile.MusicShortcuts
import com.maxrave.simpmusic.wear.tile.SimpMusicTileService
import com.maxrave.simpmusic.wear.wearable.*
import org.json.JSONArray
import org.json.JSONObject
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.repository.SongRepository
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.util.UUID

/** Real Room/index/cache acceptance, restricted to disposable test installations. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativeDownloadRecoveryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var downloads: DownloadHandler
    private lateinit var songs: SongRepository
    private lateinit var cache: SimpleCache
    private lateinit var index: DefaultDownloadIndex
    private val ownedIds = mutableListOf<String>()
    private var previousOffline = false
    private var previousReady = emptySet<String>()
    private var networkOpens = 0

    @Before fun isolate() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(context.packageName == "io.github.rahyan.simpmusicwear.experience.dev" ||
            (context.packageName == "io.github.rahyan.simpmusicwear.offline.dev" && args.getString("expectedModel") == Build.MODEL))
        assumeTrue(InstrumentationRegistry.getArguments().getString("downloadRecovery") == "true")
        val app = context.applicationContext as WearSimpMusicApplication
        app.offlineScheduling?.join()
        app.preparePlaybackCaches()
        downloads = withContext(Dispatchers.Main) { GlobalContext.get().get<DownloadHandler>() }
        songs = GlobalContext.get().get()
        cache = downloads.javaClass.getDeclaredField("downloadCache").apply { isAccessible = true }.get(downloads) as SimpleCache
        val manager = downloads.javaClass.getDeclaredField("downloadManager").apply { isAccessible = true }.get(downloads) as DownloadManager
        withTimeout(15_000) { while (!withContext(Dispatchers.Main) { manager.isInitialized }) delay(20) }
        index = manager.downloadIndex as DefaultDownloadIndex
        previousOffline = WatchOfflinePolicy.enabled
        previousReady = WatchOfflinePolicy.readyIds
        WatchOfflinePolicy.enabled = true
    }

    @After fun restore() = runBlocking {
        if (!::index.isInitialized) return@runBlocking
        withContext(Dispatchers.IO) {
            ownedIds.forEach { id -> index.removeDownload(id); cache.removeResource(id) }
        }
        WatchOfflinePolicy.enabled = previousOffline
        WatchOfflinePolicy.readyIds = previousReady
    }

    @Test fun existingCacheFilesBecomeVisibleOfflineWithoutRedownloadOrMetadataLoss() = runBlocking {
        withContext(Dispatchers.IO) {
            val bytes = wav()
            val orphan = seed("Previously downloaded song", bytes)
            val existing = seed("Incoming request title", bytes)
            val partial = seed("Incomplete cache", bytes.copyOfRange(0, bytes.size / 2), length = bytes.size.toLong())
            val active = seed("Still downloading", bytes, state = Download.STATE_DOWNLOADING)
            val old = LocalDateTime.of(2024, 2, 3, 4, 5)
            val original = SongEntity(videoId = existing, title = "My existing title", duration = "1:00", durationSeconds = 60,
                isAvailable = true, isExplicit = false, likeStatus = "", videoType = "", category = null, resultType = null,
                liked = true, totalPlayTime = 12345, inLibrary = old, downloadedAt = old, favoriteAt = old)
            songs.insertSong(original).first()
            assertNull(songs.getSongById(orphan).first())
            val before = read(orphan)

            val ready = OfflineMode(context).refreshReady(forceMetadataRepair = true)
            assertTrue(orphan in ready && existing in ready)
            assertFalse(partial in ready || active in ready)
            val restored = requireNotNull(songs.getSongById(orphan).first())
            assertEquals("Previously downloaded song", restored.title)
            assertEquals(DownloadState.STATE_DOWNLOADED, restored.downloadState)
            assertEquals(original.copy(downloadState = DownloadState.STATE_DOWNLOADED), songs.getSongById(existing).first())
            assertNull(songs.getSongById(partial).first())
            assertNull(songs.getSongById(active).first())
            assertTrue(OfflineLibrary(context).tracks().map { it.videoId }.containsAll(listOf(orphan, existing)))
            assertEquals(0, downloads.recoverCompletedDownloads(force = true))
            assertArrayEquals(before, read(orphan))
            assertArrayEquals(bytes, read(existing))
            assertEquals(0, networkOpens)
        }
    }

    private suspend fun silentTracks() = withContext(Dispatchers.IO) {
        // The watch uses MP4 and WebM extractors. Each fixture is 15 seconds of
        // digital silence (ffmpeg anullsrc encoded as AAC and Opus).
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val ids = listOf("silence.m4a", "silence.webm", "silence.m4a").mapIndexed { i, file ->
            seed("Silent fixture $i", assets.open(file).use { it.readBytes() })
        }
        OfflineMode(context).refreshReady(forceMetadataRepair = true)
        ids.map { requireNotNull(songs.getSongById(it).first()).toTrack().copy(artists = null, thumbnails = emptyList()) }
    }

    @Test fun offlineEntriesAndPartialPlaylistEdits(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlinePaths") == "true")
        val records = silentTracks()
        val tracks = List(31) { records[it % 3] }
        val store = OfflinePlaylists(context)
        val source = "VLPLshortcutFixture"
        check(store.collection(source) == null)
        val catalog = WatchCatalog(context)
        val tools = WatchMusicTools(context)
        val item = CatalogItem(CatalogKind.PLAYLIST, source.drop(2), "Saved songs")
        val id = System.currentTimeMillis()
        fun command(op: MusicToolOperation) = JSONObject().put("operation", op.name).put("id", id)
            .put("paged", true).put("item", item.toJson())
        try {
            // Use the same lock and revision updates as a real watch. Startup recovery can
            // otherwise race a fixture writing directly into SharedPreferences.
            store.pin(source, item.title, tracks, partial = true)
            store.pause(source)
            fun tapTile(action: String) {
                context.startActivity(Intent(context, WearMainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(SimpMusicTileService.EXTRA_TILE_ACTION, action))
            }
            MusicShortcuts(context).set(1, item)
            val handler = withContext(Dispatchers.Main) { GlobalContext.get().get<MediaPlayerHandler>() }
            var attempt = 0
            suspend fun verify(ids: List<String>, shuffle: Boolean = false, play: suspend () -> Unit) {
                android.util.Log.i("OfflineProbe", "Start ${++attempt}, ${ids.size} tracks")
                WatchOfflinePolicy.readyIds = emptySet() // Simulate a cold service before a screen refreshes its list.
                withTimeout(30_000) { play() }
                try {
                    val started = withTimeoutOrNull(20_000) {
                        while (!withContext(Dispatchers.Main) {
                            handler.player.isPlaying && handler.player.currentPosition >= 100 &&
                                handler.player.mediaItemCount == ids.size
                        }) delay(50)
                        true
                    }
                    if (started != true) withContext(Dispatchers.Main) {
                        fail("Start $attempt failed. Expected ${ids.size}, found ${handler.player.mediaItemCount}, " +
                            "position ${handler.player.currentPosition}, player state ${handler.player.playbackState}")
                    }
                    val actual = handler.queueData.value!!.data.listTracks.map { it.videoId }
                    assertEquals(if (shuffle) ids.sorted() else ids, if (shuffle) actual.sorted() else actual)
                    withContext(Dispatchers.Main) {
                        actual.forEachIndexed { i, row -> assertEquals(row, handler.player.getMediaItemAt(i)?.mediaId) }
                    }
                } finally { withContext(Dispatchers.Main) { handler.player.pause() } }
            }
            val ids = tracks.map { it.videoId }
            val library = OfflineLibrary(context)
            verify(ids) { catalog.command(item, CatalogCommand.PLAY) }
            // Selecting a repeated entry past the original 100-item boundary must preserve its position.
            val longList = List(124) { records[it % records.size] }
            verify(longList.map { it.videoId }) {
                downloads.verifiedForPlayback()
                withContext(Dispatchers.Main) {
                    handler.resetSongAndQueue()
                    handler.setQueueData(QueueData.Data(longList, longList[101], "wear_downloads", "Saved music", PlaylistType.PLAYLIST))
                    handler.loadMediaItem(longList[101], Config.PLAYLIST_CLICK, 101)
                }
            }
            withContext(Dispatchers.Main) { assertEquals(101, handler.player.currentMediaItemIndex) }
            verify(ids.take(2)) {
                catalog.command(item, CatalogCommand.PLAY)
                library.play(handler, tracks.take(2))
            }
            verify(ids) { tapTile("shortcut:1") }
            verify(ids) { store.play(source, handler) }
            verify(ids) { catalog.command(item.copy(id = source), CatalogCommand.PLAY) }
            WatchOfflinePolicy.enabled = false
            verify(ids) { catalog.command(item, CatalogCommand.PLAY) }
            WatchOfflinePolicy.enabled = true
            verify(listOf(ids[1])) { catalog.command(CatalogItem(CatalogKind.SONG, ids[1], "Second"), CatalogCommand.PLAY) }
            verify(ids.take(3), shuffle = true) { library.play(handler) }
            val downloads = item.copy(id = SHUFFLE_DOWNLOADS_ID)
            verify(ids.take(3), shuffle = true) { catalog.command(downloads, CatalogCommand.PLAY) }
            suspend fun previewOf(sourceItem: CatalogItem) = tools.execute(
                command(MusicToolOperation.PREVIEW_PLAYLIST_ADD).put("item", sourceItem.toJson())
            )
            val allDownloads = previewOf(downloads)
            assertEquals(3, allDownloads.getInt("count"))
            assertFalse(allDownloads.getBoolean("partial"))
            val album = CatalogItem(CatalogKind.ALBUM, "MPREbOfflineFixture", "Saved album")
            store.pin("album_" + album.id, album.title, tracks.take(3))
            try {
                verify(ids.take(3)) { catalog.command(album, CatalogCommand.PLAY) }
            } finally { store.unpin("album_" + album.id) }
            val queue = OfflineQueue(context)
            try {
                queue.prepare(tracks.take(3), chargingOnly = true)
                val savedQueue = item.copy(id = "queue")
                verify(ids.take(3)) { catalog.command(savedQueue, CatalogCommand.PLAY) }
                val offline = previewOf(savedQueue)
                assertEquals(3, offline.getInt("count"))
                assertFalse(offline.getBoolean("partial"))
                WatchOfflinePolicy.enabled = false
                try {
                    assertEquals(offline.getString("sourceRevision"), previewOf(savedQueue).getString("sourceRevision"))
                    assertTrue(runCatching { catalog.command(savedQueue, CatalogCommand.DOWNLOAD) }.isFailure)
                } finally { WatchOfflinePolicy.enabled = true }
                verify(ids.take(3)) { tapTile(SimpMusicTileService.ACTION_OFFLINE) }
            } finally { queue.clear() }
            val missing = tracks.first().copy(videoId = "unavailable")
            verify(ids.take(2)) { library.play(handler, listOf(missing) + tracks.take(2)) }
            val previous = handler.queueData.value!!.data
            assertTrue(runCatching { library.play(handler, listOf(missing)) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(previous, handler.queueData.value!!.data)
            // A saved mix can outlive a failed refresh. Keep the previous generation playable.
            val mix = OfflineMix("fixture", "Last mix", listOf("Fixture"), 30, 0, "one", tracks = tracks.take(3),
                pending = listOf(missing))
            val prefs = context.getSharedPreferences("offline_artist_mixes", android.content.Context.MODE_PRIVATE)
            check(OfflineMixes(context).list().isEmpty())
            check(prefs.edit().putString("mixes", Json.encodeToString(listOf(mix))).commit())
            try {
                verify(ids.take(3)) { catalog.command(item.copy(id = "mix_fixture"), CatalogCommand.PLAY) }
            } finally { check(prefs.edit().remove("mixes").commit()) }

            suspend fun replaceFirst(replacement: Track?) {
                store.replaceRecording(source, ids.first(), replacement, requireNotNull(store.collection(source)).revision)
            }
            replaceFirst(records[1])
            verify(ids.map { if (it == ids.first()) ids[1] else it }) { catalog.command(item, CatalogCommand.PLAY) }
            replaceFirst(null)

            val preview = tools.execute(command(MusicToolOperation.PREVIEW_PLAYLIST_ADD))
            assertEquals(31, preview.getInt("count"))
            assertTrue(preview.getBoolean("partial"))
            val initial = tools.execute(command(MusicToolOperation.CREATE_PLAYLIST).put("title", "Copies").put("tracks", JSONArray()))
            // A pre-0.4.2 client has no source preview and must not silently copy a partial list.
            assertTrue(runCatching { tools.execute(command(MusicToolOperation.ADD_TO_PLAYLIST)
                .put("revision", initial.getString("revision"))) }.isFailure)
            assertEquals(0, tools.execute(command(MusicToolOperation.PLAYLIST)).getInt("total"))
            fun add(revision: String) = command(MusicToolOperation.ADD_TO_PLAYLIST)
                .put("revision", revision).put("sourceRevision", preview.getString("sourceRevision"))
            store.setTrackLimit(source, 20)
            val limited = tools.execute(command(MusicToolOperation.PREVIEW_PLAYLIST_ADD))
            verify(ids.take(20)) { catalog.command(item, CatalogCommand.PLAY) }
            assertEquals(20, limited.getInt("count"))
            assertNotEquals(preview.getString("sourceRevision"), limited.getString("sourceRevision"))
            val conflict = runCatching { tools.execute(add(initial.getString("revision"))) }.exceptionOrNull()
            assertTrue(conflict is IllegalArgumentException && conflict.message.orEmpty().contains("playlist changed"))
            store.setTrackLimit(source, 0)
            val restored = tools.execute(command(MusicToolOperation.PREVIEW_PLAYLIST_ADD))
            assertEquals(31, restored.getInt("count"))
            assertEquals(preview.getString("sourceRevision"), restored.getString("sourceRevision"))
            var page = initial
            repeat(4) {
                assertEquals(31, tools.execute(add(page.getString("revision"))).getInt("added"))
                page = tools.execute(command(MusicToolOperation.PLAYLIST))
            }
            verify(List(124) { ids[it % ids.size] }) { catalog.command(item.copy(id = "local_$id"), CatalogCommand.PLAY) }
            assertEquals(124, page.getInt("total"))
            val next = tools.execute(command(MusicToolOperation.PLAYLIST).put("offset", page.getInt("nextOffset"))
                .put("revision", page.getString("revision")))
            assertEquals(24, next.getJSONArray("tracks").length())
            val edit = command(MusicToolOperation.SAVE_PLAYLIST).put("title", "Reversed")
                .put("revision", page.getString("revision")).put("order", JSONArray((123 downTo 1).toList()))
            val changed = tools.execute(edit)
            assertEquals(123, changed.getInt("total"))
            assertTrue(runCatching { tools.execute(edit) }.isFailure)
            assertTrue(runCatching { tools.execute(command(MusicToolOperation.PLAYLIST)
                .put("offset", 100).put("revision", page.getString("revision"))) }.isFailure)
            val append = command(MusicToolOperation.ADD_TO_PLAYLIST).put("item", downloads.toJson())
                .put("revision", changed.getString("revision"))
                .put("sourceRevision", allDownloads.getString("sourceRevision"))
            assertEquals(3, tools.execute(append).getInt("added"))
            val appended = tools.execute(command(MusicToolOperation.PLAYLIST))
            assertEquals(126, appended.getInt("total"))
            tools.execute(command(MusicToolOperation.DELETE_PLAYLIST).put("revision", appended.getString("revision")))
            // Removing bytes while the index still reports "completed" must not poison the queue.
            withContext(Dispatchers.IO) { cache.removeResource(ids.first()) }
            val remaining = previewOf(downloads)
            assertEquals(2, remaining.getInt("count"))
            assertNotEquals(allDownloads.getString("sourceRevision"), remaining.getString("sourceRevision"))
            verify(ids.filterNot { it == ids.first() }) { catalog.command(item, CatalogCommand.PLAY) }
            store.setTrackLimit(source, 1)
            val valid = handler.queueData.value!!.data
            assertTrue(runCatching { catalog.command(item, CatalogCommand.PLAY) }.isFailure)
            assertEquals(valid, handler.queueData.value!!.data)
        } finally {
            MusicShortcuts(context).set(1, null)
            store.unpin(source)
        }
    }

    @Test fun repeatedStartsReplaceLargeQueuesWithoutLateAppends(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("stressOffline") == "true")
        val tracks = silentTracks()
        val library = OfflineLibrary(context)
        com.maxrave.media3.service.PlaybackServiceConnection.get(context).ensureConnected()
        val handler = withContext(Dispatchers.Main) { GlobalContext.get().get<MediaPlayerHandler>() }
        val large = List(1_001) { tracks[it % tracks.size] }
        suspend fun expectQueue(expected: List<Track>) {
            val ids = expected.map { it.videoId }
            withTimeout(45_000) {
                while (!withContext(Dispatchers.Main) {
                    handler.player.mediaItemCount == ids.size && handler.player.currentPosition >= 100 && handler.player.isPlaying
                }) delay(50)
            }
            delay(500) // Give any stale append time to reach the main thread.
            withContext(Dispatchers.Main) {
                assertEquals(ids, handler.queueData.value!!.data.listTracks.map { it.videoId })
                assertEquals(ids, List(handler.player.mediaItemCount) { handler.player.getMediaItemAt(it)?.mediaId })
            }
        }
        try {
            library.play(handler, large)
            expectQueue(large)
            repeat(4) { round ->
                // Start each new request without waiting for the previous timeline or decoder.
                repeat(4) { i -> library.play(handler, large.take(1_001 - i * 199)) }
                val target = if (round % 2 == 0) tracks.reversed() else listOf(tracks[1])
                library.play(handler, target)
                expectQueue(target)
            }
        } finally { withContext(Dispatchers.Main) { handler.player.pause() } }
    }

    /** For the companion's separate Data Layer run. The disposable package is removed afterwards. */
    @Test fun stagePairedFixture(): Unit = runBlocking {
        assumeTrue(context.packageName == "io.github.rahyan.simpmusicwear.offline.dev" &&
            InstrumentationRegistry.getArguments().getString("stageOffline") == "true")
        val tracks = silentTracks()
        OfflineMode(context).setEnabled(true)
        val store = OfflinePlaylists(context)
        store.pin("VLPLshortcutFixture", "Saved songs", List(31) { tracks[it % 3] }, partial = true)
        store.pause("VLPLshortcutFixture")
        MusicShortcuts(context).set(1, CatalogItem(CatalogKind.PLAYLIST, "PLshortcutFixture", "Saved songs"))
        MusicShortcuts(context).set(2, CatalogItem(CatalogKind.SONG, tracks[1].videoId, tracks[1].title))
        ownedIds.clear()
    }

    private fun seed(title: String, bytes: ByteArray, length: Long = bytes.size.toLong(), state: Int = Download.STATE_COMPLETED): String {
        val id = "r" + UUID.randomUUID().toString().replace("-", "").take(10)
        ownedIds += id
        val hole = cache.startReadWrite(id, 0, length)
        val sink = CacheDataSink.Factory().setCache(cache).createDataSink()
        try {
            sink.open(DataSpec.Builder().setUri("https://fixture.invalid/audio").setKey(id).setLength(bytes.size.toLong()).build())
            sink.write(bytes, 0, bytes.size)
        } finally { sink.close(); cache.releaseHoleSpan(hole) }
        val metadata = ContentMetadataMutations()
        ContentMetadataMutations.setContentLength(metadata, length)
        cache.applyContentMetadataMutations(id, metadata)
        val request = DownloadRequest.Builder(id, Uri.parse("simpmusic-download://audio/$id?quality=balanced&request=fixture"))
            .setCustomCacheKey(id).setData(title.toByteArray()).build()
        val time = System.currentTimeMillis() - 86_400_000
        val progress = DownloadProgress().apply { bytesDownloaded = bytes.size.toLong(); percentDownloaded = 100f }
        index.putDownload(Download(request, state, time, time, length, 0, 0, progress))
        return id
    }

    private fun read(id: String): ByteArray {
        val source = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory {
            object : DataSource {
                override fun addTransferListener(transferListener: TransferListener) = Unit
                override fun open(dataSpec: DataSpec): Long { networkOpens++; error("Recovery must not fetch audio") }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = error("No upstream reads")
                override fun getUri(): Uri? = null
                override fun close() = Unit
            }
        }.createDataSource()
        val output = ByteArrayOutputStream()
        try {
            source.open(DataSpec.Builder().setUri("https://fixture.invalid/audio").setKey(id).build())
            val buffer = ByteArray(4096)
            while (true) { val count = source.read(buffer, 0, buffer.size); if (count < 0) break; output.write(buffer, 0, count) }
        } finally { source.close() }
        return output.toByteArray()
    }

    private fun wav(): ByteArray {
        val payload = ByteArray(16_000)
        val buffer = java.nio.ByteBuffer.allocate(44 + payload.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + payload.size).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(payload.size).put(payload)
        return buffer.array()
    }
}
