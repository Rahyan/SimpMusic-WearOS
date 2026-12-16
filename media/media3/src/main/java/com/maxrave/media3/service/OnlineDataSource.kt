package com.maxrave.media3.service

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import com.maxrave.common.StreamHealthRegistry
import com.maxrave.common.WatchOfflinePolicy
import com.maxrave.logger.Logger
import java.io.IOException

/** The media ID carried through cache layers that rewrite the DataSpec key. */
internal class PlaybackStreamId(val value: String)

/** Guard both new requests and reads from an upstream opened before offline mode was enabled. */
@UnstableApi
internal class OnlineDataSource(private val upstream: DataSource) : DataSource by upstream {
    private fun checkOnline() {
        if (WatchOfflinePolicy.enabled) throw IOException("Online access is paused in offline mode")
    }

    override fun open(dataSpec: DataSpec): Long {
        checkOnline()
        try {
            return upstream.open(dataSpec).also {
                val playbackId = dataSpec.customData as? PlaybackStreamId
                if (playbackId != null && dataSpec.uri.scheme in listOf("http", "https")) {
                    val url = dataSpec.uri.toString()
                    StreamHealthRegistry.rememberCandidate(playbackId.value, dataSpec.uri.getQueryParameter("itag")?.toIntOrNull(), url)
                    StreamHealthRegistry.markCandidateValidated(url)
                }
            }
        } catch (rejection: InvalidResponseCodeException) {
            val request = rejection.dataSpec
            val playbackId = request.customData as? PlaybackStreamId
            if (playbackId != null) {
                when (rejection.responseCode) {
                    403, 404, 410 -> {
                        StreamHealthRegistry.markPlaybackRejection(
                            request.uri.toString(), playbackId.value, request.uri.getQueryParameter("itag")?.toIntOrNull(), rejection.responseCode,
                        )
                        Logger.w("Stream", "Runtime HTTP rejection: code=${rejection.responseCode}")
                    }
                }
            }
            throw rejection
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        checkOnline(); return upstream.read(buffer, offset, length)
    }
}
