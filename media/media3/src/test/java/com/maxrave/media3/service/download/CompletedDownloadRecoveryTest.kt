package com.maxrave.media3.service.download

import com.maxrave.domain.data.entities.*
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.toTrack
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.IOException
import java.time.LocalDateTime

class CompletedDownloadRecoveryTest {
    private val date = LocalDateTime.of(2026, 1, 2, 3, 4)
    private fun song(id: String = "one") = SongEntity(videoId = id, title = "Existing title", duration = "3:00", durationSeconds = 180,
        isAvailable = true, isExplicit = false, likeStatus = "", videoType = "", category = null, resultType = null,
        liked = true, totalPlayTime = 42, favoriteAt = date, downloadedAt = date, inLibrary = date)
    private fun file(id: String = "one", title: String = "Saved request title") = CompletedDownloadRecovery.Audio(id, title, 0, "request-$id")

    private inner class Fixture {
        val rows = linkedMapOf<String, SongEntity>()
        var queue = emptyList<QueueEntity>()
        var complete = true
        var failOnce = false
        var lookups = 0
        var writes = 0
        var onValidation: (() -> Unit)? = null
        val repository = object : SongRepository by mock(SongRepository::class.java, { invocation ->
            error("Unexpected repository/network call: ${invocation.method.name}")
        }) {
            override fun getSongsByListVideoId(listVideoId: List<String>) = flow { lookups++; emit(listVideoId.mapNotNull(rows::get)) }
            override suspend fun getSavedQueue() = flowOf(queue)
            override suspend fun getSongInfoEntity(videoId: String) = flowOf<SongInfoEntity?>(null)
            override suspend fun recoverDownloadedSong(song: SongEntity): Boolean {
                if (failOnce) { failOnce = false; throw IOException("fixture interruption") }
                delay(1)
                val existing = rows[song.videoId]
                if (existing?.downloadState == DownloadState.STATE_DOWNLOADED) return false
                rows[song.videoId] = (existing ?: song).copy(downloadState = DownloadState.STATE_DOWNLOADED,
                    downloadedAt = existing?.downloadedAt ?: song.downloadedAt)
                writes++
                return true
            }
        }
        fun reconciler() = CompletedDownloadRecovery(repository, { onValidation?.invoke(); complete }, { date })
    }

    @Test fun missingUnplayedTrackIsRecoveredOfflineFromTheRequest() = runBlocking {
        val fixture = Fixture()
        assertEquals(1, fixture.reconciler().recover(listOf(file()), emptyList()))
        val restored = fixture.rows.getValue("one")
        assertEquals("Saved request title", restored.title)
        assertEquals(DownloadState.STATE_DOWNLOADED, restored.downloadState)
        assertFalse(restored.liked)
        assertNull(restored.favoriteAt)
        assertEquals(date, restored.downloadedAt)
        assertTrue(restored.isAvailable)
    }

    @Test fun existingMetadataAndDatesSurviveDownloadStateRepair() = runBlocking {
        val fixture = Fixture()
        val original = song()
        fixture.rows["one"] = original
        assertEquals(1, fixture.reconciler().recover(listOf(file()), listOf(song().copy(title = "Different search title").toTrack())))
        assertEquals(original.copy(downloadState = DownloadState.STATE_DOWNLOADED), fixture.rows["one"])
    }

    @Test fun completedExistingRecordIsUntouchedAndRepeatedScansAvoidTheDatabase() = runBlocking {
        val fixture = Fixture()
        val original = song().copy(downloadState = DownloadState.STATE_DOWNLOADED)
        fixture.rows["one"] = original
        val repair = fixture.reconciler()
        assertEquals(0, repair.recover(listOf(file()), emptyList()))
        assertEquals(0, repair.recover(listOf(file()), emptyList()))
        assertEquals(1, fixture.lookups)
        assertEquals(0, fixture.writes)
        assertEquals(original, fixture.rows["one"])
    }

    @Test fun savedQueueMetadataIsUsedAndCollectionHintsTakePriority() = runBlocking {
        val fixture = Fixture()
        fixture.queue = listOf(QueueEntity(listTrack = listOf(song().toTrack())))
        val hint = song().copy(title = "Pinned collection title").toTrack()
        assertEquals(1, fixture.reconciler().recover(listOf(file()), listOf(hint)))
        assertEquals(hint.title, fixture.rows["one"]?.title)
        assertEquals(180, fixture.rows["one"]?.durationSeconds)
    }

    @Test fun removedOrReplacedDownloadIsSkippedAndUnstableSnapshotCanRetry() = runBlocking {
        val fixture = Fixture()
        val repair = fixture.reconciler()
        fixture.complete = false
        assertEquals(0, repair.recover(listOf(file()), emptyList()))
        assertTrue(fixture.rows.isEmpty())
        fixture.complete = true
        assertEquals(1, repair.recover(listOf(file()), emptyList()))
    }

    @Test fun failedRepairDoesNotSetTheCompletedSnapshot() = runBlocking {
        val fixture = Fixture()
        val repair = fixture.reconciler()
        fixture.failOnce = true
        try { repair.recover(listOf(file()), emptyList()); fail("Expected interruption") } catch (_: IOException) { }
        assertEquals(1, repair.recover(listOf(file()), emptyList()))
        assertEquals(1, fixture.writes)
    }

    @Test fun interruptedForcedRefreshInvalidatesEarlierSuccessSoNormalRefreshRetries() = runBlocking {
        val fixture = Fixture()
        val repair = fixture.reconciler()
        val audio = listOf(file())
        assertEquals(1, repair.recover(audio, emptyList()))
        fixture.rows.clear()
        fixture.failOnce = true
        try {
            repair.recover(audio, emptyList(), force = true)
            fail("Expected interrupted metadata repair")
        } catch (_: IOException) { }
        assertEquals(1, repair.recover(audio, emptyList()))
        assertEquals(DownloadState.STATE_DOWNLOADED, fixture.rows["one"]?.downloadState)
        assertEquals(0, repair.recover(audio, emptyList()))
        assertEquals(3, fixture.lookups)
    }

    @Test fun overlappingLibraryAndStartupRepairsWriteOnlyOnce() = runBlocking {
        val fixture = Fixture()
        val repair = fixture.reconciler()
        val outcomes = coroutineScope { listOf(async { repair.recover(listOf(file()), emptyList()) },
            async { repair.recover(listOf(file()), emptyList()) }).awaitAll() }
        assertEquals(1, outcomes.sum())
        assertEquals(1, fixture.writes)
    }

    @Test fun restartedRepairKeepsTheEarlierRecoveredRecord() = runBlocking {
        val fixture = Fixture()
        fixture.reconciler().recover(listOf(file()), emptyList())
        val original = fixture.rows.getValue("one")
        assertEquals(1, fixture.reconciler().recover(listOf(file(), file("two")), emptyList()))
        assertEquals(original, fixture.rows["one"])
        assertEquals(setOf("one", "two"), fixture.rows.keys)
    }

    @Test fun explicitRefreshCanRepairMetadataLostAfterAnEarlierSuccessfulScan() = runBlocking {
        val fixture = Fixture()
        val repair = fixture.reconciler()
        repair.recover(listOf(file()), emptyList())
        fixture.rows.clear()
        assertEquals(1, repair.recover(listOf(file()), emptyList(), force = true))
        assertEquals(DownloadState.STATE_DOWNLOADED, fixture.rows["one"]?.downloadState)
    }

    @Test fun metadataAddedDuringRecoveryWinsOverTheFallbackCandidate() = runBlocking {
        val fixture = Fixture()
        val original = song()
        fixture.onValidation = { fixture.rows["one"] = original }
        assertEquals(1, fixture.reconciler().recover(listOf(file()), emptyList()))
        assertEquals(original.copy(downloadState = DownloadState.STATE_DOWNLOADED), fixture.rows["one"])
    }

    @Test fun collectionMetadataIsNotDecodedWhenNoSongRowsAreMissing() = runBlocking {
        val fixture = Fixture()
        fixture.rows["one"] = song()
        val repair = fixture.reconciler()
        assertEquals(1, repair.recover(listOf(file()), { error("Must not parse collections") }))
        assertEquals(0, repair.recover(listOf(file()), { error("Must not parse collections") }, force = true))
    }
}
