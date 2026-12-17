package com.maxrave.kotlinytmusicscraper.utils

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService

/** Download and parse public source on workers. The browser and decoder stay on their owner. */
internal class GuestPlayerSetup private constructor(
    val timestamp: Int,
    val source: String,
    val prepared: Boolean,
) {
    /** Owned by a single lookup. Syntax errors are only relevant to a playable track
     * that actually needs the decoder. Closing an unused result cancels any work left. */
    class Preparation(private val parse: (String) -> String) : AutoCloseable {
        private var pending: BlockingExtraction.Pending<String?>? = null
        private var streaming: BlockingExtraction.Pending<String>? = null
        internal class Part(val complete: Boolean, val text: () -> String)
        private val latest = ArrayBlockingQueue<Part>(1)

        // Called only by the transfer worker. Never stall the socket behind
        // syntax work. Keep at most one outstanding prefix, and always replace
        // it with the complete, size-checked source when the download ends.
        internal fun preview(
            worker: ExecutorService,
            scan: (next: () -> Part) -> String,
            text: () -> String,
        ) {
            BlockingExtraction.ensureActive()
            if (streaming == null) {
                streaming = try {
                    BlockingExtraction.fork(worker) { scan { latest.take() } }
                } catch (_: java.io.IOException) {
                    BlockingExtraction.ensureActive()
                    return // Busy pool. Use the original whole-file parser.
                }
            }
            latest.poll()
            latest.add(Part(false, text))
        }

        internal fun complete(source: String) {
            if (streaming == null) return
            latest.poll()
            latest.add(Part(true) { source })
        }

        internal fun parseIfNeeded(source: String): String? = if (streaming == null) parse(source) else null

        internal fun takeOwnership(task: BlockingExtraction.Pending<String?>) {
            check(pending == null)
            pending = task
        }

        fun await(): String? = streaming?.await() ?: pending?.await()

        override fun close() {
            pending?.close()
            streaming?.close()
            latest.clear()
            pending = null
        }
    }

    companion object {
        private fun <T> CompletableFuture<T>.result(): T {
            BlockingExtraction.ensureActive()
            return try { get() } catch (failure: ExecutionException) {
                throw failure.cause ?: failure
            }
        }

        // The HTTP check uses only immutable request data. Both V8 runtimes
        // stay on their owning thread, even if the request fails immediately.
        fun <T> fetchWhileFinishing(
            worker: ExecutorService,
            fetch: () -> T,
            finish: () -> Unit,
        ): T {
            BlockingExtraction.ensureActive()
            return BlockingExtraction.fork(worker, fetch).use { request ->
                finish()
                request.await()
            }
        }

        fun <Page, T> load(
            worker: ExecutorService,
            fetchPage: () -> Page,
            cached: (Page) -> PublicPlayerCache.Prepared?,
            download: (Page) -> String,
            loadLocal: (checkTransfer: () -> Unit) -> Unit,
            preparation: Preparation? = null,
            source: AutoCloseable? = null,
            initialize: (Page, checkTransfer: () -> Unit) -> T,
        ): Pair<T, GuestPlayerSetup> {
            BlockingExtraction.ensureActive()
            // Publish the page and timestamp as soon as each is usable. The owner
            // can finish setup and request metadata without waiting for the parser.
            val pageReady = CompletableFuture<Page>()
            val fileReady = CompletableFuture<GuestPlayerSetup>()
            val transfer = BlockingExtraction.fork(worker) {
                val setup = try {
                    // The same worker opens, consumes and releases the transport,
                    // including if the owner cancels while a read is in flight.
                    source.use {
                        val page = fetchPage()
                        BlockingExtraction.ensureActive()
                        pageReady.complete(page)
                        val hit = cached(page)
                        if (hit != null) {
                            GuestPlayerSetup(hit.timestamp, hit.code, prepared = true)
                        } else {
                            BlockingExtraction.ensureActive()
                            val code = download(page)
                            GuestPlayerSetup(GuestWebContext.signatureTimestamp(code), code, prepared = false)
                        }
                    }
                } catch (failure: Throwable) {
                    pageReady.completeExceptionally(failure)
                    fileReady.completeExceptionally(failure)
                    throw failure
                }
                if (!setup.prepared) preparation?.complete(setup.source)
                fileReady.complete(setup)
                BlockingExtraction.ensureActive()
                if (setup.prepared) null else preparation?.parseIfNeeded(setup.source)
            }

            fun checkTransfer() {
                BlockingExtraction.ensureActive()
                if (fileReady.isCompletedExceptionally) fileReady.result()
            }
            try {
                loadLocal(::checkTransfer)
                val page = pageReady.result()
                checkTransfer()
                val result = initialize(page, ::checkTransfer) to fileReady.result()
                if (preparation == null) transfer.close() else preparation.takeOwnership(transfer)
                return result
            } catch (failure: Throwable) {
                transfer.close()
                throw failure
            }
        }
    }
}

/**
 * Only charge packaged DOM work here. Network waits, remote scripts and validation
 * have their own deadlines. CPU time includes the whole process, so the other
 * playback worker cannot earn back time by competing with the browser.
 */
internal class GuestBrowserBudget(
    private val limitMs: Long,
    private val wallClock: () -> Long,
    private val processCpu: () -> Long,
) {
    var remainingMs = limitMs
        private set
    private var unscheduledMs = 0L

    fun local(action: () -> Unit) {
        val wall = wallClock()
        val cpu = processCpu()
        action()
        val used = processCpu() - cpu
        val elapsed = wallClock() - wall
        remainingMs -= elapsed
        if (used >= 0) unscheduledMs += (elapsed - used).coerceAtLeast(0)
    }

    // Leave ordinary lookups and expired deadlines alone. If Android starved the
    // process during local setup, restore at most a quarter of the original budget,
    // and only enough to leave half of it for the final step.
    val finalMs: Long
        get() = when {
            remainingMs <= 0 -> 0
            remainingMs >= limitMs / 2 -> remainingMs
            else -> minOf(limitMs / 2, remainingMs + minOf(unscheduledMs, limitMs / 4))
        }
}
