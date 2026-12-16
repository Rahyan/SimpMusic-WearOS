package com.maxrave.kotlinytmusicscraper.utils

import com.maxrave.common.BoundedMemoryCache

/** Reuse a verified warm fallback after native failure, without permanently disabling native. */
internal class GuestProviderPreference<K : Any>(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val recovered = BoundedMemoryCache<K, Long>(4)

    fun preferWeb(key: K, warm: Boolean): Boolean = warm && (recovered[key] ?: 0) > nowMs()
    fun recoveredThroughWeb(key: K) { recovered[key] = nowMs() + 5 * 60_000 }
    fun forget(key: K) { recovered.remove(key) }
}
