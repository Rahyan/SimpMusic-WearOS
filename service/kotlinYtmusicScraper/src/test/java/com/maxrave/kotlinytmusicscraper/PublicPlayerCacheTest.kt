package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.PublicPlayerCache
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PublicPlayerCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val url = "https://www.youtube.com/s/player/fixture/player_ias.vflset/en_US/base.js"
    private var time = 10_000_000_000L
    private fun cache(runtime: String = "fixture-runtime") = PublicPlayerCache(folder.root, runtime) { time }

    @Test fun pendingWritesStayPrivateUntilTheDecoderCheckPasses() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            cache().put(url, 20_795, "verified")
            val result = cache().stageWhileChecking(worker, url, 20_795, "new") {
                assertEquals("verified", cache().get(url)?.code)
                "ready"
            }
            assertEquals("ready", result)
            assertEquals("new", cache().get(url)?.code)
            assertEquals(1, folder.root.listFiles()!!.size)
        } finally { worker.shutdownNow() }
    }

    @Test fun failedCheckPreservesThePreviousProgramAndRemovesTemporaryFiles() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            cache().put(url, 20_795, "verified")
            val failure = IOException("fixture")
            val actual = assertThrows(IOException::class.java) {
                cache().stageWhileChecking(worker, url, 20_795, "unverified") { throw failure }
            }
            assertSame(failure, actual)
            worker.submit {}.get(2, TimeUnit.SECONDS)
            assertEquals("verified", cache().get(url)?.code)
            assertEquals(1, folder.root.listFiles()!!.size)
            cache().put(url, 20_795, "discarded") {
                assertEquals("verified", cache().get(url)?.code)
                false
            }
            assertEquals(1, folder.root.listFiles()!!.size)
            assertEquals("verified", cache().get(url)?.code)
        } finally { worker.shutdownNow() }
    }

    @Test fun unavailableCacheCannotPreventPlayback() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            val full = PublicPlayerCache(folder.newFile(), "runtime")
            assertEquals("valid", full.stageWhileChecking(worker, url, 20_795, "new") { "valid" })
            worker.shutdownNow()
            assertEquals("valid", cache().stageWhileChecking(worker, url, 20_795, "new") { "valid" })
            assertNull(cache().get(url))
        } finally { worker.shutdownNow() }
    }

    @Test fun preparedSourceSurvivesRecreationWithoutAnyGuestIdentity() {
        cache().put(url, 20_795, "public decoder")
        assertEquals(PublicPlayerCache.Prepared(20_795, "public decoder"), cache().get(url))
    }
    @Test fun exactPlayerUrlAndSolverRuntimeAreRequired() {
        cache().put(url, 20_795, "public decoder")
        assertNull(cache("updated-solver").get(url))
        assertNull(cache().get(url.replace("fixture", "other")))
    }
    @Test fun expiredOrFutureDatedEntriesAreNotExecuted() {
        cache().put(url, 20_795, "public decoder")
        time--
        assertNull(cache().get(url))
        time += 8 * 24 * 60 * 60_000L
        assertNull(cache().get(url))
    }
    @Test fun corruptOrInterruptedPayloadIsACacheMiss() {
        cache().put(url, 20_795, "public decoder")
        val entry = folder.root.listFiles()!!.single()
        val bytes = entry.readBytes(); bytes[bytes.lastIndex] = 0
        entry.writeBytes(bytes)
        assertNull(cache().get(url))
        entry.writeBytes(byteArrayOf(0, 0, 0, 100, 1))
        assertNull(cache().get(url))
    }
    @Test fun writesAreBoundedAndKeepOnlyTwoPublicRevisions() {
        repeat(4) { index ->
            time++
            cache().put(url.replace("fixture", "revision$index"), 20_795, "public decoder $index")
        }
        assertEquals(2, folder.root.listFiles()!!.size)
        assertNull(cache().get(url.replace("fixture", "revision0")))
        assertNotNull(cache().get(url.replace("fixture", "revision3")))
        assertThrows(IllegalArgumentException::class.java) { cache().put(url, 20_795, "x".repeat(8_000_001)) }
        assertEquals(2, folder.root.listFiles()!!.size)
    }
    @Test fun arbitraryOriginsAndPathsCannotBecomeExecutableCacheEntries() {
        for (value in listOf("http://www.youtube.com/s/player/base.js", "https://unrelated.example/s/player/base.js",
            "https://www.youtube.com/s/player/base.js?token=fixture", "https://www.youtube.com/elsewhere/base.js")) {
            assertThrows(IllegalArgumentException::class.java) { cache().put(value, 20_795, "public decoder") }
        }
        assertEquals(0, folder.root.listFiles()!!.size)
    }
}
