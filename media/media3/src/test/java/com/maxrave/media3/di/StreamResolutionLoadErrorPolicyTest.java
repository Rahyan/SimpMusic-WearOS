package com.maxrave.media3.di;

import androidx.media3.common.C;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo;
import com.maxrave.common.StreamFailureReason;
import com.maxrave.common.StreamResolutionException;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class StreamResolutionLoadErrorPolicyTest {
    // These policy branches inspect only exception/errorCount, not event or media metadata.
    @Test public void exhaustedExtractionDoesNotRepeatAsAMediaLoad() {
        IOException failure = new IOException("Source error",
            new StreamResolutionException(StreamFailureReason.SIGN_IN_REQUIRED, null));
        assertEquals(C.TIME_UNSET, new StreamResolutionLoadErrorPolicy()
            .getRetryDelayMsFor(new LoadErrorInfo(null, null, failure, 1)));
    }

    @Test public void ordinaryNetworkRecoveryUsesTheExistingPolicy() {
        LoadErrorInfo info = new LoadErrorInfo(null, null, new IOException("Connection reset"), 2);
        assertEquals(new DefaultLoadErrorHandlingPolicy().getRetryDelayMsFor(info),
            new StreamResolutionLoadErrorPolicy().getRetryDelayMsFor(info));
    }
}
