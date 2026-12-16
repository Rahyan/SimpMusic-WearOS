package com.maxrave.data.playback

import com.maxrave.common.PlaybackFailure
import com.maxrave.common.StreamFailureReason
import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.player.MediaPlayerInterface
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class HandoffPreparationTest {
    private fun handler(state: () -> Int): MediaPlayerHandler {
        val player = mock(MediaPlayerInterface::class.java)
        `when`(player.playbackState).thenAnswer { state() }
        return mock(MediaPlayerHandler::class.java).also {
            `when`(it.player).thenReturn(player)
            `when`(it.playbackFailure).thenReturn(MutableStateFlow<PlaybackFailure?>(null))
        }
    }

    @Test fun aValidStreamFallbackMayFinishAfterTheOldThirtySecondDeadline() = runBlocking<Unit> {
        var ready = false
        val handler = handler { if (ready) PlayerConstants.STATE_READY else PlayerConstants.STATE_BUFFERING }
        launch { delay(31_000); ready = true }
        withTimeout(34_000) { awaitHandoffReady(handler) }
        assertTrue(ready)
    }

    @Test fun cancellationStopsWaitingWithoutStartingOrPausingAudio() = runBlocking<Unit> {
        val handler = handler { PlayerConstants.STATE_BUFFERING }
        val waiting = launch { awaitHandoffReady(handler); fail("Cancelled preparation must not finish") }
        delay(20)
        waiting.cancelAndJoin()
        verify(handler.player, never()).play()
        verify(handler.player, never()).pause()
    }

    @Test fun aDefinitiveFailureDoesNotWaitForTheLongerPreparationDeadline() = runBlocking<Unit> {
        val handler = handler { PlayerConstants.STATE_BUFFERING }
        `when`(handler.playbackFailure).thenReturn(MutableStateFlow(PlaybackFailure("01234567890", StreamFailureReason.UNAVAILABLE)))
        val failure = runCatching { withTimeout(1_000) { awaitHandoffReady(handler) } }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(StreamFailureReason.UNAVAILABLE.message, failure?.message)
    }
}
