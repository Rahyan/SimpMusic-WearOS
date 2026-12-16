package com.liskovsoft.googlecommon.common.js;

import com.eclipsesource.v8.V8;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Native JavaScript cannot be stopped by interrupting its waiting coroutine alone. */
public final class BoundedV8Execution implements AutoCloseable {
    private static final ScheduledThreadPoolExecutor DEADLINES = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "youtube-js-deadline");
        thread.setDaemon(true);
        return thread;
    });
    static { DEADLINES.setRemoveOnCancelPolicy(true); }

    private final Object lock = new Object();
    private final ScheduledFuture<?> deadline;
    private V8 runtime;
    private volatile boolean expired;

    public BoundedV8Execution(V8 runtime, long timeoutMs) {
        if (timeoutMs <= 0) throw new IllegalArgumentException("A JavaScript deadline is required");
        this.runtime = runtime;
        deadline = DEADLINES.schedule(this::cancel, timeoutMs, TimeUnit.MILLISECONDS);
    }

    public boolean isExpired() { return expired; }

    /** May be called by an extraction's cancellation handler on another thread. */
    public void cancel() {
        synchronized (lock) {
            if (runtime != null) {
                expired = true;
                // J2V8 exposes this operation without a thread-affinity check.
                runtime.terminateExecution();
            }
        }
    }

    /** Must close before releasing the native runtime, including all failure paths. */
    @Override public void close() {
        synchronized (lock) { runtime = null; }
        deadline.cancel(false);
    }
}
