package com.maxrave.media3.exoplayer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Local playback needs CPU support, but must not retain a Wi-Fi lock. Called on the player thread. */
internal class PlaybackWakeController<K : Any>(
    private val scope: CoroutineScope,
    private val isOfflineSource: suspend (K) -> Boolean,
    private val networkWake: (Boolean) -> Unit,
) {
    private var revision = 0L
    private var pending: Job? = null

    fun changed(key: K?, knownLocal: Boolean = false) {
        val ticket = ++revision
        pending?.cancel()
        if (key == null || knownLocal) { networkWake(false); return }
        // Keep network playback safe while the file/cache inventory is checked off-thread.
        networkWake(true)
        pending = scope.launch {
            val offline = try { isOfflineSource(key) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            if (revision == ticket) networkWake(!offline)
        }
    }
}
