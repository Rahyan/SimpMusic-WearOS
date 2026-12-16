package com.maxrave.kotlinytmusicscraper.utils

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import java.io.InterruptedIOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Cancellation closes this extraction's HTTP call and native work, never another track's request. */
internal object BlockingExtraction {
    private val executor = ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8),
        { task -> Thread(task, "youtube-extraction").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    private val current = ThreadLocal<Session>()
    private class Session {
        val cancelled = AtomicBoolean(false)
        val call = AtomicReference<Call?>()
        private val callbacks = mutableSetOf<() -> Unit>()
        fun cancel() {
            val pending = synchronized(callbacks) {
                if (!cancelled.compareAndSet(false, true)) return
                callbacks.toList().also { callbacks.clear() }
            }
            call.get()?.cancel()
            pending.forEach { runCatching(it) }
        }
        fun onCancel(callback: () -> Unit): AutoCloseable {
            val cancelledBeforeRegistration = synchronized(callbacks) {
                if (cancelled.get()) true else { callbacks.add(callback); false }
            }
            if (cancelledBeforeRegistration) callback()
            return AutoCloseable { synchronized(callbacks) { callbacks.remove(callback) } }
        }
    }
    /** Register before running native code and unregister before releasing its runtime. */
    fun onCancel(callback: () -> Unit): AutoCloseable =
        current.get()?.onCancel(callback) ?: AutoCloseable { }
    fun ensureActive() {
        if (current.get()?.cancelled?.get() == true || Thread.currentThread().isInterrupted)
            throw InterruptedIOException("Extraction cancelled")
    }
    fun <T> request(call: Call, block: () -> T): T {
        val session = current.get() ?: return block()
        session.call.set(call)
        try {
            if (session.cancelled.get()) { call.cancel(); throw InterruptedIOException("Extraction cancelled") }
            return block()
        } finally { session.call.compareAndSet(call, null) }
    }
    private data class Outcome<T>(val value: T)

    internal class Pending<T>(private val future: java.util.concurrent.Future<T>, private val cancelWork: () -> Unit,
        private val parent: AutoCloseable) : AutoCloseable {
        /** Surface a finished child's failure before beginning another expensive phase. */
        fun checkFailure() {
            ensureActive()
            if (future.isDone) await()
        }
        fun await(): T = try {
            ensureActive()
            try { future.get() } catch (failure: java.util.concurrent.ExecutionException) { throw (failure.cause ?: failure) }
        } finally { parent.close() }
        override fun close() { cancelWork(); parent.close() }
    }

    /** Independent native work with the same cancellation lifetime as its parent lookup. */
    fun <T> fork(worker: java.util.concurrent.ExecutorService, block: () -> T): Pending<T> {
        val child = Session()
        val task = java.util.concurrent.FutureTask<T> {
            current.set(child)
            try { ensureActive(); block() } finally { current.remove() }
        }
        fun cancel() {
            child.cancel(); task.cancel(true)
            (worker as? ThreadPoolExecutor)?.remove(task)
        }
        val parent = onCancel(::cancel)
        try {
            worker.execute(task)
            if (child.cancelled.get()) (worker as? ThreadPoolExecutor)?.remove(task)
        } catch (failure: RejectedExecutionException) {
            cancel(); parent.close()
            throw java.io.IOException("Extraction worker is busy", failure)
        }
        return Pending(task, ::cancel, parent)
    }
    suspend fun <T> run(timeoutMs: Long = 20_000, block: () -> T): T = (withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Outcome<T>> { continuation ->
            val session = Session()
            val submitted = AtomicReference<java.util.concurrent.Future<*>?>()
            fun cancelSubmitted() {
                session.cancel()
                submitted.get()?.let { future ->
                    future.cancel(true)
                    if (future is Runnable) executor.remove(future)
                }
            }
            continuation.invokeOnCancellation { cancelSubmitted() }
            val future = try { executor.submit {
                current.set(session)
                try {
                    if (session.cancelled.get()) return@submit
                    val result = block()
                    if (continuation.isActive) continuation.resume(Outcome(result))
                } catch (failure: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                } finally { current.remove() }
            } } catch (_: RejectedExecutionException) {
                continuation.resumeWithException(java.io.IOException("Extraction workers are busy; try another provider"))
                return@suspendCancellableCoroutine
            }
            submitted.set(future)
            if (session.cancelled.get()) cancelSubmitted()
        }
    } ?: throw java.net.SocketTimeoutException("Extraction deadline exceeded")).value
}
