package com.maxrave.kotlinytmusicscraper.utils.poTokenUtils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import com.maxrave.logger.Logger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor

private const val TAG = "NewPipePoTokenProviderImpl"

class NewPipePoTokenProviderImpl(
    private val context: Context,
    downloader: Downloader,
) : PoTokenProvider {
    init {
        YoutubeStreamExtractor.setPoTokenProvider(this)
    }

    @Volatile
    private var webViewBadImpl = false // whether the system has a bad WebView implementation
    private val poTokenProviderImpl = PoTokenWebViewImpl(downloader)

    private var webPoTokenVisitorData: String? = null
    private var webPoTokenStreamingPot: String? = null
    private var webPoTokenGenerator: PoTokenGenerator? = null
    private val webTokenMutex = Mutex()

    override fun getWebClientPoToken(videoId: String): PoTokenResult? {
        // Avoid even trying on devices without a WebView provider (common on WearOS).
        if (!webViewBadImpl && !isWebViewAvailable()) {
            webViewBadImpl = true
        }
        if (webViewBadImpl) {
            return null
        }

        try {
            return runBlocking { webTokenMutex.withLock { getWebClientPoToken(videoId = videoId, forceRecreate = false) } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: BadWebViewException) {
            Logger.e(TAG, "Could not obtain poToken because WebView is unavailable/broken", e)
            webViewBadImpl = true
            return null
        } catch (e: Throwable) {
            // Some devices throw a plain RuntimeException when WebView is not installed.
            if (e.message?.contains("WebView", ignoreCase = true) == true) {
                Logger.e(TAG, "Could not obtain poToken because WebView is unavailable", e)
                webViewBadImpl = true
                return null
            }
            Logger.e(TAG, "Could not obtain poToken", e)
            return null
        }
    }

    private fun isWebViewAvailable(): Boolean =
        runCatching { WebView.getCurrentWebViewPackage() != null }.getOrDefault(false)

    /**
     * @param forceRecreate whether to force the recreation of [webPoTokenGenerator], to be used in
     * case the current [webPoTokenGenerator] threw an error last time
     * [PoTokenGenerator.generatePoToken] was called
     */
    private suspend fun getWebClientPoToken(
        videoId: String,
        forceRecreate: Boolean,
    ): PoTokenResult {
        // just a helper class since Kotlin does not have builtin support for 4-tuples
        data class Quadruple<T1, T2, T3, T4>(
            val t1: T1,
            val t2: T2,
            val t3: T3,
            val t4: T4,
        )
        val shouldRecreate =
            webPoTokenGenerator == null || forceRecreate ||
                webPoTokenGenerator!!.isExpired()

        if (shouldRecreate) {
            val innertubeClientRequestInfo = InnertubeClientRequestInfo.ofWebClient()
            innertubeClientRequestInfo.clientInfo.clientVersion =
                YoutubeParsingHelper.getClientVersion()

            webPoTokenVisitorData =
                YoutubeParsingHelper.getVisitorDataFromInnertube(
                    innertubeClientRequestInfo,
                    NewPipe.getPreferredLocalization(),
                    NewPipe.getPreferredContentCountry(),
                    YoutubeParsingHelper.getYouTubeHeaders(),
                    YoutubeParsingHelper.YOUTUBEI_V1_URL,
                    null,
                    false,
                )
            // close the current webPoTokenGenerator on the main thread
            webPoTokenGenerator?.let { Handler(Looper.getMainLooper()).post { it.close() } }

            // create a new webPoTokenGenerator
            webPoTokenGenerator =
                poTokenProviderImpl
                    .newPoTokenGenerator(context)

            // The streaming poToken needs to be generated exactly once before generating
            // any other (player) tokens.
            webPoTokenStreamingPot =
                webPoTokenGenerator!!
                    .generatePoToken(webPoTokenVisitorData!!)
        }
        val (poTokenGenerator, visitorData, streamingPot, hasBeenRecreated) =
            Quadruple(
                webPoTokenGenerator!!,
                webPoTokenVisitorData!!,
                webPoTokenStreamingPot!!,
                shouldRecreate,
            )

        val playerPot =
            try {
                // The outer mutex keeps the visitor, streaming token and generator together
                // until this content-bound token has been minted.
                poTokenGenerator.generatePoToken(videoId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (throwable: Throwable) {
                if (hasBeenRecreated) {
                    // the poTokenGenerator has just been recreated (and possibly this is already the
                    // second time we try), so there is likely nothing we can do
                    throw throwable
                } else {
                    // retry, this time recreating the [webPoTokenGenerator] from scratch;
                    // this might happen for example if NewPipe goes in the background and the WebView
                    // content is lost
                    Logger.e(TAG, "Failed to obtain poToken, retrying", throwable)
                    return getWebClientPoToken(videoId = videoId, forceRecreate = true)
                }
            }

        return PoTokenResult(visitorData, playerPot, streamingPot)
    }

}
