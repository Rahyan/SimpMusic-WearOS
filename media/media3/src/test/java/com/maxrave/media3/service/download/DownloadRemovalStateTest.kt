package com.maxrave.media3.service.download

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.*
import com.maxrave.common.MERGING_DATA_TYPE
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Drive the real native listener and serialized Room/state projection; no network or decoder. */
class DownloadRemovalStateTest {
    private class Fixture : AutoCloseable {
        val states = ConcurrentHashMap<String, Int>()
        val writes = CopyOnWriteArrayList<Pair<String, Int>>()
        private val nativeFiles = ConcurrentHashMap<String, Download>()
        var beforeWrite: suspend (String, Int) -> Unit = { _, _ -> }
        private fun song(id: String) = SongEntity(videoId = id, duration = "1:00", durationSeconds = 60,
            isAvailable = true, isExplicit = false, likeStatus = "", title = "Saved $id", videoType = "",
            category = null, resultType = null, downloadState = states[id] ?: 0)
        private val songs = object : SongRepository by mock(SongRepository::class.java) {
            override fun getSongById(id: String) = flow {
                emit(song(id))
            }
            override fun getSongsByListVideoId(listVideoId: List<String>) = flow { emit(listVideoId.map(::song)) }
            override suspend fun recoverDownloadedSong(song: SongEntity): Boolean {
                updateDownloadState(song.videoId, DownloadState.STATE_DOWNLOADED)
                return true
            }
            override suspend fun updateDownloadState(videoId: String, downloadState: Int) {
                beforeWrite(videoId, downloadState)
                states[videoId] = downloadState
                writes += videoId to downloadState
            }
        }
        private val index = mock(WritableDownloadIndex::class.java).also {
            `when`(it.getDownloads()).thenAnswer { cursor(nativeFiles.values.toList()) }
            `when`(it.getDownloads(Download.STATE_COMPLETED)).thenAnswer { cursor(nativeFiles.values.filter { file -> file.state == Download.STATE_COMPLETED }) }
            `when`(it.getDownload(anyString())).thenAnswer { call -> nativeFiles[call.getArgument<String>(0)] }
        }
        private fun cursor(files: List<Download>): DownloadCursor {
            var position = -1
            return mock(DownloadCursor::class.java).also {
                `when`(it.moveToNext()).thenAnswer { ++position < files.size }
                `when`(it.download).thenAnswer { files[position] }
            }
        }
        private val notifications = mockConstruction(DownloadNotificationHelper::class.java)
        private val managers = mockConstruction(DownloadManager::class.java) { manager, _ ->
            `when`(manager.downloadIndex).thenReturn(index)
        }
        val utils: DownloadUtils
        val manager: DownloadManager
        val listener: DownloadManager.Listener
        init {
            val context = mock(Context::class.java)
            `when`(context.packageManager).thenReturn(mock(PackageManager::class.java))
            `when`(context.getSharedPreferences(anyString(), anyInt())).thenReturn(mock(SharedPreferences::class.java))
            val cache = mock(SimpleCache::class.java)
            `when`(cache.isCached(anyString(), anyLong(), anyLong())).thenReturn(true)
            utils = DownloadUtils(context, mock(SimpleCache::class.java), cache,
                mock(DataStoreManager::class.java), mock(StreamRepository::class.java), songs, mock(DatabaseProvider::class.java))
            manager = managers.constructed().single()
            val capture = ArgumentCaptor.forClass(DownloadManager.Listener::class.java)
            verify(manager, times(2)).addListener(capture.capture())
            listener = capture.allValues.last()
        }
        fun file(id: String, state: Int) = Download(DownloadRequest.Builder(id, mock(Uri::class.java)).build(), state,
            1, 2, 128, 0, 0)
        fun change(id: String, state: Int) { val file = file(id, state); nativeFiles[id] = file; listener.onDownloadChanged(manager, file, null) }
        fun remove(id: String) { nativeFiles.remove(id); listener.onDownloadRemoved(manager, file(id, Download.STATE_REMOVING)) }
        suspend fun await(condition: () -> Boolean) { withTimeout(5_000) { while (!condition()) delay(5) } }
        override fun close() {
            val scope = DownloadUtils::class.java.getDeclaredField("coroutineScope").apply { isAccessible = true }.get(utils) as CoroutineScope
            scope.cancel()
            managers.close(); notifications.close()
        }
    }

    @Test fun removingCompletedAudioClearsThePlayerAndRoomWithoutRestarting() = runBlocking {
        Fixture().use { f ->
            f.change("one", Download.STATE_COMPLETED)
            f.await { f.states["one"] == DownloadState.STATE_DOWNLOADED }
            f.change("one", Download.STATE_REMOVING)
            f.remove("one")
            f.await { f.states["one"] == DownloadState.STATE_NOT_DOWNLOADED && "one" !in f.utils.downloadTask.value }
            assertFalse(f.utils.downloads.value.containsKey("one"))
            assertFalse(f.utils.downloadingVideoIds.value.contains("one"))
        }
    }

    @Test fun removingOptionalVideoKeepsCompleteAudioAndItsCompletionDate() = runBlocking {
        Fixture().use { f ->
            f.change("one", Download.STATE_COMPLETED)
            f.await { f.states["one"] == DownloadState.STATE_DOWNLOADED }
            f.change(MERGING_DATA_TYPE.VIDEO + "one", Download.STATE_COMPLETED)
            f.remove(MERGING_DATA_TYPE.VIDEO + "one")
            f.change("barrier", Download.STATE_QUEUED)
            f.await { f.states["barrier"] == DownloadState.STATE_PREPARING }
            assertEquals(DownloadState.STATE_DOWNLOADED, f.utils.downloadTask.value["one"])
            assertEquals(Download.STATE_COMPLETED, f.utils.downloads.value["one"]?.first?.state)
            assertNull(f.utils.downloads.value["one"]?.second)
            assertEquals(1, f.writes.count { it == "one" to DownloadState.STATE_DOWNLOADED })
        }
    }

    @Test fun anOlderDatabaseWriteCannotResurrectARemovedDownload() = runBlocking {
        Fixture().use { f ->
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            f.beforeWrite = { id, state -> if (id == "one" && state == DownloadState.STATE_DOWNLOADED) {
                entered.complete(Unit); release.await()
            } }
            f.change("one", Download.STATE_COMPLETED)
            withTimeout(5_000) { entered.await() }
            f.remove("one")
            release.complete(Unit)
            f.await { f.states["one"] == DownloadState.STATE_NOT_DOWNLOADED && "one" !in f.utils.downloadTask.value }
            assertEquals("one" to DownloadState.STATE_NOT_DOWNLOADED, f.writes.last())
        }
    }

    @Test fun requestingTheSameSongAgainAfterRemovalStillQueuesNormally() = runBlocking {
        Fixture().use { f ->
            f.change("one", Download.STATE_COMPLETED)
            f.await { f.states["one"] == DownloadState.STATE_DOWNLOADED }
            f.remove("one")
            f.change("one", Download.STATE_QUEUED)
            f.await { f.states["one"] == DownloadState.STATE_PREPARING }
            assertEquals(DownloadState.STATE_PREPARING, f.utils.downloadTask.value["one"])
        }
    }

    @Test fun clearingTheNativeQueueClearsAllPublishedProgressRows() = runBlocking {
        Fixture().use { f ->
            f.change("one", Download.STATE_COMPLETED); f.change("two", Download.STATE_DOWNLOADING)
            f.await { f.states.size == 2 }
            f.utils.removeAllDownloads()
            verify(f.manager).removeAllDownloads()
            assertEquals(DownloadState.STATE_DOWNLOADED, f.states["one"])
            f.remove("one"); f.remove("two")
            f.await { f.states.values.all { it == DownloadState.STATE_NOT_DOWNLOADED } && f.utils.downloadTask.value.isEmpty() }
            assertTrue(f.utils.downloadingVideoIds.value.isEmpty())
        }
    }

    @Test fun removalBeforeTheFirstUiSnapshotStillClearsPersistedMetadata() = runBlocking {
        Fixture().use { f ->
            f.states["one"] = DownloadState.STATE_DOWNLOADED
            f.remove("one")
            f.await { f.states["one"] == DownloadState.STATE_NOT_DOWNLOADED && "one" !in f.utils.downloadTask.value }
            assertFalse(f.utils.downloads.value.containsKey("one"))
        }
    }

    @Test fun aConcurrentMetadataRepairCannotResurrectADeletedFile() = runBlocking {
        Fixture().use { f ->
            f.change("one", Download.STATE_COMPLETED)
            f.await { f.states["one"] == DownloadState.STATE_DOWNLOADED }
            f.states["one"] = DownloadState.STATE_NOT_DOWNLOADED
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            f.beforeWrite = { id, state -> if (id == "one" && state == DownloadState.STATE_DOWNLOADED) {
                entered.complete(Unit); release.await()
            } }
            val repair = async { f.utils.recoverCompletedDownloads(force = true) }
            withTimeout(5_000) { entered.await() }
            f.remove("one")
            f.await { f.utils.downloadTask.value["one"] != DownloadState.STATE_DOWNLOADED }
            release.complete(Unit)
            repair.await()
            f.await { f.states["one"] == DownloadState.STATE_NOT_DOWNLOADED && "one" !in f.utils.downloadTask.value }
        }
    }

    @Test fun anAudioIdContainingTheWordVideoIsNotAnOptionalVideoRequest() = runBlocking {
        Fixture().use { f ->
            val id = "abVideocdef"
            f.change(id, Download.STATE_COMPLETED)
            f.await { f.states[id] == DownloadState.STATE_DOWNLOADED }
            assertNotNull(f.utils.downloads.value[id]?.first)
            assertNull(f.utils.downloads.value[id]?.second)
            f.remove(id)
            f.await { f.states[id] == DownloadState.STATE_NOT_DOWNLOADED }
        }
    }
}
