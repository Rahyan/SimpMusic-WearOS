package com.maxrave.kotlinytmusicscraper.utils

import com.maxrave.common.StreamFailureReason
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException

internal fun playerAccessFailure(status: String): StreamFailureReason? = when (status) {
    "LOGIN_REQUIRED", "AGE_CHECK_REQUIRED" -> StreamFailureReason.SIGN_IN_REQUIRED
    "UNPLAYABLE" -> StreamFailureReason.UNAVAILABLE
    else -> null
}

internal fun extractionAccessFailure(error: Throwable): StreamFailureReason? {
    var current: Throwable? = error
    var result: StreamFailureReason? = null
    repeat(16) {
        val next = when (val failure = current) {
            is AgeRestrictedContentException, is SignInConfirmNotBotException -> StreamFailureReason.SIGN_IN_REQUIRED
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
    if (current == StreamFailureReason.SIGN_IN_REQUIRED || next == StreamFailureReason.SIGN_IN_REQUIRED)
        StreamFailureReason.SIGN_IN_REQUIRED else next ?: current
