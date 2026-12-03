package com.maxrave.media3.service

import com.maxrave.domain.data.player.PlayerConstants
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDismissalScopeTest {
    @Test fun aNotificationCanDismissItsCurrentRecording() {
        val scope = NotificationDismissalScope("service-a")
        scope.onMediaItemTransition()
        val notification = scope.token(3)
        assertFalse(scope.shouldIgnore(true, true, notification, 3))
        // Re-rendering metadata/artwork does not revoke a current notification.
        assertFalse(scope.shouldIgnore(true, true, notification, 3))
    }

    @Test fun queuedDismissalCannotStopTheReplacementRecording() {
        val scope = NotificationDismissalScope("service-a")
        scope.onMediaItemTransition()
        val failedRecordingNotification = scope.token(3)
        scope.onMediaItemTransition() // clear the failed recording
        scope.onMediaItemTransition() // install its replacement
        assertTrue(scope.shouldIgnore(true, true, failedRecordingNotification, 6))
        assertFalse(scope.shouldIgnore(true, true, scope.token(6), 6))
    }

    @Test fun repeatingTheSameMediaIdStillStartsANewOccurrence() {
        val scope = NotificationDismissalScope("service-a")
        scope.onMediaItemTransition()
        val previousOccurrence = scope.token(5)
        scope.onMediaItemTransition() // repeat transition; queue epoch and media ID are unchanged
        assertNotEquals(previousOccurrence, scope.token(5))
        assertTrue(scope.shouldIgnore(true, true, previousOccurrence, 5))
    }

    @Test fun aQueueResetInvalidatesDismissalBeforeTheNextTransition() {
        val scope = NotificationDismissalScope("service-a")
        val oldQueueNotification = scope.token(5)
        assertTrue(scope.shouldIgnore(true, true, oldQueueNotification, 6))
    }

    @Test fun serviceRecreationCannotReuseAnOldNotificationIdentity() {
        val oldService = NotificationDismissalScope("service-a")
        val newService = NotificationDismissalScope("service-b")
        assertTrue(newService.shouldIgnore(true, true, oldService.token(5), 5))
    }

    @Test fun unmarkedHeadsetStopAndOtherMediaKeysArePreserved() {
        val scope = NotificationDismissalScope("service-a")
        assertFalse(scope.shouldIgnore(false, true, null, 5))
        assertFalse(scope.shouldIgnore(false, true, "old-token", 5))
        assertFalse(scope.shouldIgnore(true, false, "old-token", 5))
    }

    @Test fun unscopedDismissalFromAnOlderNotificationCannotStopANewSession() {
        val scope = NotificationDismissalScope("service-a")
        assertTrue(scope.shouldIgnore(true, true, null, 5))
        assertTrue(scope.shouldIgnore(true, true, "", 5))
    }

    @Test fun retryingAFailedRecordingInvalidatesItsOldNotification() {
        val scope = NotificationDismissalScope("service-a")
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_IDLE) // resolution failure
        val failedAttempt = scope.token(5)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING) // Retry; same item/queue
        assertTrue(scope.shouldIgnore(true, true, failedAttempt, 5))
        assertFalse(scope.shouldIgnore(true, true, scope.token(5), 5))
    }

    @Test fun restartingAnEndedRecordingInvalidatesItsOldNotification() {
        val scope = NotificationDismissalScope("service-a")
        scope.onPlaybackStateChanged(PlayerConstants.STATE_READY)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_ENDED)
        val endedAttempt = scope.token(5)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING)
        assertTrue(scope.shouldIgnore(true, true, endedAttempt, 5))
    }

    @Test fun ordinaryRebufferingAndPauseResumeKeepTheCurrentNotificationValid() {
        val scope = NotificationDismissalScope("service-a")
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_READY)
        val currentNotification = scope.token(5)
        // Pause/resume does not change native playback state; a later network stall does.
        scope.onPlaybackStateChanged(PlayerConstants.STATE_READY)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_READY)
        assertFalse(scope.shouldIgnore(true, true, currentNotification, 5))
    }
}
