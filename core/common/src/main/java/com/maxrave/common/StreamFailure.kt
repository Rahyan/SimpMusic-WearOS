package com.maxrave.common

import java.io.IOException

/** Only fixed, account-free messages cross the player/companion boundary. */
enum class StreamFailureReason(val watchMessage: String, val message: String) {
    YOUTUBE_REJECTED("YouTube refused playback", "YouTube temporarily refused playback. Wait a moment, then retry."),
    // An upstream access hint, not evidence that signing in will fix the recording.
    SIGN_IN_REQUIRED("Recording unavailable", "YouTube isn't serving this recording. Retry, or try another version of the track."),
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
