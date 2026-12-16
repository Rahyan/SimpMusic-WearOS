package com.maxrave.kotlinytmusicscraper.utils

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** Shares concurrent lookups, never completed URLs. The final departing consumer cancels the
 * underlying extraction, while one consumer's cancellation cannot stop another one's playback. */
internal class SharedPlaybackRequests<K : Any, V : Any>(private val maximum: Int = 8) {
    private class Flight<V>(val task: Deferred<V>, var consumers: Int = 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val flights = mutableMapOf<K, Flight<V>>()

    suspend fun run(key: K, load: suspend () -> V): V {
        val flight = synchronized(lock) {
            val current = flights[key] ?: run {
                if (flights.size >= maximum) throw IOException("Playback lookups are busy; try again")
                Flight(scope.async(start = CoroutineStart.LAZY) { load() }).also { flights[key] = it }
            }
            current.consumers++
            current
        }
        flight.task.invokeOnCompletion { synchronized(lock) {
            if (flights[key] === flight) flights.remove(key)
        } }
        flight.task.start()
        try {
            return flight.task.await()
        } finally {
            val cancel = synchronized(lock) {
                flight.consumers--
                if (flight.consumers == 0 && flight.task.isActive) {
                    if (flights[key] === flight) flights.remove(key)
                    true
                } else false
            }
            if (cancel) flight.task.cancel()
        }
    }
}
