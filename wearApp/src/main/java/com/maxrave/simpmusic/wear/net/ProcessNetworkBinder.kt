package com.maxrave.simpmusic.wear.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import com.maxrave.logger.Logger

/**
 * WearOS commonly has both Wi-Fi and Bluetooth (phone proxy) networks active.
 * YouTube `googlevideo.com/videoplayback` URLs are often bound to the IP/network path
 * used when generating them (InnerTube player endpoint). If playback uses a different
 * network than the one used to generate the URL, the request can 403.
 *
 * Binding the process to validated Wi-Fi (when available) keeps URL generation + media
 * download on the same network, improving playback reliability on WearOS.
 */
class ProcessNetworkBinder(
    private val appContext: Context,
) {
    private val cm: ConnectivityManager =
        appContext.getSystemService(ConnectivityManager::class.java)

    private var started = false
    private val binding = ValidatedNetworkBinding<Network>(::findValidatedWifiNetwork) { network ->
        val accepted = runCatching { cm.bindProcessToNetwork(network) }.getOrDefault(false)
        Logger.w("NetBind", if (accepted) {
            if (network == null) "Released Wi-Fi binding" else "Bound to validated Wi-Fi"
        } else "Network binding change was not accepted")
        accepted
    }

    private val wifiCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                binding.available(network)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                binding.refresh()
            }

            override fun onLost(network: Network) {
                binding.refresh(network)
            }
        }

    private val defaultCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                binding.available(network)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                binding.refresh()
            }

            override fun onLost(network: Network) {
                binding.refresh(network)
            }
        }

    @Synchronized fun start() {
        if (started) return
        started = true
        runCatching {
            val req =
                NetworkRequest
                    .Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
            cm.registerNetworkCallback(req, wifiCallback)
        }.onFailure {
            Logger.w("NetBind", "registerNetworkCallback(wifi) failed: ${it.javaClass.simpleName}")
        }

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(defaultCallback)
            }
        }.onFailure {
            Logger.w("NetBind", "registerDefaultNetworkCallback failed: ${it.javaClass.simpleName}")
        }

        binding.start()
    }

    @Synchronized fun stop() {
        started = false
        binding.stop()
        runCatching { cm.unregisterNetworkCallback(wifiCallback) }
        runCatching { cm.unregisterNetworkCallback(defaultCallback) }
    }

    private fun findValidatedWifiNetwork(excluded: Set<Network>): Network? {
        val networks =
            runCatching { cm.allNetworks.toList() }
                .getOrDefault(emptyList())

        for (n in networks) {
            if (n in excluded) continue
            val caps = runCatching { cm.getNetworkCapabilities(n) }.getOrNull() ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            // Prefer validated Wi-Fi to avoid binding to a captive portal / no-internet AP.
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) continue
            return n
        }
        return null
    }

}
