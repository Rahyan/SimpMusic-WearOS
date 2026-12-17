package com.maxrave.kotlinytmusicscraper

import com.maxrave.common.PlaybackTimeouts
import com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction
import com.maxrave.kotlinytmusicscraper.utils.GuestBrowserBudget
import com.maxrave.kotlinytmusicscraper.utils.GuestPlayerSetup
import com.maxrave.kotlinytmusicscraper.utils.PublicPlayerCache
import com.maxrave.kotlinytmusicscraper.utils.forPublicPlayerScript
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class GuestPlayerSetupTest {
    private val worker = Executors.newSingleThreadExecutor()

    @After fun stopWorker() {
        worker.shutdownNow()
    }

    @Test fun audioCheckOverlapsCleanupButARejectedRangeCannotPass() {
        val started = CountDownLatch(1)
        val cleaned = CountDownLatch(1)
        val owner = Thread.currentThread()
        val rejection = IOException("wrong media range")
        val failure = assertThrows(IOException::class.java) {
            GuestPlayerSetup.fetchWhileFinishing(worker, fetch = {
                assertNotSame(owner, Thread.currentThread())
                started.countDown()
                assertTrue(cleaned.await(2, TimeUnit.SECONDS))
                throw rejection
            }) {
                assertSame(owner, Thread.currentThread())
                assertTrue(started.await(2, TimeUnit.SECONDS))
                cleaned.countDown()
            }
        }
        assertSame(rejection, failure)
    }

    @Test fun cleanupFailureCancelsTheRangeAndFreesTheWorker() {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val failure = IOException("runtime closed")
        val caught = assertThrows(IOException::class.java) {
            GuestPlayerSetup.fetchWhileFinishing(worker, fetch = {
                BlockingExtraction.onCancel { cancelled.countDown() }.use {
                    started.countDown()
                    cancelled.await(5, TimeUnit.SECONDS)
                }
            }) {
                assertTrue(started.await(2, TimeUnit.SECONDS))
                throw failure
            }
        }
        assertSame(failure, caught)
        assertTrue(cancelled.await(1, TimeUnit.SECONDS))
        assertTrue(worker.submit<Boolean> { true }.get(2, TimeUnit.SECONDS))
    }

    private fun <T> loadFile(
        cached: PublicPlayerCache.Prepared?,
        download: () -> String,
        initialize: (() -> Unit) -> T,
    ) = GuestPlayerSetup.load(worker, { Unit }, { cached }, { download() }, {}) { _, check ->
        initialize(check)
    }

    @Test fun parsingBeginsWithTheTransferAndSetupDoesNotWaitForTheParser() = runBlocking {
        val parsing = CountDownLatch(1)
        val release = CountDownLatch(1)
        BlockingExtraction.run(5_000) {
            val owner = Thread.currentThread()
            GuestPlayerSetup.Preparation { source ->
                assertNotSame(owner, Thread.currentThread())
                assertEquals("var sts = 12345", source)
                parsing.countDown()
                assertTrue(release.await(3, TimeUnit.SECONDS))
                "prepared"
            }.use { preparation ->
                val (value, setup) = GuestPlayerSetup.load(
                    worker, { Unit }, { null }, { "var sts = 12345" },
                    { assertTrue(parsing.await(2, TimeUnit.SECONDS)) }, preparation,
                ) { _, check ->
                    assertSame(owner, Thread.currentThread())
                    check()
                    "bound"
                }
                assertEquals("bound", value)
                assertEquals(12345, setup.timestamp)
                release.countDown()
                assertEquals("prepared", preparation.await())
            }
        }
    }

    @Test fun pageAndFileTransportClosesOnItsWorkerOnHitMissAndFailure() {
        for (scenario in listOf("hit", "miss", "page", "file")) {
            var openedBy: Thread? = null
            val closed = mutableListOf<Thread>()
            val result = runCatching {
                GuestPlayerSetup.load(worker, {
                    openedBy = Thread.currentThread()
                    if (scenario == "page") throw IOException("page")
                    Unit
                }, {
                    if (scenario == "hit") PublicPlayerCache.Prepared(12345, "cached") else null
                }, {
                    assertNotEquals("hit", scenario)
                    if (scenario == "file") throw IOException("file")
                    "sts:12345"
                }, {}, source = AutoCloseable { closed.add(Thread.currentThread()) }) { _, check -> check() }
            }
            if (scenario == "file" || scenario == "page") {
                assertEquals(scenario, result.exceptionOrNull()?.message)
            } else {
                assertEquals(scenario == "hit", result.getOrThrow().second.prepared)
            }
            assertNotSame(Thread.currentThread(), openedBy)
            assertSame(openedBy, closed.single())
        }
    }

    @Test fun slowParserNeverBlocksTransferOrPublishesAnIncompleteFile() {
        val pool = Executors.newFixedThreadPool(2)
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        try {
            GuestPlayerSetup.Preparation { error("unexpected second parser") }.use { prep ->
                val (_, setup) = GuestPlayerSetup.load(pool, { Unit }, { null }, {
                    prep.preview(pool, { take ->
                        val first = take()
                        assertFalse(first.complete)
                        assertEquals("first", first.text())
                        started.countDown()
                        assertTrue(finish.await(3, TimeUnit.SECONDS))
                        val last = take()
                        assertTrue(last.complete)
                        last.text()
                    }) { "first" }
                    assertTrue(started.await(2, TimeUnit.SECONDS))
                    repeat(3) {
                        prep.preview(pool, { error("must keep one parser") }) { error("obsolete prefix") }
                    }
                    "sts:12345;complete"
                }, {}, prep) { _, check -> check() }
                assertEquals(12345, setup.timestamp)
                finish.countDown()
                assertEquals(setup.source, prep.await())
            }
        } finally {
            finish.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun brokenTransferCancelsAPrefixParserWaitingForMoreInput() {
        val pool = Executors.newFixedThreadPool(2)
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        try {
            GuestPlayerSetup.Preparation { error("unexpected whole-file parse") }.use { prep ->
                val failure = assertThrows(IOException::class.java) {
                    GuestPlayerSetup.load<Unit, Unit>(pool, { Unit }, { null }, {
                        prep.preview(pool, { take ->
                            try {
                                take()
                                started.countDown()
                                take().text()
                            } finally { stopped.countDown() }
                        }) { "incomplete" }
                        assertTrue(started.await(2, TimeUnit.SECONDS))
                        throw IOException("truncated")
                    }, {}, prep) { _, check -> check() }
                }
                assertEquals("truncated", failure.message)
                assertTrue(stopped.await(2, TimeUnit.SECONDS))
            }
        } finally { pool.shutdownNow() }
    }

    @Test fun queuedPrefixOnSingleWorkerCanUseCompleteFileWithoutDeadlock() {
        GuestPlayerSetup.Preparation { error("unexpected whole-file parse") }.use { prep ->
            GuestPlayerSetup.load(worker, { Unit }, { null }, {
                prep.preview(worker, { take ->
                    val part = take()
                    assertTrue(part.complete)
                    part.text()
                }) { error("obsolete") }
                "sts:12345"
            }, {}, prep) { _, check -> check() }
            assertEquals("sts:12345", prep.await())
        }
    }

    @Test fun noParsingOnCacheHitAndNoParserFailureBeforeAccessIsKnown() {
        GuestPlayerSetup.Preparation { error("must not parse a cache hit") }.use { preparation ->
            val cached = PublicPlayerCache.Prepared(12345, "ready")
            val (_, setup) = GuestPlayerSetup.load(
                worker, { Unit }, { cached }, { error("must not download") }, {}, preparation,
            ) { _, check -> check() }
            assertEquals("ready", setup.source)
            assertNull(preparation.await())
        }
        val failed = CountDownLatch(1)
        GuestPlayerSetup.Preparation { failed.countDown(); throw IOException("bad syntax") }.use { preparation ->
            GuestPlayerSetup.load(
                worker, { Unit }, { null }, { "sts:12345" }, {}, preparation,
            ) { _, check ->
                assertTrue(failed.await(2, TimeUnit.SECONDS))
                check()
            }
            assertEquals("bad syntax", assertThrows(IOException::class.java) { preparation.await() }.message)
        }
    }

    @Test fun rejectingARecordingOrFailedBindingStopsTheParserAndReleasesTheOnlyWorker() {
        for (duringBinding in listOf(false, true)) {
            val started = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            val failure = assertThrows(IOException::class.java) {
                GuestPlayerSetup.Preparation {
                    BlockingExtraction.onCancel { cancelled.countDown() }.use {
                        started.countDown()
                        assertTrue(cancelled.await(3, TimeUnit.SECONDS))
                        BlockingExtraction.ensureActive()
                    }
                    error("cancelled preparation returned")
                }.use { preparation ->
                    GuestPlayerSetup.load(
                        worker, { Unit }, { null }, { "sts:12345" }, {}, preparation,
                    ) { _, _ ->
                        assertTrue(started.await(2, TimeUnit.SECONDS))
                        if (duringBinding) throw IOException("binding")
                    }
                    throw IOException("unavailable")
                }
            }
            assertEquals(if (duringBinding) "binding" else "unavailable", failure.message)
            assertTrue(cancelled.await(2, TimeUnit.SECONDS))
            assertEquals("free", worker.submit<String> { "free" }.get(2, TimeUnit.SECONDS))
        }
    }

    @Test fun localSetupAndPageOverlapAndTheFileStartsWithoutWaitingForTheOwner() = runBlocking {
        val localStarted = CountDownLatch(1)
        val downloading = CountDownLatch(1)
        val binding = CountDownLatch(1)
        val (value, setup) = BlockingExtraction.run(5_000) {
            val owner = Thread.currentThread()
            GuestPlayerSetup.load(
                worker,
                fetchPage = {
                    assertNotSame(owner, Thread.currentThread())
                    assertTrue(localStarted.await(2, TimeUnit.SECONDS))
                    "page-1"
                },
                cached = { null },
                download = { page ->
                    assertEquals("page-1", page)
                    downloading.countDown()
                    assertTrue(binding.await(2, TimeUnit.SECONDS))
                    "var sts = 12345"
                },
                loadLocal = { check ->
                    assertSame(owner, Thread.currentThread())
                    localStarted.countDown()
                    assertTrue(downloading.await(2, TimeUnit.SECONDS))
                    check()
                },
            ) { page, check ->
                assertSame(owner, Thread.currentThread())
                binding.countDown()
                check()
                page
            }
        }
        assertEquals("page-1", value)
        assertEquals(12345, setup.timestamp)
    }

    @Test fun pageFailureDoesNotHangOrStartThePublicTransfer() {
        val failure = IOException("no page")
        val caught = assertThrows(IOException::class.java) {
            GuestPlayerSetup.load<String, Unit>(worker, { throw failure }, { error("cache") },
                { error("transfer") }, {}) { _, _ -> error("binding") }
        }
        assertSame(failure, caught)
    }

    @Test fun aFailedLocalLoadCancelsAnUnfinishedPage() {
        val fetching = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val failure = IOException("local setup")
        val caught = assertThrows(IOException::class.java) {
            GuestPlayerSetup.load<String, Unit>(worker, {
                BlockingExtraction.onCancel { stopped.countDown() }.use {
                    fetching.countDown()
                    stopped.await(5, TimeUnit.SECONDS)
                    "page"
                }
            }, { error("cache") }, { error("transfer") }, {
                assertTrue(fetching.await(2, TimeUnit.SECONDS))
                throw failure
            }) { _, _ -> error("binding") }
        }
        assertSame(failure, caught)
        assertTrue(stopped.await(2, TimeUnit.SECONDS))
        assertEquals("free", worker.submit<String> { "free" }.get(2, TimeUnit.SECONDS))
    }

    @Test fun deadlineInterruptsTheWaitForAPageAndReleasesTheWorker() {
        val stopped = CountDownLatch(1)
        assertThrows(java.net.SocketTimeoutException::class.java) {
            runBlocking {
                BlockingExtraction.run(500) {
                    GuestPlayerSetup.load<String, Unit>(worker, {
                        try { CountDownLatch(1).await(5, TimeUnit.SECONDS); "too late" }
                        finally { stopped.countDown() }
                    }, { null }, { error("transfer") }, {}) { _, _ -> error("binding") }
                }
            }
        }
        assertTrue(stopped.await(2, TimeUnit.SECONDS))
        assertEquals("free", worker.submit<String> { "free" }.get(2, TimeUnit.SECONDS))
    }

    @Test fun publicTransferAndSetupOverlapButNativeWorkStaysOnTheOwner() = runBlocking {
        val started = CountDownLatch(1)
        val initialized = CountDownLatch(1)
        val (result, setup) = BlockingExtraction.run(5_000) {
            val owner = Thread.currentThread()
            loadFile(null, download = {
                assertNotSame(owner, Thread.currentThread())
                started.countDown()
                assertTrue(initialized.await(2, TimeUnit.SECONDS))
                "var sts = 12345"
            }) { checkTransfer ->
                assertSame(owner, Thread.currentThread())
                assertTrue(started.await(2, TimeUnit.SECONDS))
                checkTransfer() // A still-progressing download must not stall setup.
                initialized.countDown()
                5678L
            }
        }
        assertFalse(setup.prepared)
        assertEquals("var sts = 12345", setup.source)
        assertEquals(12345, setup.timestamp)
        assertEquals(5678L, result)
    }

    @Test fun largeScriptCanUseTheColdLookupBudgetWithoutRelaxingIdleOrMediaTimeouts() {
        val base = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
        val script = base.forPublicPlayerScript(overBluetooth = true)
        assertEquals(PlaybackTimeouts.COLD_GUEST_MS, script.callTimeoutMillis.toLong())
        assertEquals(base.readTimeoutMillis, script.readTimeoutMillis)
        assertEquals(base.connectTimeoutMillis, script.connectTimeoutMillis)
        assertSame(base.connectionPool, script.connectionPool)
        assertEquals(12_000, base.callTimeoutMillis)
        assertTrue(base.interceptors.isEmpty())
        val direct = base.forPublicPlayerScript(overBluetooth = false)
        assertEquals(base.interceptors, direct.interceptors)
        assertEquals(script.callTimeoutMillis, direct.callTimeoutMillis)
    }

    @Test fun publicScriptsAcceptBrotliGzipAndUncompressedResponses() {
        val original = "public-script-fixture"
        // All three payloads decode to the same bytes before size and syntax checks.
        val payloads = mapOf(
            "br" to java.util.Base64.getDecoder().decode("CwqAcHVibGljLXNjcmlwdC1maXh0dXJlAw=="),
            "gzip" to java.util.Base64.getDecoder().decode("H4sIAAAAAAAACisoTcrJTNYtTi7KLCjRTcusKCktSgUARNe5eBUAAAA="),
            "identity" to original.toByteArray(),
        )
        val script = OkHttpClient().forPublicPlayerScript(overBluetooth = true)
        for ((encoding, bytes) in payloads) {
            val client = script.newBuilder().addInterceptor { chain ->
                val accepted = chain.request().header("Accept-Encoding").orEmpty().split(',').map { it.trim() }
                assertTrue(accepted.containsAll(listOf("br", "gzip")))
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").header("Content-Encoding", encoding)
                    .body(bytes.toResponseBody()).build()
            }.build()
            val request = Request.Builder().url("https://example.invalid/player.js").build()
            client.newCall(request).execute().use { assertEquals(original, it.body.string()) }
        }
    }

    @Test fun aCacheHitSkipsThePublicFileTransfer() {
        val cached = PublicPlayerCache.Prepared(67890, "cached")
        val (result, setup) = loadFile(cached, { error("unexpected download") }) { checkTransfer ->
            checkTransfer()
            42L
        }
        assertTrue(setup.prepared)
        assertEquals("cached", setup.source)
        assertEquals(67890, setup.timestamp)
        assertEquals(42L, result)
    }

    @Test fun aFailedTransferStopsSetupAtItsNextCheckpoint() {
        val failure = IOException("fixture")
        val caught = assertThrows(IOException::class.java) {
            loadFile(null, { throw failure }) { checkTransfer ->
                // A marker on the same serial worker guarantees the transfer finished.
                worker.submit {}.get(2, TimeUnit.SECONDS)
                checkTransfer()
                error("setup continued after failure")
            }
        }
        assertSame(failure, caught)
    }

    @Test fun theFinalJoinRejectsAnInvalidFileEvenAfterSuccessfulSetup() {
        assertThrows(IOException::class.java) {
            loadFile(null, { "missing timestamp" }) { 123L }
        }
    }

    @Test fun setupFailureCancelsTheTransferAndFreesTheWorker() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val client = OkHttpClient().forPublicPlayerScript(overBluetooth = true).newBuilder().addInterceptor {
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            throw IOException("fixture")
        }.build()
        val call = client.newCall(Request.Builder().url("https://example.invalid/player.js").build())
        val failure = IOException("initialization failed")
        try {
            val caught = assertThrows(IOException::class.java) {
                loadFile(null, download = {
                    BlockingExtraction.request(call) { call.execute().use { error("unexpected reply") } }
                }) {
                    assertTrue(started.await(2, TimeUnit.SECONDS))
                    throw failure
                }
            }
            assertSame(failure, caught)
            assertTrue(call.isCanceled())
        } finally { release.countDown() }
        assertEquals("free", worker.submit<String> { "free" }.get(2, TimeUnit.SECONDS))
    }

    @Test fun skippingTheTrackCancelsBothPartsBeforeTheyCanPublishAResult(): Unit = runBlocking {
        val started = CountDownLatch(2)
        val cancelled = CountDownLatch(2)
        val task = launch(Dispatchers.Default) {
            BlockingExtraction.run(10_000) {
                fun waitForCancellation() {
                    BlockingExtraction.onCancel { cancelled.countDown() }.use {
                        started.countDown()
                        cancelled.await(5, TimeUnit.SECONDS)
                        BlockingExtraction.ensureActive()
                    }
                }
                loadFile(null, { waitForCancellation(); "var sts = 12345" }) {
                    waitForCancellation()
                    1L
                }
                fail("the cancelled request completed")
            }
        }
        assertTrue(started.await(3, TimeUnit.SECONDS))
        task.cancelAndJoin()
        assertTrue(cancelled.await(2, TimeUnit.SECONDS))
    }

    @Test fun smallResourceFailurePreventsTheBulkTransfer() {
        val failure = IOException("resource unavailable")
        val caught = assertThrows(IOException::class.java) {
            GuestPlayerSetup.load<String, Unit>(worker, { throw failure }, { null },
                { error("bulk request") }, {}) { _, _ -> error("binding") }
        }
        assertSame(failure, caught)
    }

    @Test fun localSetupOverlapsTheSmallResourceWithoutWaitingForASecondWorker() {
        val local = CountDownLatch(1)
        val transfer = CountDownLatch(1)
        val (result, setup) = GuestPlayerSetup.load(worker, {
            assertTrue(local.await(2, TimeUnit.SECONDS))
            "page" to "small"
        }, { null }, { (page, resource) ->
            assertEquals("page", page)
            assertEquals("small", resource)
            transfer.countDown()
            "sts:12345"
        }, { local.countDown() }) { (_, resource), check ->
            assertTrue(transfer.await(2, TimeUnit.SECONDS))
            check()
            resource
        }
        assertEquals("small", result)
        assertEquals(12345, setup.timestamp)
    }

    @Test fun onlyUnscheduledLocalTimeCanRestorePartOfTheFinalBudget() {
        var elapsed = 0L
        var process = 0L
        fun simulate(wall: Long, cpu: Long): GuestBrowserBudget =
            GuestBrowserBudget(20_000, { elapsed }, { process }).apply {
                local { elapsed += wall; process += cpu }
            }

        assertEquals(16_000L, simulate(4000, 2000).finalMs)
        assertEquals(6_000L, simulate(14_000, 14_000).finalMs)
        assertEquals(6_000L, simulate(14_000, 25_000).finalMs)
        assertEquals(0L, simulate(20_000, 1000).finalMs)
        assertEquals(6000L, simulate(19_000, 3000).finalMs)
        assertEquals(8500L, simulate(14_000, 11_500).finalMs)
        val busy = simulate(12_067, 5114)
        elapsed += 7_000 // Waiting for the network is outside local work.
        busy.local { elapsed += 2181; process += 1403 }
        assertEquals(5752L, busy.remainingMs)
        assertEquals(10_000L, busy.finalMs)
    }
}
