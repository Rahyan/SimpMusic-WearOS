package com.maxrave.media3.exoplayer

import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.ExoPlayer
import com.maxrave.domain.mediaservice.player.MediaPlayerListener
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.*

class ExoPlayerEffectsTest {
    private val player = mock(ExoPlayer::class.java)
    private val notifications = mock(MediaPlayerListener::class.java)
    private val adapter = ExoPlayerAdapter(player).also { it.addListener(notifications) }
    private val callback: Player.Listener get() {
        val capture = ArgumentCaptor.forClass(Player.Listener::class.java)
        verify(player).addListener(capture.capture())
        return capture.value
    }
    private fun events(vararg changes: Int): Player.Events = mock(Player.Events::class.java) { invocation ->
        if (invocation.method.name == "containsAny") (invocation.rawArguments[0] as IntArray).any { it in changes }
        else RETURNS_DEFAULTS.answer(invocation)
    }

    @Test fun replacementSessionEventNotifiesTheEffectsOwnerWhilePlaybackContinues() {
        `when`(player.playWhenReady).thenReturn(true)
        `when`(player.playbackState).thenReturn(Player.STATE_READY)
        callback.onEvents(player, events(Player.EVENT_AUDIO_SESSION_ID))
        verify(notifications).shouldOpenOrCloseEqualizerIntent(true)
    }

    @Test fun stoppedPlayerDoesNotReopenEffectsEvenIfPlayIsStillRequested() {
        `when`(player.playWhenReady).thenReturn(true)
        `when`(player.playbackState).thenReturn(Player.STATE_IDLE)
        callback.onEvents(player, events(Player.EVENT_PLAYBACK_STATE_CHANGED))
        verify(notifications).shouldOpenOrCloseEqualizerIntent(false)
    }

    @Test fun seekingDoesNotReannounceTheEffectsSession() {
        callback.onEvents(player, events(Player.EVENT_POSITION_DISCONTINUITY))
        verifyNoInteractions(notifications)
    }

    @Test fun pausedSessionChangeRemainsClosed() {
        `when`(player.playWhenReady).thenReturn(false)
        `when`(player.playbackState).thenReturn(Player.STATE_READY)
        callback.onEvents(player, events(Player.EVENT_AUDIO_SESSION_ID))
        verify(notifications).shouldOpenOrCloseEqualizerIntent(false)
    }

    @Test fun decoderPathChangesCanRetryEffectsWithoutANewSessionId() {
        `when`(player.playWhenReady).thenReturn(true)
        `when`(player.playbackState).thenReturn(Player.STATE_READY)
        callback.onEvents(player, events(Player.EVENT_TRACKS_CHANGED))
        verify(notifications).shouldOpenOrCloseEqualizerIntent(true)
    }

    @Test fun offloadChoiceUpdatesTheLivePlayerTrackSelection() {
        val initial = TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT
        `when`(player.trackSelectionParameters).thenReturn(initial)
        adapter.setAudioOffloadEnabled(true)
        val capture = ArgumentCaptor.forClass(TrackSelectionParameters::class.java)
        verify(player).setTrackSelectionParameters(capture.capture())
        assertEquals(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED, capture.value.audioOffloadPreferences.audioOffloadMode)
        `when`(player.trackSelectionParameters).thenReturn(capture.value)
        adapter.setAudioOffloadEnabled(false)
        verify(player).setTrackSelectionParameters(initial)
    }
}
