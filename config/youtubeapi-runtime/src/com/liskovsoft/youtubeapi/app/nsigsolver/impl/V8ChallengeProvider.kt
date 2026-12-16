package com.liskovsoft.youtubeapi.app.nsigsolver.impl

import com.eclipsesource.v8.V8
import com.eclipsesource.v8.V8ScriptExecutionException
import com.liskovsoft.googlecommon.common.js.BoundedV8Execution
import com.liskovsoft.youtubeapi.app.nsigsolver.common.loadScript
import com.liskovsoft.youtubeapi.app.nsigsolver.provider.JsChallengeProviderError
import com.liskovsoft.youtubeapi.app.nsigsolver.runtime.JsRuntimeChalBaseJCP
import com.liskovsoft.youtubeapi.app.nsigsolver.runtime.Script
import com.liskovsoft.youtubeapi.app.nsigsolver.runtime.ScriptSource
import com.liskovsoft.youtubeapi.app.nsigsolver.runtime.ScriptType
import com.liskovsoft.youtubeapi.app.nsigsolver.runtime.ScriptVariant

internal object V8ChallengeProvider: JsRuntimeChalBaseJCP() {
    private val tag = V8ChallengeProvider::class.simpleName
    private val v8NpmLibFilename = listOf("${libPrefix}polyfill.js", "${libPrefix}meriyah.bundle.min.js", "${libPrefix}astring.bundle.min.js")
    private var v8Runtime: V8? = null
    private val idleExecutor = java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "youtube-js-idle").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private var idleClose: java.util.concurrent.ScheduledFuture<*>? = null
    private var idleGeneration = 0L

    override fun iterScriptSources(): Sequence<Pair<ScriptSource, (ScriptType) -> Script?>> = sequence {
        for ((source, func) in super.iterScriptSources()) {
            if (source == ScriptSource.WEB || source == ScriptSource.BUILTIN)
                yield(Pair(ScriptSource.BUILTIN, ::v8NpmSource))
            yield(Pair(source, func))
        }
    }

    private fun v8NpmSource(scriptType: ScriptType): Script? {
        if (scriptType != ScriptType.LIB)
            return null
        // V8-specific lib scripts that uses Deno NPM imports
        val code = loadScript(v8NpmLibFilename, "Failed to read v8 challenge solver lib script")
        return Script(scriptType, ScriptVariant.V8_NPM, ScriptSource.BUILTIN, scriptVersion, code)
    }

    @Synchronized override fun runJsRuntime(stdin: String): String {
        try {
            warmup()
            return runV8(stdin)
        } finally { scheduleIdleClose() }
    }

    private fun runV8(stdin: String): String {
        val runtime = v8Runtime ?: throw JsChallengeProviderError("V8 runtime not initialized yet")

        synchronized(runtime) {
            var deadline: BoundedV8Execution? = null
            var acquired = false
            try {
                runtime.locker?.acquire()
                acquired = true
                deadline = BoundedV8Execution(runtime, 5_000)
                return runtime.executeStringScript(stdin) ?: throw JsChallengeProviderError("V8 runtime error: empty response")
            } catch (e: V8ScriptExecutionException) {
                throw JsChallengeProviderError("V8 runtime error", e)
            } finally {
                deadline?.close()
                if (acquired) {
                    if (deadline?.isExpired == true) {
                        v8Runtime = null
                        runtime.release(false)
                    } else runtime.locker?.release()
                }
            }
        }
    }

    @Synchronized fun warmup() {
        if (v8Runtime == null) {
            v8Runtime = V8.createV8Runtime()
            try { runV8(constructCommonStdin()) }
            catch (failure: Throwable) { shutdown(); throw failure }
        }
        scheduleIdleClose()
    }

    @Synchronized fun shutdown() {
        idleGeneration++
        idleClose?.cancel(false)
        idleClose = null
        v8Runtime?.let { runtime -> runtime.locker?.acquire(); runtime.release(false) }
        v8Runtime = null
    }

    private fun scheduleIdleClose() {
        idleClose?.cancel(false)
        val generation = ++idleGeneration
        if (v8Runtime == null) { idleClose = null; return }
        idleClose = idleExecutor.schedule({
            synchronized(this) { if (generation == idleGeneration) shutdown() }
        }, 2, java.util.concurrent.TimeUnit.MINUTES)
    }
}
