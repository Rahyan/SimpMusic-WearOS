package com.maxrave.kotlinytmusicscraper.utils

import com.maxrave.common.StreamFailureReason
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException

internal fun playerAccessFailure(status: String, reason: String? = null): StreamFailureReason? = when {
    status == "LOGIN_REQUIRED" && reason?.contains("bot", ignoreCase = true) == true -> StreamFailureReason.YOUTUBE_REJECTED
    else -> when (status) {
        "LOGIN_REQUIRED", "AGE_CHECK_REQUIRED" -> StreamFailureReason.SIGN_IN_REQUIRED
        "UNPLAYABLE" -> StreamFailureReason.UNAVAILABLE
        else -> null
    }
}

internal fun extractionAccessFailure(error: Throwable): StreamFailureReason? {
    var current: Throwable? = error
    var result: StreamFailureReason? = null
    repeat(16) {
        val next = when (val failure = current) {
            is SignInConfirmNotBotException -> StreamFailureReason.YOUTUBE_REJECTED
            is com.maxrave.common.StreamResolutionException -> failure.reason
            is AgeRestrictedContentException -> StreamFailureReason.SIGN_IN_REQUIRED
            is ContentNotAvailableException -> if (failure.message?.contains("sign in", ignoreCase = true) == true)
                StreamFailureReason.SIGN_IN_REQUIRED else StreamFailureReason.UNAVAILABLE
            else -> null
        }
        result = preferredAccessFailure(result, next)
        current = current?.cause ?: return result
    }
    return result
}

/** A later provider can still succeed; retain this only for the final exhausted lookup. */
internal fun preferredAccessFailure(current: StreamFailureReason?, next: StreamFailureReason?): StreamFailureReason? =
    when {
        current == StreamFailureReason.YOUTUBE_REJECTED || next == StreamFailureReason.YOUTUBE_REJECTED -> StreamFailureReason.YOUTUBE_REJECTED
        current == StreamFailureReason.SIGN_IN_REQUIRED || next == StreamFailureReason.SIGN_IN_REQUIRED -> StreamFailureReason.SIGN_IN_REQUIRED
        else -> next ?: current
    }

/** A failed viable fallback leaves access uncertain, even if older clients were refused. */
internal fun exhaustedPlayerFailure(accessHint: StreamFailureReason?, alternativeFailed: Boolean): StreamFailureReason =
    if (alternativeFailed) StreamFailureReason.RESOLUTION_FAILED else accessHint ?: StreamFailureReason.RESOLUTION_FAILED
