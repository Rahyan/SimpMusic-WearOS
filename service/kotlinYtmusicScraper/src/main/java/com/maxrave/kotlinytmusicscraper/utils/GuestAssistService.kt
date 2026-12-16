package com.maxrave.kotlinytmusicscraper.utils

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.NewPipe

/** Installed only by the companion. A Wear request can start this service with the UI closed. */
class GuestAssistService : WearableListenerService() {
    override fun onRequest(nodeId: String, path: String, data: ByteArray): Task<ByteArray> {
        val result = TaskCompletionSource<ByteArray>()
        if (path != GuestLookup.PATH || data.size !in 1..512 ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH) || !busy.tryLock()) {
            result.setResult(emptyReply)
            return result.task
        }
        val app = applicationContext
        // The request owns the task. The Play services binding may end before the network reply.
        worker.launch {
            try {
                val reply = withTimeoutOrNull(6_500L) {
                    val request = GuestLookup.parse(data)
                    val peers = Wearable.getNodeClient(app).connectedNodes.awaitGuestResult()
                    if (peers?.none { it.id == nodeId && it.isNearby } != false) return@withTimeoutOrNull null
                    val connectivity = app.getSystemService(ConnectivityManager::class.java)
                    val network = connectivity.activeNetwork ?: return@withTimeoutOrNull null
                    val response = guest(app).player(request.videoId, request.cpn, request.locale, network.networkHandle.toString())
                    if (network == connectivity.activeNetwork) request.encode(response) else null
                }
                result.trySetResult(reply ?: emptyReply)
            } catch (_: Exception) {
                // Do not send or log exceptions, visitor data or account state.
                result.trySetResult(emptyReply)
            } finally {
                busy.unlock()
                result.trySetResult(emptyReply)
            }
        }
        return result.task
    }

    private companion object {
        val emptyReply = byteArrayOf()
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val busy = Mutex()
        private var engine: StandaloneWebPlayer? = null

        // Separate cookie jar and runtime. Do not initialize the phone player or load its account.
        fun guest(context: Context): StandaloneWebPlayer = engine ?: run {
            if (NewPipe.getDownloader() == null) NewPipeUtils(NewPipeDownloaderImpl(null))
            StandaloneWebPlayer(context).also { engine = it }
        }
    }
}
