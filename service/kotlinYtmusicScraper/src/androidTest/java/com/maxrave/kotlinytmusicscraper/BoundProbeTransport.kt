package com.maxrave.kotlinytmusicscraper

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

/** Binds only the diagnostic UID. Wi-Fi stays available for ADB; no radio setting changes. */
internal class BoundProbeTransport private constructor(private val manager: ConnectivityManager) {
    private val original = manager.boundNetworkForProcess
    private val callbacks = mutableListOf<ConnectivityManager.NetworkCallback>()
    private var network: Network? = null

    fun checkBound() {
        check(manager.boundNetworkForProcess == checkNotNull(network))
        check(manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) == true)
    }

    fun close(): Boolean {
        val restored = manager.bindProcessToNetwork(original)
        callbacks.forEach { runCatching { manager.unregisterNetworkCallback(it) } }
        callbacks.clear()
        phase += ":restored"
        return restored && manager.boundNetworkForProcess == original
    }

    private suspend fun request(transport: Int): Network = withTimeout(15_000) {
        suspendCancellableCoroutine { continuation ->
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { if (continuation.isActive) continuation.resume(network) }
                override fun onUnavailable() { if (continuation.isActive) continuation.resumeWithException(java.io.IOException("Probe transport unavailable")) }
            }
            callbacks.add(callback)
            continuation.invokeOnCancellation { runCatching { manager.unregisterNetworkCallback(callback) } }
            try { manager.requestNetwork(NetworkRequest.Builder().addTransportType(transport)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback, 12_000) }
            catch (failure: Exception) { if (continuation.isActive) continuation.resumeWithException(failure) }
        }
    }

    companion object {
        @Volatile var phase = "not_requested"
            private set
        suspend fun bluetooth(context: Context): BoundProbeTransport {
            val probe = BoundProbeTransport(context.getSystemService(ConnectivityManager::class.java))
            try {
                phase = "request_wifi"
                probe.request(NetworkCapabilities.TRANSPORT_WIFI)
                phase = "request_bluetooth"
                probe.network = probe.request(NetworkCapabilities.TRANSPORT_BLUETOOTH)
                check(probe.manager.bindProcessToNetwork(probe.network))
                probe.checkBound()
                phase = "bound_bluetooth"
                return probe
            } catch (failure: Exception) { probe.close(); throw failure }
        }
    }
}
