package com.maxrave.kotlinytmusicscraper.utils

import java.io.IOException

/** A preview may work while the server rejects this anonymous context's later media. */
internal class RejectedGuestMedia : IOException("Guest media context was rejected")

/** Only one fresh context, inside the original extraction deadline. Not a general HTTP retry. */
internal class GuestContextRecovery {
    private var refreshed = false
    fun retryAfter(failure: Throwable): Boolean {
        if (failure !is RejectedGuestMedia || refreshed) return false
        refreshed = true
        return true
    }

    fun shouldCoolDown(failure: Throwable): Boolean = failure is RejectedGuestMedia ||
        failure is com.maxrave.common.StreamResolutionException &&
        failure.reason == com.maxrave.common.StreamFailureReason.YOUTUBE_REJECTED
}
