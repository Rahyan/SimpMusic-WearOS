package com.maxrave.kotlinytmusicscraper.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.net.cronet.okhttptransport.CronetInterceptor
import okhttp3.OkHttpClient
import org.chromium.net.CronetEngine
import org.chromium.net.CronetProvider

/**
 * One transfer worker owns this client for the public page and its script.
 * The packaged engine can deliver decoded chunks while a Bluetooth download
 * is in progress. No account or audio requests use this transport.
 */
internal class GuestPublicSource(
    private val context: Context,
    private val client: OkHttpClient,
    private val bluetooth: Boolean,
) : AutoCloseable {
    private var engine: CronetEngine? = null
    private var adapter: CronetInterceptor? = null
    val streaming get() = engine != null
    val page by lazy(LazyThreadSafetyMode.NONE) {
        if (bluetooth && client.proxy == null) open() ?: client else client
    }
    fun script() = page.forPublicPlayerScript(bluetooth && !streaming)

    private fun open(): OkHttpClient? {
        var created: CronetEngine? = null
        try {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val network = manager.boundNetworkForProcess ?: manager.activeNetwork ?: return null
            if (manager.defaultProxy != null || manager.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) != true) return null
            val provider = CronetProvider.getAllProviders(context).firstOrNull {
                it.name == CronetProvider.PROVIDER_NAME_APP_PACKAGED && it.isEnabled
            } ?: return null
            created = provider.createBuilder().enableQuic(false).enableHttp2(true).enableBrotli(true).build()
            created.bindToNetwork(network.networkHandle)
            val interceptor = CronetInterceptor.newBuilder(created).build()
            adapter = interceptor
            val http = client.newBuilder().addInterceptor(interceptor).build()
            engine = created
            return http
        } catch (_: LinkageError) {
            // This ABI may lack the packaged provider.
        } catch (_: Exception) {
            // Only setup failures are optional. HTTP failures still reach the resolver.
        } finally {
            if (engine == null) release(created)
        }
        BlockingExtraction.ensureActive()
        return null
    }

    override fun close() {
        val active = engine
        engine = null
        release(active)
    }

    private fun release(active: CronetEngine?) {
        // The adapter owns a separate, periodic cancellation check. Stopping
        // the native engine alone leaves that task running on the watch.
        val interceptor = adapter
        adapter = null
        runCatching { interceptor?.close() }
        runCatching { active?.shutdown() }
    }
}
