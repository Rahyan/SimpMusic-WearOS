package com.maxrave.kotlinytmusicscraper

import com.maxrave.common.StreamFailureReason
import com.maxrave.kotlinytmusicscraper.utils.*
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException

class PlayerAccessFailureTest {
    @Test fun explicitPlayerRestrictionsHaveSafeReasons() {
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED, playerAccessFailure("LOGIN_REQUIRED"))
        assertEquals(StreamFailureReason.UNAVAILABLE, playerAccessFailure("UNPLAYABLE"))
        assertNull(playerAccessFailure("ERROR")) // A bad client request alone does not establish a track restriction.
        assertNull(playerAccessFailure("OK"))
    }

    @Test fun newPipeSignInFailureSurvivesWrapping() {
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED,
            extractionAccessFailure(IOException("extraction failed", SignInConfirmNotBotException("Please sign in"))))
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED,
            extractionAccessFailure(ContentNotAvailableException("Got error: Please sign in")))
    }

    @Test fun networkMessagesDoNotImplySignIn() {
        assertNull(extractionAccessFailure(IOException("proxy says sign in")))
        assertEquals(StreamFailureReason.UNAVAILABLE, extractionAccessFailure(ContentNotAvailableException("Removed")))
    }

    @Test fun signInReasonIsNotLostToLaterUnavailableClient() {
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED,
            preferredAccessFailure(StreamFailureReason.SIGN_IN_REQUIRED, StreamFailureReason.UNAVAILABLE))
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED,
            preferredAccessFailure(StreamFailureReason.UNAVAILABLE, StreamFailureReason.SIGN_IN_REQUIRED))
    }

    @Test fun anAlternativeDirectProviderCanStillRecover() = runBlocking {
        var restriction: StreamFailureReason? = null
        val result = firstPlayableProvider(
            listOf("newpipe" to { throw ContentNotAvailableException("Please sign in") }, "direct" to { "audio" }),
            isPlayable = { _, value -> value == "audio" },
            onFailure = { _, error -> restriction = preferredAccessFailure(restriction, extractionAccessFailure(error)) },
        )
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED, restriction)
        assertEquals("direct" to "audio", result)
    }
}
