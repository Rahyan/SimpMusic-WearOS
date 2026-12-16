package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.decodeSignatureCipherUrl
import io.ktor.http.URLBuilder
import io.ktor.http.encodeURLParameter
import org.junit.Assert.*
import org.junit.Test

class SignatureCipherTest {
    @Test fun aSignatureWithoutAThrottlingChallengeStillProducesAPlayableUrl() {
        val source = "https://audio.example/videoplayback?itag=140&lmt=unchanged"
        val url = decodeSignatureCipherUrl("url=${source.encodeURLParameter()}&s=encrypted&sp=sig",
            { assertEquals("encrypted", it); "decoded+/=" }, { error("There is no n challenge") })
        val parameters = URLBuilder(url).parameters
        assertEquals("decoded+/=", parameters["sig"])
        assertEquals("unchanged", parameters["lmt"])
        assertNull(parameters["n"])
    }
    @Test fun decodingTouchesOnlyTheSignatureAndThrottlingFields() {
        val source = "https://audio.example/videoplayback?itag=251&n=challenge&lsig=keep%2Bthis"
        val url = decodeSignatureCipherUrl("url=${source.encodeURLParameter()}&s=encrypted",
            { "signature-result" }, { assertEquals("challenge", it); "throttling-result" })
        val parameters = URLBuilder(url).parameters
        assertEquals("signature-result", parameters["signature"])
        assertEquals("throttling-result", parameters["n"])
        assertEquals("keep+this", parameters["lsig"])
    }
}
