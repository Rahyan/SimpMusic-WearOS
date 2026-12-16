package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.utils.GuestWebContext
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class GuestWebContextTest {
    private fun page(player: String = "/s/player/12345678/player_ias.vflset/en_US/base.js") =
        """<script>ytcfg.set({"VISITOR_DATA":"guest-fixture","INNERTUBE_CONTEXT_CLIENT_VERSION":"1.fixture","PLAYER_JS_URL":"$player"});</script>"""
    @Test fun readsTheVisitorVersionAndExactPlayerFromOneGuestPage() {
        val context = GuestWebContext.parse(page())
        assertEquals("guest-fixture", context.visitor)
        assertEquals("1.fixture", context.clientVersion)
        assertEquals("https://www.youtube.com/s/player/12345678/player_ias.vflset/en_US/base.js", context.playerUrl)
    }
    @Test fun acceptsEscapedSlashesAndTheMusicPlayerField() {
        assertTrue(GuestWebContext.parse(page().replace("PLAYER_JS_URL", "jsUrl").replace("/", "\\/")).playerUrl.endsWith("base.js"))
    }
    @Test fun rejectsConsentOrIncompletePagesInsteadOfInventingAContext() {
        assertThrows(IOException::class.java) { GuestWebContext.parse("<html>Consent</html>") }
    }
    @Test fun playerScriptsCannotPointToAnotherOrigin() {
        for (address in listOf("https://unrelated.example/base.js", "//unrelated.example/base.js", "https://www.youtube.com.evil.example/s/player/base.js"))
            assertThrows(IOException::class.java) { GuestWebContext.parse(page(address)) }
    }
    @Test fun supportsCurrentTimestampVariantsAndDoesNotTruncateThem() {
        assertEquals(20795, GuestWebContext.signatureTimestamp("signatureTimestamp:20795}"))
        assertEquals(20795001, GuestWebContext.signatureTimestamp("sts:20795001}"))
        assertThrows(IOException::class.java) { GuestWebContext.signatureTimestamp("signatureTimestamp:123456789") }
    }
}
