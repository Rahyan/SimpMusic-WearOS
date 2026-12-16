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

    @Test fun botChallengeHasItsOwnReasonAndSurvivesUnrelatedFallbackFailures() {
        assertEquals(StreamFailureReason.YOUTUBE_REJECTED,
            playerAccessFailure("LOGIN_REQUIRED", "Sign in to confirm you're not a bot"))
        assertEquals(StreamFailureReason.YOUTUBE_REJECTED,
            preferredAccessFailure(StreamFailureReason.YOUTUBE_REJECTED, StreamFailureReason.UNAVAILABLE))
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED,
            playerAccessFailure("AGE_CHECK_REQUIRED", "Confirm your age"))
        assertEquals(StreamFailureReason.UNAVAILABLE, playerAccessFailure("UNPLAYABLE", "Robot recording unavailable"))
    }

    @Test fun newPipeSignInFailureSurvivesWrapping() {
        assertEquals(StreamFailureReason.YOUTUBE_REJECTED,
            extractionAccessFailure(IOException("extraction failed", SignInConfirmNotBotException("Please sign in"))))
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED,
            extractionAccessFailure(ContentNotAvailableException("Got error: Please sign in")))
    }

    @Test fun networkMessagesDoNotImplySignIn() {
        assertNull(extractionAccessFailure(IOException("proxy says sign in")))
        assertEquals(StreamFailureReason.UNAVAILABLE, extractionAccessFailure(ContentNotAvailableException("Removed")))
    }

    @Test fun anUnfinishedViableFallbackDoesNotEstablishAYouTubeRestriction() {
        assertEquals(StreamFailureReason.RESOLUTION_FAILED,
            exhaustedPlayerFailure(StreamFailureReason.YOUTUBE_REJECTED, alternativeFailed = true))
        assertEquals(StreamFailureReason.RESOLUTION_FAILED,
            exhaustedPlayerFailure(StreamFailureReason.SIGN_IN_REQUIRED, alternativeFailed = true))
        assertEquals(StreamFailureReason.YOUTUBE_REJECTED,
            exhaustedPlayerFailure(StreamFailureReason.YOUTUBE_REJECTED, alternativeFailed = false))
        assertEquals(StreamFailureReason.UNAVAILABLE,
            exhaustedPlayerFailure(StreamFailureReason.UNAVAILABLE, alternativeFailed = false))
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
