package com.maxrave.media3.di

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.maxrave.common.streamFailureReason

/** A failed full extraction has already tried alternatives. Media-byte/network errors keep Media3's policy. */
@UnstableApi
internal class StreamResolutionLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (loadErrorInfo.exception.streamFailureReason() != null) C.TIME_UNSET
        else super.getRetryDelayMsFor(loadErrorInfo)
}
