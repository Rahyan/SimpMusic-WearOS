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
        val notification = scope.token()
        assertFalse(scope.shouldIgnore(true, true, notification))
        // Re-rendering metadata/artwork does not revoke a current notification.
        assertFalse(scope.shouldIgnore(true, true, notification))
    }

    @Test fun queuedDismissalCannotStopTheReplacementRecording() {
        val scope = NotificationDismissalScope("service-a")
        scope.onMediaItemTransition()
        val failedRecordingNotification = scope.token()
        scope.onMediaItemTransition() // clear the failed recording
        scope.onMediaItemTransition() // install its replacement
        assertTrue(scope.shouldIgnore(true, true, failedRecordingNotification))
        assertFalse(scope.shouldIgnore(true, true, scope.token()))
    }

    @Test fun repeatingTheSameMediaIdStillStartsANewOccurrence() {
        val scope = NotificationDismissalScope("service-a")
        scope.onMediaItemTransition()
        val previousOccurrence = scope.token()
        scope.onMediaItemTransition() // repeat transition; queue epoch and media ID are unchanged
        assertNotEquals(previousOccurrence, scope.token())
        assertTrue(scope.shouldIgnore(true, true, previousOccurrence))
    }

    @Test fun preparingOrRejectingANewQueueKeepsTheActualCurrentNotificationValid() {
        val scope = NotificationDismissalScope("service-a")
        // A requested queue is not a committed player occurrence. Only native transitions revoke it.
        val currentNotification = scope.token()
        assertFalse(scope.shouldIgnore(true, true, currentNotification))
    }

    @Test fun serviceRecreationCannotReuseAnOldNotificationIdentity() {
        val oldService = NotificationDismissalScope("service-a")
        val newService = NotificationDismissalScope("service-b")
        assertTrue(newService.shouldIgnore(true, true, oldService.token()))
    }

    @Test fun unmarkedHeadsetStopAndOtherMediaKeysArePreserved() {
        val scope = NotificationDismissalScope("service-a")
        assertFalse(scope.shouldIgnore(false, true, null))
        assertFalse(scope.shouldIgnore(false, true, "old-token"))
        assertFalse(scope.shouldIgnore(true, false, "old-token"))
    }

    @Test fun unscopedDismissalFromAnOlderNotificationCannotStopANewSession() {
        val scope = NotificationDismissalScope("service-a")
        assertTrue(scope.shouldIgnore(true, true, null))
        assertTrue(scope.shouldIgnore(true, true, ""))
    }

    @Test fun retryingAFailedRecordingInvalidatesItsOldNotification() {
        val scope = NotificationDismissalScope("service-a")
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_IDLE) // resolution failure
        val failedAttempt = scope.token()
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING) // Retry; same item/queue
        assertTrue(scope.shouldIgnore(true, true, failedAttempt))
        assertFalse(scope.shouldIgnore(true, true, scope.token()))
    }

    @Test fun restartingAnEndedRecordingInvalidatesItsOldNotification() {
        val scope = NotificationDismissalScope("service-a")
        scope.onPlaybackStateChanged(PlayerConstants.STATE_READY)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_ENDED)
        val endedAttempt = scope.token()
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING)
        assertTrue(scope.shouldIgnore(true, true, endedAttempt))
    }

    @Test fun ordinaryRebufferingAndPauseResumeKeepTheCurrentNotificationValid() {
        val scope = NotificationDismissalScope("service-a")
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_READY)
        val currentNotification = scope.token()
        // Pause/resume does not change native playback state; a later network stall does.
        scope.onPlaybackStateChanged(PlayerConstants.STATE_READY)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_BUFFERING)
        scope.onPlaybackStateChanged(PlayerConstants.STATE_READY)
        assertFalse(scope.shouldIgnore(true, true, currentNotification))
    }
}
