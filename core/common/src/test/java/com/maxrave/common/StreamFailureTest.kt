package com.maxrave.common

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StreamFailureTest {
    @Test fun accessReasonSurvivesWrappedPlayerErrors() {
        val denied = StreamResolutionException(StreamFailureReason.SIGN_IN_REQUIRED)
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED,
            IOException("Source error", IOException("Load failed", denied)).streamFailureReason())
    }

    @Test fun ordinaryNetworkErrorsDoNotBecomeAccessRestrictions() {
        assertNull(IOException("Response code: 403").streamFailureReason())
        assertNull(java.net.SocketTimeoutException("read timed out").streamFailureReason())
    }

    @Test fun malformedCauseChainsCannotHangErrorHandling() {
        val cycle = object : IOException() { override val cause: Throwable get() = this }
        assertNull(cycle.streamFailureReason())
    }

    @Test fun oldAndUnknownFailureFieldsAreIgnored() {
        val state = JSONObject().put("generatedAt", 100)
        val data = JSONObject().put("playback", state)
        assertNull(decodeWatchPlayback(data)!!.failure)
        state.put("failure", "untrusted upstream message")
        assertNull(decodeWatchPlayback(data)!!.failure)
        state.put("failure", "SIGN_IN_REQUIRED")
        assertEquals(StreamFailureReason.SIGN_IN_REQUIRED, decodeWatchPlayback(data)!!.failure)
        assertFalse(decodeWatchPlayback(data)!!.failure!!.message.contains("untrusted"))
    }
}
