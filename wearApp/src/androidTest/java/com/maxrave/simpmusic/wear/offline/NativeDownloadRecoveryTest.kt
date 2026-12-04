package com.maxrave.simpmusic.wear.offline

import android.net.Uri
import androidx.media3.datasource.*
import androidx.media3.datasource.cache.*
import androidx.media3.exoplayer.offline.*
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.WatchOfflinePolicy
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.repository.SongRepository
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.util.UUID

/** Real Room/index/cache acceptance, restricted to the disposable emulator test app. */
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
        assumeTrue(context.packageName == "io.github.rahyan.simpmusicwear.experience.dev")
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
