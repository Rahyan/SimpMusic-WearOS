package com.maxrave.media3.service

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.maxrave.common.StreamFailureReason
import com.maxrave.common.StreamHealthRegistry
import com.maxrave.common.StreamResolutionException
import com.maxrave.common.WatchOfflinePolicy
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.CancellationException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class OnlineDataSourceStreamHealthTest {
    @Test fun aSuccessfulReplacementRequestClearsTheTrackPenaltyButKeepsTheBadUrlBlocked() {
        val request = request()
        val id = (request.customData as PlaybackStreamId).value
        val oldUrl = request.uri.toString() + "&old=1"
        StreamHealthRegistry.markPlaybackRejection(oldUrl, id, ITAG)
        val successful = object : DataSource by FailingDataSource(IOException()) {
            override fun open(dataSpec: DataSpec): Long = 16
        }
        OnlineDataSource(successful).open(request)
        assertFalse(StreamHealthRegistry.isClientBlocked(id, CLIENT))
        assertFalse(StreamHealthRegistry.isMediaItagBlocked(id, ITAG))
        assertTrue(StreamHealthRegistry.isUrlBlocked(oldUrl))
    }

    @Test fun transportAndUnclassifiedFailuresLeaveCandidateHealthAlone() {
        val request = request()
        val failures = listOf(
            HttpDataSourceException.createForIOException(UnknownHostException(), request, HttpDataSourceException.TYPE_OPEN),
            HttpDataSourceException.createForIOException(ConnectException(), request, HttpDataSourceException.TYPE_OPEN),
            HttpDataSourceException.createForIOException(SocketTimeoutException(), request, HttpDataSourceException.TYPE_OPEN),
            IOException("Response code: 403"),
            rejection(503, request),
            StreamResolutionException(StreamFailureReason.SIGN_IN_REQUIRED),
            StreamResolutionException(StreamFailureReason.YOUTUBE_REJECTED),
            CancellationException(),
        )
        for (failure in failures) {
            assertPropagated(failure, request)
            val id = (request.customData as PlaybackStreamId).value
            assertFalse(StreamHealthRegistry.isUrlBlocked(request.uri.toString()))
            assertFalse(StreamHealthRegistry.isMediaItagBlocked(id, ITAG))
            assertFalse(StreamHealthRegistry.isMediaCoolingDown(id))
            assertFalse(StreamHealthRegistry.isClientBlocked(id, CLIENT))
        }
    }

    @Test fun rejectedResponsesPenalizeTheRequestEvenAfterAnotherTrackRegistersTheSameUrl() {
        for (status in listOf(403, 404, 410)) {
            val request = request()
            val failedId = (request.customData as PlaybackStreamId).value
            val otherId = UUID.randomUUID().toString()
            val url = request.uri.toString()
            StreamHealthRegistry.rememberCandidate(otherId, ITAG, url)

            assertPropagated(rejection(status, request), request)
            assertTrue(StreamHealthRegistry.isUrlBlocked(url))
            assertTrue(StreamHealthRegistry.isMediaItagBlocked(failedId, ITAG))
            assertTrue(StreamHealthRegistry.isMediaCoolingDown(failedId))
            assertTrue(StreamHealthRegistry.isClientBlocked(failedId, CLIENT))
            assertFalse(StreamHealthRegistry.isMediaItagBlocked(otherId, ITAG))
            assertFalse(StreamHealthRegistry.isMediaCoolingDown(otherId))
            assertFalse(StreamHealthRegistry.isClientBlocked(otherId, CLIENT))
        }
    }

    @Test fun nonPlaybackRequestKeepsItsExistingFailureHandling() {
        val request = request().buildUpon().setCustomData(null).build()
        assertPropagated(rejection(403, request), request)
        assertFalse(StreamHealthRegistry.isUrlBlocked(request.uri.toString()))
    }

    @Test fun offlinePolicyStillPreventsAnUpstreamOpen() {
        val request = request()
        val upstream = FailingDataSource(rejection(403, request))
        val wasOffline = WatchOfflinePolicy.enabled
        try {
            WatchOfflinePolicy.enabled = true
            assertThrows(IOException::class.java) { OnlineDataSource(upstream).open(request) }
            assertFalse(upstream.opened)
            assertFalse(StreamHealthRegistry.isUrlBlocked(request.uri.toString()))
        } finally {
            WatchOfflinePolicy.enabled = wasOffline
        }
    }

    private fun assertPropagated(failure: Exception, request: DataSpec) {
        val upstream = FailingDataSource(failure)
        assertSame(failure, assertThrows(failure.javaClass) { OnlineDataSource(upstream).open(request) })
        assertTrue(upstream.opened)
    }

    private fun request(): DataSpec {
        val id = UUID.randomUUID().toString()
        return DataSpec.Builder()
            .setUri("https://example.invalid/$id?c=$CLIENT&itag=$ITAG")
            .setKey("$id:stream-only:source:cache-revision")
            .setCustomData(PlaybackStreamId(id))
            .build()
    }

    private fun rejection(status: Int, request: DataSpec) =
        InvalidResponseCodeException(status, null, null, emptyMap(), request, byteArrayOf())

    private class FailingDataSource(private val failure: Exception) : DataSource {
        var opened = false
            private set

        override fun open(dataSpec: DataSpec): Long {
            opened = true
            throw failure
        }

        override fun getUri(): Uri? = null
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = error("Open must fail first")
        override fun close() = Unit
    }

    private companion object {
        const val CLIENT = "ANDROID_MUSIC"
        const val ITAG = 140
    }
}
