package com.maxrave.kotlinytmusicscraper

import android.os.PowerManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.eclipsesource.v8.V8
import com.liskovsoft.googlecommon.common.js.BoundedV8Execution
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Measures public player preprocessing separately from page downloads and attestation. No audio. */
class StandaloneDecoderTest {
    @Test fun publicPlayerCpuCostOnTheOwnedWatch() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("standaloneDecoderProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.maxrave.kotlinytmusicscraper.test")
        check(android.os.Build.MODEL == "SM-R890" && arguments.getString("expectedModel") == "SM-R890")
        val wake = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SimpMusic:isolatedDecoderProbe")
        val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
        val record = JSONObject()
        val activity = openPlaybackProbe()
        wake.acquire(240_000)
        try {
            val path = "/s/player/b6fad11a/player_ias_tcl.vflset/en_US/base.js"
            val code = client.newCall(Request.Builder().url("https://www.youtube.com$path").build()).execute().use {
                check(it.isSuccessful)
                checkNotNull(it.body).string().also { text -> require(text.length <= 5_000_000) }
            }
            record.put("publicPlayerPath", path).put("playerChars", code.length)
            val samples = JSONArray()
            record.put("samples", samples)
            var reference: String? = null
            for (mode in listOf("baseline", "shipping", "shipping", "baseline")) {
                val sample = JSONObject().put("mode", mode); samples.put(sample)
                val vm = V8.createV8Runtime()
                val guard = BoundedV8Execution(vm, 32_000)
                val stages = JSONArray()
                val began = SystemClock.uptimeMillis()
                val cpuBegan = android.os.Debug.threadCpuTimeNanos()
                try {
                    vm.registerJavaMethod(com.eclipsesource.v8.JavaCallback { _, values ->
                        stages.put(JSONObject().put("stage", values.getString(0)).put("ms", SystemClock.uptimeMillis() - began))
                        null
                    }, "__trace")
                    fun asset(name: String) = context.assets.open("standalone-player/$name").bufferedReader().use { it.readText() }
                    vm.executeVoidScript(asset("solver-polyfill.js"))
                    vm.executeVoidScript(asset("solver-lib.js"))
                    fun variant(name: String) = if (mode == "shipping") asset(name)
                        else InstrumentationRegistry.getInstrumentation().context.assets
                            .open("standalone-baseline/$name").bufferedReader().use { it.readText() }
                    vm.executeVoidScript(variant("solver-host.js"))
                    var core = variant("solver-core.js")
                    val original = "let r=(0,k.parse)(e),n=H(r),o=W(n);"
                    check(core.contains(original))
                    if (mode == "shipping") {
                        core = core.replace("tree = (0,k.parse)(source", "__trace('parse');tree = (0,k.parse)(source")
                            .replace("const nodes = H(tree);", "__trace('find_body');const nodes = H(tree);")
                            .replace("const result = W(nodes);", "__trace('find_functions');const result = W(nodes);__trace('emit');")
                    }
                    // Profiling copy only: keep the shipping, licensed asset unchanged.
                    vm.executeVoidScript(core.replace(original,
                        "__trace('parse');let r=(0,k.parse)(e);__trace('find_body');let n=H(r);__trace('find_functions');let o=W(n);__trace('emit');")
                        .replace("return Function(\"_result\",e)(r),r", "__trace('execute');return Function(\"_result\",e)(r),r"))
                    val input = JSONObject().put("type", "player").put("output_preprocessed", true)
                        .put("requests", JSONArray().put(JSONObject().put("type", "n").put("challenges", JSONArray().put("fixture"))))
                    vm.add("__input", input.toString())
                    vm.add("__player", code)
                    val start = SystemClock.uptimeMillis()
                    val result = JSONObject(vm.executeStringScript("(function(){var input=JSON.parse(__input);input.player=__player;__player=null;var output=jsc.default(input);return JSON.stringify({type:output.type,preparedChars:output.preprocessed_player.length,responses:output.responses});})()"))
                    sample.put("solverMs", SystemClock.uptimeMillis() - start).put("pssKb", android.os.Debug.getPss())
                        .put("preparedChars", result.getInt("preparedChars")).put("responses", result.getJSONArray("responses"))
                    assertEquals("result", result.getString("type"))
                    assertEquals("result", result.getJSONArray("responses").getJSONObject(0).getString("type"))
                    // Formatting and byte counts may differ. Compare actual results, including the fixture key.
                    check(result.getJSONArray("responses").getJSONObject(0).getJSONObject("data").getString("fixture").isNotBlank())
                    val output = result.getJSONArray("responses").toString()
                    if (reference == null) reference = output else assertEquals(reference, output)
                    // Synthetic input measures CPU only, never evidence of a usable media URL.
                } finally {
                    sample.put("stages", stages).put("executionTimedOut", guard.isExpired)
                        .put("totalCpuMs", (android.os.Debug.threadCpuTimeNanos() - cpuBegan) / 1_000_000)
                        .put("totalWallMs", SystemClock.uptimeMillis() - began)
                    guard.close(); vm.release(false)
                }
            }
            record.put("outcome", "PUBLIC_PLAYER_CPU_BENCHMARK_COMPLETED")
        } finally {
            if (!record.has("outcome")) record.put("outcome", "FAILED")
            android.util.Log.i("StandaloneDecoderProbe", record.toString())
            client.connectionPool.evictAll()
            if (wake.isHeld) wake.release()
            closePlaybackProbe(activity)
        }
    }
}
