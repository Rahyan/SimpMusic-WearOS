package com.maxrave.kotlinytmusicscraper

import com.maxrave.common.StreamFailureReason
import com.maxrave.common.StreamResolutionException
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.utils.GuestPlayerClient
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo

class GuestPlayerClientTest {
    private class Network : Downloader() {
        val requests = CopyOnWriteArrayList<Request>()
        var status = "OK"
        var reason = ""
        var wrongVideo = false
        var onVisitor: () -> Unit = {}
        var beforeRead: (Request) -> Unit = {}
        override fun execute(request: Request): Response {
            requests += request
            beforeRead(request)
            val reply = if ("visitor_id" in request.url()) {
                onVisitor()
                """{"responseContext":{"visitorData":"guest-fixture"}}"""
            }
            else {
                val body = Json.parseToJsonElement(request.dataToSend()!!.toString(Charsets.UTF_8)).jsonObject
                val id = if (wrongVideo) "wrong" else body.getValue("videoId").jsonPrimitive.content
                """{"responseContext":{},"playabilityStatus":{"status":"$status","reason":"$reason"},"streamingData":{"expiresInSeconds":"60","adaptiveFormats":[{"itag":140,"url":"https://media.invalid/audio?signature=preserved","mimeType":"audio/mp4","bitrate":128000,"quality":"tiny","contentLength":"123456"}]},"videoDetails":{"videoId":"$id","channelId":"channel","lengthSeconds":"60","thumbnail":{"thumbnails":[]}}}"""
            }
            return Response(200, "OK", emptyMap(), reply, request.url())
        }
    }
    private val locale = YouTubeLocale("US", "en")
    private fun client(network: Network, now: () -> Long = { 0L }) = GuestPlayerClient(network, now) { format, _ -> format.url }

    @Test fun completeProfileUsesFreshGuestContextWithoutOptionalMetadata() = runBlocking {
        val network = Network()
        val result = client(network).player("recording", "nonce", locale, "wifi")
        assertEquals(2, network.requests.size)
        assertTrue(network.requests.first().url().contains("visitor_id"))
        val request = network.requests.last()
        assertTrue(request.url().startsWith("https://youtubei.googleapis.com/youtubei/v1/player?"))
        val body = Json.parseToJsonElement(request.dataToSend()!!.toString(Charsets.UTF_8)).jsonObject
        val profile = body.getValue("context").jsonObject.getValue("client").jsonObject
        assertEquals(InnertubeClientRequestInfo.ofVisionOsClient().clientInfo.clientVersion, profile["clientVersion"]!!.jsonPrimitive.content)
        assertEquals("WATCH", profile["clientScreen"]!!.jsonPrimitive.content)
        assertEquals("MOBILE", profile["platform"]!!.jsonPrimitive.content)
        assertEquals("guest-fixture", profile["visitorData"]!!.jsonPrimitive.content)
        assertEquals("US", profile["gl"]!!.jsonPrimitive.content)
        assertFalse(request.headers().keys.any { it.equals("Cookie", true) || it.equals("Authorization", true) })
        assertFalse(body.containsKey("playbackContext"))
        assertFalse(body.containsKey("serviceIntegrityDimensions"))
        assertEquals("https://media.invalid/audio?signature=preserved&cpn=nonce", result.streamingData!!.adaptiveFormats.single().url)
        assertEquals(123456L, result.streamingData!!.adaptiveFormats.single().contentLength)
    }

    @Test fun warmContextIsReusedAndRouteLocaleAndExpiryAreRespected() = runBlocking {
        var now = 0L
        val network = Network(); val client = client(network) { now }
        client.player("one", "a", locale, "wifi")
        client.player("two", "b", locale, "wifi")
        assertEquals(1, network.requests.count { "visitor_id" in it.url() })
        client.player("two", "b", locale, "bluetooth")
        client.player("two", "b", YouTubeLocale("CA", "en"), "bluetooth")
        now = 21 * 60_000
        client.player("two", "b", locale, "wifi")
        assertEquals(4, network.requests.count { "visitor_id" in it.url() })
    }

    @Test fun concurrentStartsShareTheGuestInitialization() = runBlocking {
        val network = Network(); val client = client(network)
        val first = async(Dispatchers.Default) { client.player("one", "a", locale, "wifi") }
        val second = async(Dispatchers.Default) { client.player("two", "b", locale, "wifi") }
        first.await(); second.await()
        assertEquals(1, network.requests.count { "visitor_id" in it.url() })
        assertEquals(2, network.requests.count { "/player?" in it.url() })
    }

    @Test fun challengeInvalidatesOnlyThisContextAndDoesNotLoop() = runBlocking {
        val network = Network(); val client = client(network)
        network.status = "LOGIN_REQUIRED"; network.reason = "Sign in to confirm you are not a bot"
        try { client.player("one", "a", locale, "wifi"); fail("Expected a refusal") }
        catch (failure: StreamResolutionException) { assertEquals(StreamFailureReason.YOUTUBE_REJECTED, failure.reason) }
        assertEquals(2, network.requests.size)
        network.status = "OK"; network.reason = ""
        client.player("one", "b", locale, "wifi")
        assertEquals(2, network.requests.count { "visitor_id" in it.url() })
    }

    @Test fun responseForAnotherRecordingCannotReplaceTheRequestedTrack() = runBlocking {
        val network = Network().apply { wrongVideo = true }
        try { client(network).player("one", "a", locale, "wifi"); fail("Expected mismatch") }
        catch (_: java.io.IOException) { }
    }

    @Test fun changingContextCannotBlockOnOrRestoreAnOldInitialization() = runBlocking {
        val entered = java.util.concurrent.CountDownLatch(1); val release = java.util.concurrent.CountDownLatch(1)
        val network = Network().apply { onVisitor = { entered.countDown(); check(release.await(3, java.util.concurrent.TimeUnit.SECONDS)) } }
        val client = client(network)
        val first = async(Dispatchers.Default) { runCatching { client.player("one", "a", locale, "wifi") } }
        check(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
        try {
            val start = System.nanoTime()
            client.clear()
            assertTrue("Clearing cannot wait for network completion", (System.nanoTime() - start) / 1_000_000 < 500)
        } finally { release.countDown() }
        assertTrue(first.await().exceptionOrNull() is java.io.IOException)
        network.onVisitor = {}
        client.player("two", "b", locale, "wifi")
        assertEquals(2, network.requests.count { "visitor_id" in it.url() })
    }

    @Test fun anEarlyResetReplaysOnlyTheInterruptedReadWithIdenticalContext() = runBlocking {
        for (index in listOf(1, 2)) {
            val network = Network()
            network.beforeRead = {
                if (network.requests.size == index) {
                    if (index == 1) throw java.net.SocketException("Connection reset")
                    throw java.io.IOException("unexpected end of stream", java.io.EOFException())
                }
            }
            assertEquals("OK", client(network).player("one", "a", locale, "bt").playabilityStatus.status)
            assertEquals(3, network.requests.size)
            val first = network.requests[index - 1]
            val retry = network.requests[index]
            assertEquals(first.url(), retry.url())
            assertEquals(first.headers(), retry.headers())
            assertArrayEquals(first.dataToSend(), retry.dataToSend())
        }
    }

    @Test fun truncatedSuccessfulBodyCanRecover() = runBlocking {
        val network = Network()
        network.beforeRead = { if (network.requests.size == 1) readTruncatedReply(200) }
        val result = client(network).player("one", "a", locale, "bt")
        assertEquals("OK", result.playabilityStatus.status)
        assertEquals(3, network.requests.size)
    }

    @Test fun truncatedRefusalIsNeverReplayed() = runBlocking {
        val network = Network()
        network.beforeRead = { readTruncatedReply(403) }
        val result = runCatching { client(network).player("one", "a", locale, "bt") }
        assertTrue(result.exceptionOrNull() is java.net.ProtocolException)
        assertEquals(1, network.requests.size)
    }

    @Test fun noRetryForTimeoutTlsDnsRefusalOrStaleContext() = runBlocking {
        for (error in listOf(java.net.SocketTimeoutException(), javax.net.ssl.SSLException("tls"),
            java.net.UnknownHostException(), java.net.ConnectException(), java.io.InterruptedIOException(),
            java.net.ProtocolException("unexpected end of stream"),
            java.net.ProtocolException("HTTP 403").apply { initCause(java.io.EOFException()) }, java.io.IOException())) {
            val network = Network()
            network.beforeRead = { throw error }
            val failure = runCatching { client(network).player("one", "a", locale, "bt") }.exceptionOrNull()
            assertEquals(error.javaClass, failure?.javaClass)
            assertEquals(1, network.requests.size)
        }
        for (changeContext in listOf(false, true)) {
            val network = Network()
            var now = 0L
            val guest = client(network) { now }
            network.beforeRead = {
                if (changeContext) guest.clear() else now += 2501L
                throw java.io.EOFException()
            }
            assertTrue(runCatching { guest.player("one", "a", locale, "bt") }.exceptionOrNull() is java.io.EOFException)
            assertEquals(1, network.requests.size)
        }
    }

    @Test fun bothRequestsShareOneRecoveryAttempt() = runBlocking {
        val network = Network()
        network.beforeRead = { if (network.requests.size != 2) throw java.io.EOFException() }
        val failed = runCatching { client(network).player("one", "a", locale, "wifi") }
        assertTrue(failed.exceptionOrNull() is java.io.EOFException)
        assertEquals(3, network.requests.size)
    }
}
