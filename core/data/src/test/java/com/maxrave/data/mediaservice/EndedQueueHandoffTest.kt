package com.maxrave.data.mediaservice

import android.content.Context
import android.content.pm.PackageManager
import com.maxrave.common.HandoffTrack
import com.maxrave.data.playback.toTrack
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class EndedQueueHandoffTest {
    private val reachedReplacement = IllegalStateException("Reached paused queue replacement")
    private val incoming = HandoffTrack("abcdefghijk", "Incoming recording").toTrack().let {
        QueueData.Data(listTracks = listOf(it), firstPlayedTrack = it)
    }

    private fun attempt(state: Int, ready: Boolean, changeDuringWrite: ((MediaPlayerInterface) -> Unit)? = null): Throwable = runBlocking {
        val context = mock(Context::class.java)
        val packageManager = mock(PackageManager::class.java)
        `when`(context.packageManager).thenReturn(packageManager)
        `when`(context.applicationContext).thenReturn(context)
        val preferences = mock(DataStoreManager::class.java)
        `when`(preferences.endlessQueue).thenReturn(flowOf(DataStoreManager.Values.FALSE))
        `when`(preferences.explicitContentEnabled).thenReturn(flowOf(DataStoreManager.Values.TRUE))
        val player = mock(MediaPlayerInterface::class.java)
        `when`(player.playbackState).thenReturn(state)
        `when`(player.playWhenReady).thenReturn(ready)
        doThrow(reachedReplacement).`when`(player).pause()
        val songs = mock(SongRepository::class.java)
        doAnswer { changeDuringWrite?.invoke(player); null }.`when`(songs).insertSongs(anyList())
        // These cases exercise the actual transfer boundary without starting unrelated
        // preference/network collectors or a decoder. Stop immediately before replacement.
        val scope = CoroutineScope(Job().apply { cancel() } + Dispatchers.Unconfined)
        val handler = MediaServiceHandlerImpl(player, context, preferences, songs,
            mock(StreamRepository::class.java), mock(LocalPlaylistRepository::class.java), scope,
            {}, { _, _ -> }, { _, _, _ -> }, {}, allowStartupRestore = false)
        val error = try {
            handler.prepareTransferredQueue(incoming, 0, 0, false, 0, emptyList())
            error("Expected to stop at the replacement boundary")
        } catch (failure: Throwable) { failure }
        verify(songs).insertSongs(anyList())
        if (error === reachedReplacement) verify(player).pause() else verify(player, never()).pause()
        error
    }

    @Test fun aFinishedQueueWithItsOldPlayFlagCanReceiveAHandoff() {
        assertSame(reachedReplacement, attempt(PlayerConstants.STATE_ENDED, ready = true))
    }

    @Test fun aPausedReadyQueueCanStillReceiveAHandoff() {
        assertSame(reachedReplacement, attempt(PlayerConstants.STATE_READY, ready = false))
    }

    @Test fun activeAndBufferingDestinationsCannotBeOverwritten() {
        for (state in listOf(PlayerConstants.STATE_READY, PlayerConstants.STATE_BUFFERING)) {
            assertEquals("Playback changed on the destination. Try again.", attempt(state, ready = true).message)
        }
    }

    @Test fun aUserStartingPlaybackWhileMetadataIsSavedStillCancelsTheTransfer() {
        val result = attempt(PlayerConstants.STATE_ENDED, ready = true) { player ->
            `when`(player.playbackState).thenReturn(PlayerConstants.STATE_READY)
        }
        assertEquals("Playback changed on the destination. Try again.", result.message)
    }

    @Test fun changingTracksOrSeekingDuringMetadataPersistenceStillCancelsTheTransfer() {
        val changedTrack = attempt(PlayerConstants.STATE_ENDED, ready = true) { player ->
            `when`(player.currentMediaItemIndex).thenReturn(1)
        }
        val seek = attempt(PlayerConstants.STATE_ENDED, ready = true) { player ->
            `when`(player.currentPosition).thenReturn(5_000)
        }
        assertEquals("Playback changed on the destination. Try again.", changedTrack.message)
        assertEquals("Playback changed on the destination. Try again.", seek.message)
    }
}
