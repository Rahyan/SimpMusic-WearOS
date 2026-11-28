package com.maxrave.common

import java.io.IOException

/** Only fixed, account-free messages cross the player/companion boundary. */
enum class StreamFailureReason(val watchMessage: String, val message: String) {
    SIGN_IN_REQUIRED("Sign in on phone", "YouTube is asking for sign-in. Sign in again or refresh your session, then retry."),
    UNAVAILABLE("Track unavailable", "YouTube cannot play this recording. Try another version of the track."),
    RESOLUTION_FAILED("Couldn't load track", "Couldn't load this track. Check your connection or try another version."),
}

/** Resolution already exhausted its providers; repeating the whole lookup is not a media-byte retry. */
class StreamResolutionException(val reason: StreamFailureReason, cause: Throwable? = null) : IOException(reason.message, cause)

fun Throwable.streamFailureReason(): StreamFailureReason? {
    var current: Throwable? = this
    repeat(16) {
        if (current is StreamResolutionException) return (current as StreamResolutionException).reason
        current = current?.cause ?: return null
    }
    return null
}

data class PlaybackFailure(val mediaId: String, val reason: StreamFailureReason)
