package com.maxrave.media3

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.StreamRepository
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Real Media3 data source, without YouTube, account data or audio output. */
@androidx.annotation.OptIn(UnstableApi::class)
class SlowResolutionBoundaryTest {
    @Test fun playbackAcceptsResolutionBeyondTheOldCallerDeadline(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("slowResolutionBoundary") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.maxrave.media3.test")
        check(Build.MODEL == "SM-R890" && args.getString("expectedModel") == Build.MODEL)
        val root = java.io.File(context.cacheDir, "slow-boundary-${System.nanoTime()}").apply { mkdirs() }
        val wake = context.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SimpMusic:isolatedSlowBoundary")
        val pcm = ByteBuffer.allocate(44 + 7 * 16_000 * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity()-8); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(16_000); putInt(32_000); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(capacity()-44)
        }.array()
        val running = AtomicBoolean(true)
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            while (running.get()) try { server.accept().use { socket ->
                socket.soTimeout = 5_000
                val input = socket.getInputStream().bufferedReader()
                input.readLine()
                val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
                val range = headers.firstOrNull { it.startsWith("Range:", true) }
                    ?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                val end = headers.firstOrNull { it.startsWith("Range:", true) }?.substringAfter('-')?.toIntOrNull()
                    ?.coerceAtMost(pcm.lastIndex) ?: pcm.lastIndex
                val size = end-range+1
                socket.getOutputStream().apply {
                    write(("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/wav\r\nContent-Length: $size\r\n"+
                        "Content-Range: bytes $range-$end/${pcm.size}\r\nConnection: close\r\n\r\n").toByteArray())
                    write(pcm, range, size); flush()
                }
            } } catch (_: java.io.IOException) { if (running.get()) throw IllegalStateException("Loopback fixture failed") }
        }.apply { isDaemon = true; start() }
        val url = "http://127.0.0.1:${server.localPort}/audio"
        val resolving = java.util.concurrent.CountDownLatch(1)
        val settings = Proxy.newProxyInstance(DataStoreManager::class.java.classLoader, arrayOf(DataStoreManager::class.java)) { _, method, _ ->
            if (method.name == "getJVMProxy") null else error("Unexpected settings call: ${method.name}")
        } as DataStoreManager
        val streams = Proxy.newProxyInstance(StreamRepository::class.java.classLoader, arrayOf(StreamRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "getStream" -> flow<String?> { resolving.countDown(); delay(65_000); emit(url) }
                "getNewFormat" -> flowOf<com.maxrave.domain.data.entities.NewFormatEntity?>(null)
                else -> error("Unexpected stream call: ${method.name}")
            }
        } as StreamRepository
        val database = StandaloneDatabaseProvider(context)
        val downloads = SimpleCache(java.io.File(root, "downloads"), NoOpCacheEvictor(), database)
        val playback = SimpleCache(java.io.File(root, "playback"), NoOpCacheEvictor(), database)
        val client = OkHttpClient()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val record = JSONObject().put("scope", "65-second injected stream resolution, real Media3 source, silent loopback WAV")
        wake.acquire(4 * 60_000L)
        try {
            val factoryMethod = Class.forName("com.maxrave.media3.di.Media3ServiceModuleKt").declaredMethods
                .single { it.name == "provideResolvingDataSourceFactory" }.apply { isAccessible = true }
            val cached = CacheDataSource.Factory().setCache(playback).setUpstreamDataSourceFactory(OkHttpDataSource.Factory(client))
            val factory = factoryMethod.invoke(null, context, cached, client, downloads, playback, settings, streams, scope) as DataSource.Factory
            if (args.getString("cancellationOnly") == "true") {
                val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
                val returned = AtomicBoolean()
                val worker = Thread {
                    val source = factory.createDataSource()
                    try { source.open(DataSpec.Builder().setUri(Uri.parse("fixtureAA02")).setKey("fixtureAA02").build()); returned.set(true) }
                    catch (error: Throwable) { failure.set(error) }
                    finally { source.close() }
                }.apply { start() }
                assertTrue(resolving.await(5, java.util.concurrent.TimeUnit.SECONDS))
                val cancelled = SystemClock.elapsedRealtime()
                worker.interrupt(); worker.join(3_000)
                assertFalse("Cancelling the loader must interrupt the blocked source lookup", worker.isAlive)
                assertFalse(returned.get()); assertNotNull(failure.get())
                record.put("scope", "Interrupt a real Media3 source while its fake repository is resolving")
                    .put("cancelMs", SystemClock.elapsedRealtime()-cancelled).put("failureType", failure.get()!!.javaClass.simpleName)
                    .put("outcome", "BLOCKED_SOURCE_CANCELLATION_PASSED")
                return@runBlocking
            }
            val before = SystemClock.elapsedRealtime()
            withContext(Dispatchers.IO) {
                val source = factory.createDataSource()
                try {
                    source.open(DataSpec.Builder().setUri(Uri.parse("fixtureAA01")).setKey("fixtureAA01").build())
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) { val n = source.read(buffer, 0, buffer.size); if (n < 0) break; output.write(buffer, 0, n) }
                    assertArrayEquals(pcm, output.toByteArray())
                } finally { source.close() }
            }
            record.put("playbackSourceMs", SystemClock.elapsedRealtime()-before).put("playbackBytes", pcm.size)
            record.put("outcome", "SLOW_PLAYBACK_CALLER_BOUNDARY_PASSED")
        } finally {
            scope.cancel(); downloads.release(); playback.release(); database.close()
            running.set(false); server.close(); thread.join(2_000)
            client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
            if (wake.isHeld) wake.release()
            check(root.canonicalFile.parentFile == context.cacheDir.canonicalFile); root.deleteRecursively()
            if (!record.has("outcome")) record.put("outcome", "FAILED")
            android.util.Log.i("SlowBoundaryProbe", record.toString())
        }
    }
}
