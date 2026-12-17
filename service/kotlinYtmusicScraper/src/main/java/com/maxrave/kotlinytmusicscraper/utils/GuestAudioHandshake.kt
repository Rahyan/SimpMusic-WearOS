package com.maxrave.kotlinytmusicscraper.utils

import com.maxrave.common.WatchOfflinePolicy
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Overlap DNS and TLS with local work on an already selected audio format.
 * OkHttp opens the connection before calling network interceptors. The actual
 * HTTP request waits for the final URL and keeps the original range headers.
 */
internal class GuestAudioHandshake private constructor(
    private val gate: Gate,
    private val check: BlockingExtraction.Pending<Boolean>,
) : AutoCloseable {
    // Only a failure before sending the request can fall back to a normal
    // request. A rejected range must propagate, never be retried here.
    fun finish(url: HttpUrl): Boolean? {
        gate.resolve(url)
        return try {
            check.await()
        } catch (failure: IOException) {
            BlockingExtraction.ensureActive()
            if (gate.sent.get()) throw failure
            null
        }
    }

    override fun close() {
        check.close()
    }

    private class Gate(private val address: HttpUrl) : Interceptor {
        private val target = CompletableFuture<HttpUrl>()
        val sent = AtomicBoolean()

        fun resolve(url: HttpUrl) {
            target.complete(url)
        }

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            BlockingExtraction.ensureActive()
            WatchOfflinePolicy.requireOnline()
            if (request.url != address) {
                if (!sent.get()) throw IOException("Unexpected media connection")
                return chain.proceed(request) // Normal redirect after the resolved GET.
            }
            val url = try {
                target.get(3, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                throw InterruptedIOException("Media connection no longer needed")
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Media connection cancelled")
            }
            if (url.encodedQuery == null || url.newBuilder().query(null).build() != address)
                throw IOException("Media endpoint changed")
            BlockingExtraction.ensureActive()
            WatchOfflinePolicy.requireOnline()
            sent.set(true)
            return chain.proceed(request.newBuilder().url(url).build())
        }
    }

    companion object {
        fun start(
            worker: ExecutorService,
            client: OkHttpClient,
            url: HttpUrl,
            read: (OkHttpClient, HttpUrl) -> Boolean,
        ): GuestAudioHandshake? {
            if (!url.isHttps || url.port != 443 || !url.host.endsWith(".googlevideo.com") ||
                url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
                client.proxy != null || client.cache != null
            ) return null
            val address = url.newBuilder().query(null).build()
            val gate = Gate(address)
            val guarded = client.newBuilder().addNetworkInterceptor(gate).build()
            return try {
                GuestAudioHandshake(gate, BlockingExtraction.fork(worker) { read(guarded, address) })
            } catch (_: IOException) {
                BlockingExtraction.ensureActive()
                null
            }
        }
    }
}
