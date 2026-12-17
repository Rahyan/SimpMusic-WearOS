package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.firstPlayableProvider
import com.maxrave.kotlinytmusicscraper.utils.nativeWithDelayedAssist
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.junit.Assert.*
import org.junit.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class PlayerProviderChainTest {
    @Test fun fastLocalSuccessAndDefinitiveRejectionNeverContactPhone() = runBlocking {
        val failIfCalled: suspend () -> String? = { error("Unexpected phone request") }
        assertEquals("local", nativeWithDelayedAssist({ "local" }, { true }, failIfCalled))
        assertNull(nativeWithDelayedAssist({ null }, { false }, failIfCalled))
    }

    @Test fun immediateRecoverableFailureDoesNotWaitForTimer() = runBlocking {
        withTimeout(2_000) {
            assertEquals("phone", nativeWithDelayedAssist({ null }, { true }, { "phone" }, 60_000))
        }
    }

    @Test fun phoneCanRescueStalledNativeAndCancelIt() = runBlocking {
        val stopped = CompletableDeferred<Unit>()
        withTimeout(2_000) {
            assertEquals("phone", nativeWithDelayedAssist(
                { try { awaitCancellation() } finally { stopped.complete(Unit) } },
                { true }, { "phone" }, 1,
            ))
            stopped.await()
        }
    }

    @Test fun missingPhonePreservesNativeInFlight() = runBlocking {
        val answer = CompletableDeferred<String>()
        withTimeout(2_000) {
            assertEquals("local", nativeWithDelayedAssist(
                { answer.await() }, { true }, { answer.complete("local"); null }, 1,
            ))
        }
    }

    @Test fun localSuccessOrRejectionCancelsUnfinishedAssist() = runBlocking {
        for (answer in listOf("local", null)) {
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            withTimeout(2_000) {
                val actual = nativeWithDelayedAssist(
                    { started.await(); answer },
                    { false },
                    { try { started.complete(Unit); awaitCancellation() } finally { stopped.complete(Unit) } },
                    1,
                )
                assertEquals(answer, actual)
                stopped.await()
            }
        }
    }

    @Test fun stalledNativeCanRecoverWithoutAnyPhone() = runBlocking {
        withTimeout(2_000) {
            val result = nativeWithDelayedAssist(
                { awaitCancellation() }, { true }, { null }, 1, { "watch web" }, 1,
            )
            assertEquals("watch web", result)
        }
    }

    @Test fun initialWaitAndPhoneCheckShareTheSameHeadStart() = runBlocking {
        val clock = TestTimeSource()
        val order = mutableListOf<String>()
        withTimeout(1_000) {
            val reply = nativeWithDelayedAssist(
                native = { order.add("native"); clock += 2.seconds; awaitCancellation() },
                mayRecover = { true },
                assist = { order.add("phone"); clock += 1.seconds; null },
                delayMs = 1,
                standalone = { order.add("standalone"); "watch" },
                clock = clock,
            )
            assertEquals("watch", reply)
            assertEquals(listOf("native", "phone", "standalone"), order)
        }
    }

    @Test fun slowMissingPhoneConsumesTheNativeGracePeriod() = runBlocking {
        val clock = TestTimeSource()
        withTimeout(2_000) {
            val result = nativeWithDelayedAssist(
                native = { awaitCancellation() },
                mayRecover = { true },
                assist = { clock += 4.seconds; null },
                delayMs = 1,
                standalone = { "watch web" },
                clock = clock,
            )
            assertEquals("watch web", result)
        }
    }

    @Test fun failedPhoneAndWebDoNotDiscardSlowNativeSuccess() = runBlocking {
        val done = CompletableDeferred<Unit>()
        withTimeout(2_000) {
            val result = nativeWithDelayedAssist(
                { done.await(); "native" }, { true }, { null }, 1,
                { done.complete(Unit); null }, 1,
            )
            assertEquals("native", result)
        }
    }

    @Test fun cancellationPropagatesToBothLookups() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val localStopped = CompletableDeferred<Unit>()
        val phoneStopped = CompletableDeferred<Unit>()
        withTimeout(2_000) {
            val operation = async(start = CoroutineStart.UNDISPATCHED) {
                nativeWithDelayedAssist<String>(
                    { try { awaitCancellation() } finally { localStopped.complete(Unit) } },
                    { true },
                    { try { started.complete(Unit); awaitCancellation() } finally { phoneStopped.complete(Unit) } },
                    1,
                )
            }
            started.await()
            operation.cancelAndJoin()
            localStopped.await()
            phoneStopped.await()
        }
    }

    @Test fun providerTimeoutCanFallThroughWithoutCancellingTheResolution() = runBlocking {
        var budgets = 0
        val failures = mutableListOf<Pair<String, Exception>>()
        val result = firstPlayableProvider<String>(
            listOf("stalled" to { awaitCancellation() }, "working" to { "audio" }),
            isPlayable = { _, _ -> true },
            providerTimeoutMs = { if (budgets++ == 0) 1L else 1_000L },
            onFailure = { name, failure -> failures += name to failure },
        )
        assertEquals("working" to "audio", result)
        assertTrue(currentCoroutineContext().isActive)
        assertEquals("stalled", failures.single().first)
        assertTrue(failures.single().second is java.net.SocketTimeoutException)
    }

    @Test fun anEmptyProviderReplyIsNotReportedAsATimeout() = runBlocking {
        var failures = 0
        val result = firstPlayableProvider<String>(listOf("empty" to { null }, "working" to { "audio" }),
            isPlayable = { _, _ -> true }, providerTimeoutMs = { 1_000 }, onFailure = { _, _ -> failures++ })
        assertEquals("working" to "audio", result)
        assertEquals(0, failures)
    }

    @Test fun anExpiredAlternativeBudgetStartsNoAdditionalProvider() = runBlocking {
        val result = firstPlayableProvider(listOf("late" to { error("No new request should start") }),
            isPlayable = { _, _ -> true }, providerTimeoutMs = { 0L })
        assertNull(result)
    }

    @Test fun directSuccessDoesNotStartSlowFallback() = runBlocking {
        var fallbackCalled = false
        val result = firstPlayableProvider(
            listOf("direct" to { "stream" }, "fallback" to { fallbackCalled = true; "other" }),
            isPlayable = { _, _ -> true },
        )
        assertEquals("direct" to "stream", result)
        assertFalse(fallbackCalled)
    }

    @Test fun brokenExtractorAndRejectedUrlDoNotPreventRecovery() = runBlocking {
        val failures = mutableListOf<String>()
        val result = firstPlayableProvider(
            listOf("broken" to { throw IllegalStateException("extractor failed") },
                "blocked" to { "403" }, "working" to { "200" }),
            isPlayable = { _, response -> response == "200" },
            onFailure = { name, _ -> failures.add(name) },
        )
        assertEquals("working" to "200", result)
        assertEquals(listOf("broken"), failures)
    }

    @Test fun cancellationStopsAllNetworkFallbacks() = runBlocking {
        var fallbackCalled = false
        try {
            firstPlayableProvider(
                listOf("cancelled" to { throw CancellationException("deadline") },
                    "fallback" to { fallbackCalled = true; "stream" }),
                isPlayable = { _, _ -> true },
            )
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertFalse(fallbackCalled)
        }
    }
}
