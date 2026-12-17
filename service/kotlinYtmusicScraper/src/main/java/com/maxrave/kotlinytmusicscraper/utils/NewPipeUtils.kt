package com.maxrave.kotlinytmusicscraper.utils

import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import com.maxrave.logger.Logger
import io.ktor.http.URLBuilder
import io.ktor.http.parseQueryString
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import java.io.IOException
import java.net.Proxy

class NewPipeDownloaderImpl(
    proxy: Proxy?,
) : Downloader() {
    private var playbackRoute: String? = null
    @Volatile private var client =
        OkHttpClient
            .Builder()
            .proxy(proxy)
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .build()

    @Synchronized fun setProxy(proxy: Proxy?) {
        if (client.proxy != proxy) {
            playbackRoute = null
            client = client.newBuilder().proxy(proxy).connectionPool(okhttp3.ConnectionPool()).build()
        }
    }

    /** Existing sockets can stay on the old Wi-Fi route after default traffic moves to the phone. */
    @Synchronized fun setPlaybackRoute(route: String) {
        if (playbackRoute != route) {
            client.connectionPool.evictAll() // Does not cancel another request already using a socket.
            client = client.newBuilder().connectionPool(okhttp3.ConnectionPool()).build()
            playbackRoute = route
        }
    }

    // Lend only sockets for this playback route. Guest cookies, headers, deadlines
    // and cancellation remain private to the client making each request.
    @Synchronized internal fun playbackPool(route: String, proxy: Proxy?): okhttp3.ConnectionPool? =
        client.connectionPool.takeIf { playbackRoute == route && client.proxy == proxy }

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        com.maxrave.common.WatchOfflinePolicy.requireOnline()
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val requestBuilder =
            okhttp3.Request
                .Builder()
                .method(httpMethod, dataToSend?.toRequestBody())
                .url(url)
                .addHeader("User-Agent", YouTubeClient.USER_AGENT_WEB)

        headers.forEach { (headerName, headerValueList) ->
            if (headerValueList.size > 1) {
                requestBuilder.removeHeader(headerName)
                headerValueList.forEach { headerValue ->
                    requestBuilder.addHeader(headerName, headerValue)
                }
            } else if (headerValueList.size == 1) {
                requestBuilder.header(headerName, headerValueList[0])
            }
        }

        val call = client.newCall(requestBuilder.build())
        return BlockingExtraction.request(call) {
            call.execute().use { response ->
                if (response.code == 429) throw ReCaptchaException("reCaptcha Challenge requested", url)
                val responseBody = try {
                    response.body?.string()
                } catch (failure: IOException) {
                    // A truncated error page is still an HTTP failure, never a dropped success.
                    if (response.code != 200) {
                        throw java.net.ProtocolException("HTTP ${response.code} response interrupted").apply { initCause(failure) }
                    }
                    // OkHttp reports a short HTTP/1 fixed-length body as a protocol
                    // error. Classify only that exact interruption of a successful
                    // response as EOF so the guest lookup can use its single retry.
                    if (failure is java.net.ProtocolException && failure.message == "unexpected end of stream" &&
                        (response.body?.contentLength() ?: -1L) > 0L) {
                        throw java.io.EOFException("Incomplete HTTP response body").apply { initCause(failure) }
                    }
                    throw failure
                }
                if (url.substringBefore('?').endsWith("/player") && dataToSend != null && responseBody != null) {
                    // Keep release/debug comparisons useful without retaining raw network material.
                    runCatching {
                        Logger.i("NewPipeTransport", newPipeTransportSummary(dataToSend.toString(Charsets.UTF_8), responseBody,
                            response.code, requestBuilder.build().header("User-Agent").orEmpty()))
                    }
                }
                Response(response.code, response.message, response.headers.toMultimap(),
                    responseBody, response.request.url.toString())
            }
        }
    }
}

class NewPipeUtils(
    downloader: Downloader,
) {
    init {
        NewPipe.init(downloader)
        org.schabi.newpipe.extractor.utils.JavaScript.setExternalJavaScriptInterpreter { code, function, arguments ->
            BoundedPlayerJavaScript.run(code, function, arguments)
        }
    }

    fun getSignatureTimestamp(videoId: String): Result<Int> =
        runCatching {
            YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId)
        }

    fun getStreamUrl(
        format: PlayerResponse.StreamingData.Format,
        videoId: String,
    ): String? =
        try {
            Logger.d("NewPipeUtils", "Decoding playback format itag=${format.itag}")
            val url =
                format.url ?: format.signatureCipher?.let { signatureCipher ->
                    val params = parseQueryString(signatureCipher)
                    val obfuscatedSignature =
                        params["s"]
                            ?: throw ParsingException("Could not parse cipher signature")
                    val signatureParam =
                        params["sp"]
                            ?: throw ParsingException("Could not parse cipher signature parameter")
                    val url =
                        params["url"]?.let { URLBuilder(it) }
                            ?: throw ParsingException("Could not parse cipher url")
                    url.parameters[signatureParam] =
                        YoutubeJavaScriptPlayerManager.deobfuscateSignature(
                            videoId,
                            obfuscatedSignature,
                        )
                    url.toString()
                } ?: throw ParsingException("Could not find format url")

            YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(
                videoId,
                url,
            )
        } catch (e: Exception) {
            Logger.w("NewPipeUtils", "Playback format decode failed: ${e.javaClass.simpleName}")
            null
        }
}
