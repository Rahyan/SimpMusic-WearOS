package com.maxrave.kotlinytmusicscraper.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

private data class ProviderReply<T>(val value: T?)

/** Extract and validate one provider at a time; expensive fallbacks run only when needed. */
internal suspend fun <T : Any> firstPlayableProvider(
    providers: List<Pair<String, suspend () -> T?>>,
    isPlayable: suspend (String, T) -> Boolean,
    providerTimeoutMs: () -> Long? = { null },
    onFailure: (String, Exception) -> Unit = { _, _ -> },
): Pair<String, T>? {
    for ((name, extract) in providers) {
        try {
            val budget = providerTimeoutMs()
            if (budget != null && budget <= 0) break
            val response = (if (budget == null) extract() else {
                (withTimeoutOrNull(budget) { ProviderReply(extract()) }
                    ?: throw java.net.SocketTimeoutException("Player provider deadline exceeded")).value
            }) ?: continue
            if (isPlayable(name, response)) return name to response
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onFailure(name, error)
        }
    }
    return null
}

/**
 * Give the watch the first chance. If it stalls, let a verified phone answer win without
 * waiting out the native deadline. A missing or failed phone never cancels a live watch
 * request. A definitive native failure stops the race as soon as it is known.
 */
internal suspend fun <T : Any> nativeWithDelayedAssist(
    native: suspend () -> T?,
    mayRecover: () -> Boolean,
    assist: suspend () -> T?,
    delayMs: Long = 2_200L,
    standalone: suspend () -> T? = { null },
    standaloneGraceMs: Long = 3_000L,
    clock: TimeSource = TimeSource.Monotonic,
): T? = coroutineScope {
    val local = async(start = CoroutineStart.UNDISPATCHED) { native() }
    val early = withTimeoutOrNull(delayMs) { ProviderReply(local.await()) }
    if (early != null) {
        return@coroutineScope early.value ?: if (mayRecover()) assist() ?: standalone() else null
    }

    val fallback = async {
        // The native request is already running while we wait for a nearby
        // phone. Don't charge that time twice if its reply is unusable.
        val started = clock.markNow()
        assist()?.let { return@async it }
        val remaining = standaloneGraceMs - started.elapsedNow().inWholeMilliseconds
        val settled = if (local.isCompleted) ProviderReply(local.await())
            else withTimeoutOrNull(remaining) { ProviderReply(local.await()) }
        if (settled != null && (settled.value != null || !mayRecover())) return@async null
        standalone()
    }
    select {
        local.onAwait { value ->
            if (value == null && mayRecover()) fallback.await() else {
                fallback.cancel()
                value
            }
        }
        fallback.onAwait { value ->
            when {
                value == null -> local.await()
                local.isCompleted -> local.await() ?: value.takeIf { mayRecover() }
                else -> {
                    local.cancel()
                    value
                }
            }
        }
    }
}
