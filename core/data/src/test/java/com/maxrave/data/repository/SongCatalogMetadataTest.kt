package com.maxrave.data.repository

import android.content.Context
import android.content.pm.PackageManager
import com.maxrave.data.db.DatabaseDao
import com.maxrave.data.db.LocalDataSource
import com.maxrave.domain.utils.Resource
import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.Ytmusic
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class SongCatalogMetadataTest {
    private val videoId = "0123456789_"
    private fun row(id: String = videoId, title: String = "The Format") = """
        {"content":{"playlistPanelVideoRenderer":{
          "videoId":"$id","title":{"runs":[{"text":"$title"}]},
          "longBylineText":{"runs":[{"text":"AZ"}]},"lengthText":{"runs":[{"text":"3:04"}]},
          "selected":false,"thumbnail":{"thumbnails":[{"url":"https://fixture.invalid/cover","width":544,"height":544}]},
          "navigationEndpoint":{"watchEndpoint":{"videoId":"$id"}}
        }}}
    """.trimIndent()

    private fun runFixture(rows: List<String>, input: String = videoId, status: HttpStatusCode = HttpStatusCode.OK,
        cancel: Boolean = false): Resource<com.maxrave.domain.data.model.browse.album.Track> = runBlocking {
        val context = mock(Context::class.java)
        `when`(context.packageManager).thenReturn(mock(PackageManager::class.java))
        val youtube = YouTube(context)
        val ytmusic = YouTube::class.java.getDeclaredField("ytMusic").apply { isAccessible = true }.get(youtube) as Ytmusic
        var requests = 0
        val engine = MockEngine { request ->
            requests++
            if (cancel) throw CancellationException("fixture cancellation")
            assertEquals("/youtubei/v1/music/get_queue", request.url.encodedPath)
            val body = Json.parseToJsonElement((request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()).toString()
            assertTrue(body.contains(videoId))
            respond("""{"queueDatas":[${rows.joinToString()}]}""", status, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val client = HttpClient(engine) {
            expectSuccess = true
            defaultRequest { url("https://fixture.invalid/youtubei/v1/") }
            install(ContentNegotiation) { json(ytmusic.normalJson) }
        }
        try {
            Ytmusic::class.java.getDeclaredField("activeClient").apply { isAccessible = true }.set(ytmusic, client)
            val result = SongRepositoryImpl(LocalDataSource(mock(DatabaseDao::class.java)), youtube).getTrackMetadata(input).first()
            assertEquals(if (input == videoId) 1 else 0, requests)
            result
        } finally { client.close(); engine.close() }
    }

    @Test fun resolvesTheRequestedTrackWithoutStartingPlayback() {
        val result = runFixture(listOf(row()))
        assertTrue(result is Resource.Success)
        assertEquals(videoId, result.data?.videoId)
        assertEquals("The Format", result.data?.title)
        assertEquals(184, result.data?.durationSeconds)
        assertEquals(true, result.data?.isAvailable)
    }

    @Test fun aDifferentVideoOrDuplicateMatchingRowsCannotResolveTheRequest() {
        assertTrue(runFixture(listOf(row("abcdefghijk"))) is Resource.Error)
        assertTrue(runFixture(listOf(row(), row())) is Resource.Error)
    }

    @Test fun incompleteMetadataAndServerRejectionDoNotProduceATrack() {
        assertTrue(runFixture(listOf(row(title = ""))) is Resource.Error)
        assertTrue(runFixture(emptyList(), status = HttpStatusCode.Forbidden) is Resource.Error)
    }

    @Test fun malformedSharedIdNeverMakesANetworkRequest() {
        assertTrue(runFixture(emptyList(), input = "https://example.org") is Resource.Error)
    }

    @Test fun cancellationPropagatesInsteadOfBecomingAnUnavailableTrack() {
        assertThrows(CancellationException::class.java) { runFixture(emptyList(), cancel = true) }
    }
}
