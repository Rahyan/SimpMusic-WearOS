package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.GuestContextRecovery
import com.maxrave.kotlinytmusicscraper.utils.RejectedGuestMedia
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test

class GuestContextRecoveryTest {
    @Test fun aRefusedLaterRangeGetsOnlyOneFreshContext() {
        val recovery = GuestContextRecovery()
        assertTrue(recovery.retryAfter(RejectedGuestMedia()))
        repeat(4) { assertFalse(recovery.retryAfter(RejectedGuestMedia())) }
    }

    @Test fun cancellationAndOrdinaryNetworkFailuresDoNotRestartAttestation() {
        val recovery = GuestContextRecovery()
        assertFalse(recovery.retryAfter(InterruptedIOException("cancelled")))
        assertFalse(recovery.retryAfter(IOException("connection failed")))
        assertFalse(recovery.retryAfter(kotlinx.coroutines.CancellationException()))
        assertTrue(recovery.retryAfter(RejectedGuestMedia()))
    }

    @Test fun refusedGuestContextsCoolDownWithoutBlockingTransportRetries() {
        val recovery = GuestContextRecovery()
        assertTrue(recovery.shouldCoolDown(RejectedGuestMedia()))
        assertTrue(recovery.shouldCoolDown(com.maxrave.common.StreamResolutionException(
            com.maxrave.common.StreamFailureReason.YOUTUBE_REJECTED)))
        for (failure in listOf(IOException("connection failed"), java.net.SocketTimeoutException(),
            InterruptedIOException(), kotlinx.coroutines.CancellationException())) {
            assertFalse(recovery.shouldCoolDown(failure))
        }
        assertFalse(recovery.shouldCoolDown(com.maxrave.common.StreamResolutionException(
            com.maxrave.common.StreamFailureReason.UNAVAILABLE)))
    }
}
