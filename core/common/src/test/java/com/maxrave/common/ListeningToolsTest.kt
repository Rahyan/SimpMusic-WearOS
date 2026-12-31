package com.maxrave.common

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ListeningToolsTest {
    @Test fun unlimitedMixStorageKeepsTheRequestedDurationWithoutTheOldCap() {
        val tracks = (1..90).map { MixCandidate(id(it), "Song", 60, it % 3) }
        val result = selectOfflineMix(tracks, 90, 0, 1, emptySet())
        assertEquals(90, result.ids.size)
        assertEquals(5400, result.seconds)
        assertFalse(result.budgetLimited)
    }

    @Test fun mixStorageEstimatesFollowDownloadQuality() {
        val tracks = (1..90).map { MixCandidate(id(it), "Song", 60, 0) }
        val low = selectOfflineMix(tracks, 90, 64, 1, emptySet(), DownloadAudioQuality.LOW)
        val high = selectOfflineMix(tracks, 90, 64, 1, emptySet(), DownloadAudioQuality.HIGH)
        assertEquals(90, low.ids.size)
        assertFalse(low.budgetLimited)
        assertTrue(high.ids.size < low.ids.size)
        assertTrue(high.budgetLimited)
        assertTrue(low.estimatedBytes < 64L * 1024 * 1024)
    }

    @Test(expected = IllegalArgumentException::class)
    fun unsupportedNegativeMixBudgetIsRejected() {
        selectOfflineMix(emptyList(), 60, -1, 1, emptySet())
    }

    private fun id(n: Int) = "v" + n.toString().padStart(10, '0')
    private val original = VersionCandidate(id(1), "Midnight City", "M83", 243)
    @Test fun versionsExcludeOriginalDuplicatesAndUnrelatedMusic() {
        val match = VersionCandidate(id(2), "Midnight City (Official Video)", "M83", 243)
        assertEquals(listOf(match), matchingVersions(original, listOf(original, match, match,
            VersionCandidate(id(3), "Another City", "Someone else", 243), VersionCandidate(id(4), "Midnight City", "Wrong artist", 243))))
    }
    @Test fun similarLengthRecordingRanksAheadOfExtendedVersion() {
        val long = VersionCandidate(id(2), "Midnight City extended", "M83", 600)
        val close = VersionCandidate(id(3), "Midnight City", "M83", 244)
        assertEquals(close, matchingVersions(original, listOf(long, close)).first())
    }
    @Test fun unknownDurationDoesNotPreventUserChoosingAVersion() {
        assertEquals(1, matchingVersions(original, listOf(VersionCandidate(id(2), "Midnight City", "M83", null))).size)
    }
    @Test fun unrelatedMashupsTutorialsAndShortPreviewsAreNotReplacementRecordings() {
        assertTrue(matchingVersions(original, listOf(
            VersionCandidate(id(2), "OneRepublic Good Life M83 Midnight City mashup", "M83 fans", 244),
            VersionCandidate(id(3), "Midnight City guitar tutorial", "M83", 243),
            VersionCandidate(id(4), "Midnight City preview", "M83", 30))).isEmpty())
        val remix = original.copy(title = "Midnight City remix")
        assertEquals(1, matchingVersions(remix, listOf(VersionCandidate(id(2), "Midnight City remix", "M83", 244))).size)
    }
    @Test fun unicodeArtistAndTitleStillMatch() {
        assertEquals(1, matchingVersions(VersionCandidate(id(1), "Déjà Vu", "Beyoncé", 200),
            listOf(VersionCandidate(id(2), "Deja Vu Official Audio", "Beyonce", 201))).size)
    }
    @Test fun emptyTitleDoesNotOfferArbitraryMusic() {
        assertTrue(matchingVersions(original.copy(title = ""), listOf(original.copy(id = id(2)))).isEmpty())
    }
    @Test fun mixRespectsRequestedDurationAndDoesNotRepeatTracks() {
        val tracks = (1..100).map { MixCandidate(id(it), "Song", 60, it % 3) }
        val result = selectOfflineMix(tracks + tracks, 30, 64, 1, emptySet())
        assertEquals(1800, result.seconds); assertEquals(30, result.ids.size)
        assertEquals(result.ids.size, result.ids.distinct().size)
        assertTrue(result.estimatedBytes <= 64L * 1024 * 1024)
    }
    @Test fun smallBudgetGivesBoundedShorterMix() {
        val result = selectOfflineMix((1..100).map { MixCandidate(id(it), "Song", 60, 0) }, 90, 64, 1, emptySet())
        assertTrue(result.budgetLimited); assertTrue(result.seconds < 5400)
        assertTrue(result.estimatedBytes <= 64L * 1024 * 1024)
    }
    @Test fun aSongThatDoesNotFitTheRemainingTimeDoesNotReportAStorageLimit() {
        val result = selectOfflineMix((1..10).map { MixCandidate(id(it), "Song", 590, 0) }, 30, 64, 1, emptySet())
        assertEquals(1770, result.seconds)
        assertFalse(result.budgetLimited)
    }
    @Test fun unmeasuredOrImplausibleDurationsCannotConsumeDownloadBudget() {
        val result = selectOfflineMix(listOf(MixCandidate(id(1), "Unknown", null, 0), MixCandidate(id(2), "Invalid", -1, 0),
            MixCandidate(id(3), "Long live stream", 100_000, 0)), 30, 64, 1, emptySet())
        assertTrue(result.ids.isEmpty()); assertEquals(0L, result.estimatedBytes)
    }
    @Test fun dailyRotationIsRepeatableAndArtistGroupsAreBalanced() {
        val tracks = (1..100).map { MixCandidate(id(it), "Song", 180, it % 2) }
        val result = selectOfflineMix(tracks, 30, 128, 1, emptySet())
        assertEquals(result, selectOfflineMix(tracks, 30, 128, 1, emptySet()))
        assertNotEquals(result.ids, selectOfflineMix(tracks, 30, 128, 2, emptySet()).ids)
        assertEquals(5, result.ids.count { it.last().digitToInt() % 2 == 0 })
    }
    @Test fun previousMixMembersComeAfterFreshChoicesWithinAnArtist() {
        val tracks = (1..30).map { MixCandidate(id(it), "Song", 180, 0) }
        val old = (1..20).mapTo(mutableSetOf(), ::id)
        assertTrue(selectOfflineMix(tracks, 30, 128, 1, old).ids.none { it in old })
    }
    @Test fun mixHasHardTrackCapEvenWithShortSongs() {
        assertEquals(100, selectOfflineMix((1..500).map { MixCandidate(id(it), "Song", 30, 0) }, 90, 256, 1, emptySet()).ids.size)
        assertEquals(100, selectOfflineMix((1..500).map { MixCandidate(id(it), "Song", 30, it % 3) }, 90, 256, 1, emptySet()).ids.size)
    }
    @Test fun playlistRevisionIncludesOrderAndLinkedIdentity() {
        val a = localPlaylistRevision("Music", listOf(id(1), id(2)), null)
        assertNotEquals(a, localPlaylistRevision("Music", listOf(id(2), id(1)), null))
        assertNotEquals(a, localPlaylistRevision("Music", listOf(id(1), id(2)), "youtube"))
    }
    @Test fun completedMixKeepsSelectionOrderAndSkipsOnlyTerminalFailures() {
        assertEquals(CompletedMixSelection(listOf(id(3), id(1)), 1), completedMixSelection(
            listOf(id(3), id(2), id(1)), setOf(id(1), id(3)), setOf(id(2))))
    }
    @Test fun queuedOrUnscheduledMixTracksKeepTheGenerationPending() {
        assertNull(completedMixSelection(listOf(id(1), id(2)), setOf(id(1)), emptySet()))
        assertNull(completedMixSelection(listOf(id(1), id(2), id(3)), setOf(id(1)), setOf(id(2))))
    }
    @Test fun emptyMixDoesNotPublishAndAllFailedMixCanSettle() {
        assertNull(completedMixSelection(emptyList(), emptySet(), emptySet()))
        assertEquals(CompletedMixSelection(emptyList(), 2), completedMixSelection(listOf(id(1), id(2)), emptySet(), setOf(id(1), id(2))))
    }
    @Test fun verifiedCacheWinsOverAStaleFailureEntry() {
        assertEquals(CompletedMixSelection(listOf(id(1)), 0), completedMixSelection(listOf(id(1)), setOf(id(1)), setOf(id(1))))
    }
    @Test fun oldMixStaysPlayableUntilTheReplacementSettles() {
        assertEquals(listOf(id(1)), playableMixIds(listOf(id(1), id(2)), listOf(id(3)), setOf(id(1), id(3))))
    }
    @Test fun firstMixCanPlayVerifiedDownloadsBeforeTheWholeSelectionSettles() {
        assertEquals(listOf(id(3)), playableMixIds(emptyList(), listOf(id(2), id(3)), setOf(id(3))))
        assertEquals(listOf(id(3)), playableMixIds(listOf(id(1)), listOf(id(2), id(3)), setOf(id(3))))
        assertTrue(playableMixIds(emptyList(), listOf(id(2)), emptySet()).isEmpty())
    }
    @Test fun playlistEditRetainsDuplicateOccurrencesAndRejectsTruncation() {
        fun payload(count: Int) = JSONObject().put("id", 1).put("title", " Music ").put("tracks", JSONArray(List(count) { id(1) }))
        val edit = PlaylistEdit.fromJson(payload(2)); assertEquals("Music", edit.title); assertEquals(2, edit.tracks.size)
        assertEquals(569, PlaylistEdit.fromJson(payload(569)).tracks.size)
        assertThrows(IllegalArgumentException::class.java) { PlaylistEdit.fromJson(payload(MAX_EDIT_TRACKS + 1)) }
        val entries = List(MAX_EDIT_TRACKS) { it % 199 }
        val order = JSONArray(entries.indices.reversed().toList())
        assertTrue(order.toString().toByteArray().size < 60_000)
        assertEquals(entries.reversed(), applyPlaylistOrder(entries, order))
        listOf("[0,0]", "[-1]", "[10000]", "[1.5]").forEach { bad ->
            assertThrows(IllegalArgumentException::class.java) { applyPlaylistOrder(entries, JSONArray(bad)) }
        }
        assertThrows(IllegalArgumentException::class.java) { PlaylistEdit.fromJson(payload(1).put("revision", "stale")) }
    }
}
