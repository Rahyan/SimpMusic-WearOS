package com.maxrave.kotlinytmusicscraper

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.eclipsesource.v8.V8
import com.liskovsoft.googlecommon.common.js.BoundedV8Execution
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Native CPU budget checks; no network, account access, media output or device configuration. */
class V8DeadlineTest {
    @Test fun cancellingAParallelDecoderStopsItsNativeLoop(): Unit = kotlinx.coroutines.runBlocking {
        allowed()
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        val started = java.util.concurrent.CountDownLatch(1)
        val stopped = java.util.concurrent.CountDownLatch(1)
        try {
            val task = launch(kotlinx.coroutines.Dispatchers.Default) {
                com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction.run(5_000) {
                    com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction.fork(worker) {
                        val vm = V8.createV8Runtime()
                        val guard = BoundedV8Execution(vm, 30_000)
                        val cancellation = com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction.onCancel(guard::cancel)
                        try { started.countDown(); vm.executeVoidScript("for (;;) {}") }
                        finally { cancellation.close(); guard.close(); vm.release(false); stopped.countDown() }
                    }.await()
                }
            }
            assertTrue(started.await(3, java.util.concurrent.TimeUnit.SECONDS))
            task.cancel(); task.join()
            assertTrue(stopped.await(3, java.util.concurrent.TimeUnit.SECONDS))
            val fresh = V8.createV8Runtime()
            try { assertEquals("available", fresh.executeStringScript("'available'")) }
            finally { fresh.release(false) }
        } finally { worker.shutdownNow() }
    }
    @Test fun guestConfigurationRemainsDataWithoutExecutingExpressions() {
        allowed()
        val page = com.maxrave.kotlinytmusicscraper.utils.GuestBrowserPage.parse(
            """ytcfg.set({"EVENT_ID":"fixture","unsafe":(touched=true)});window.ytAtN({R:'fixture'});""")
        val vm = V8.createV8Runtime()
        val guard = BoundedV8Execution(vm, 1_000)
        try {
            vm.executeVoidScript("var touched=false;")
            vm.add("__guestConfiguration", page.configuration)
            assertNotNull(runCatching { vm.executeVoidScript("JSON.parse(__guestConfiguration)") }.exceptionOrNull())
            assertFalse(vm.executeBooleanScript("touched"))
        } finally { guard.close(); vm.release(false) }
    }
    @Test fun homepageChallengeDataIsDecodedWithoutExecutingIt() {
        allowed()
        val vm = V8.createV8Runtime()
        val deadline = BoundedV8Execution(vm, 1_000)
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            vm.executeVoidScript(context.assets.open("standalone-player/page-data.js").bufferedReader().use { it.readText() })
            val literal = """{'R':'\x7b"bgChallenge":{"program":"fixture","globalName":"fixtureVm","interpreterUrl":{"privateDoNotAccessOrElseTrustedResourceUrlWrappedValue":"//www.google.com/fixture.js"}}\x7d',}"""
            vm.add("__pageLiteral", literal)
            vm.executeVoidScript("var decoded=publicPageChallenge(__pageLiteral);__pageLiteral=null;")
            assertEquals("fixtureVm", vm.executeStringScript("decoded.globalName"))
            assertEquals("fixture", vm.executeStringScript("decoded.program"))
            vm.executeVoidScript("var touched=false;")
            vm.add("__pageLiteral", "{R:(touched=true)}")
            assertNotNull(runCatching { vm.executeVoidScript("publicPageChallenge(__pageLiteral);") }.exceptionOrNull())
            assertFalse(vm.executeBooleanScript("touched"))
        } finally { deadline.close(); vm.release(false) }
    }

    @Test fun guestChallengeUsesTheDomsNavigatorWithTheRequestUserAgent() {
        allowed()
        val vm = V8.createV8Runtime()
        val deadline = BoundedV8Execution(vm, 5_000)
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            vm.registerJavaMethod(com.eclipsesource.v8.JavaCallback { _, _ -> SystemClock.elapsedRealtime().toDouble() }, "__clock")
            vm.registerJavaMethod(com.eclipsesource.v8.JavaCallback { _, values ->
                android.util.Base64.encodeToString(values.getString(0).toByteArray(Charsets.ISO_8859_1), android.util.Base64.NO_WRAP)
            }, "__btoa")
            vm.registerJavaMethod(com.eclipsesource.v8.JavaCallback { _, values ->
                String(android.util.Base64.decode(values.getString(0), android.util.Base64.DEFAULT), Charsets.ISO_8859_1)
            }, "__atob")
            vm.registerJavaMethod(com.eclipsesource.v8.JavaCallback { _, values ->
                // Deterministic fixture bytes; no attestation or real token is minted here.
                "x".repeat(values.getInteger(0).also { require(it in 0..65_536) })
            }, "__random")
            vm.executeVoidScript(context.assets.open("standalone-player/environment.js").bufferedReader().use { it.readText() })
            vm.executeVoidScript("navigator.userAgent='fixture-agent';")
            vm.executeVoidScript(context.assets.open("standalone-player/jsdom.js").bufferedReader().use { it.readText() })
            vm.executeVoidScript(context.assets.open("standalone-player/browser.js").bufferedReader().use { it.readText() })
            assertTrue(vm.executeBooleanScript("navigator===window.navigator&&Object.getPrototypeOf(navigator)===window.Navigator.prototype"))
            assertEquals("[object Navigator]", vm.executeStringScript("Object.prototype.toString.call(navigator)"))
            assertEquals("fixture-agent", vm.executeStringScript("navigator.userAgent"))
            assertEquals("MacIntel", vm.executeStringScript("navigator.platform"))
            assertTrue(vm.executeBooleanScript("screen===window.screen&&performance===window.performance&&crypto===window.crypto&&localStorage===window.localStorage"))
            assertTrue(vm.executeBooleanScript("isFinite(performance.now())&&getComputedStyle(document.body)!==null"))
            assertEquals(120, vm.executeIntegerScript("crypto.getRandomValues(new Uint8Array(1))[0]"))
        } finally { deadline.close(); vm.release(false) }
    }

    @Test fun guestMinterAwaitsItsFactoryAndReusesTheSettledCallback() {
        allowed()
        val vm = V8.createV8Runtime()
        val deadline = BoundedV8Execution(vm, 1_000)
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            vm.executeVoidScript(context.assets.open("standalone-player/minter.js").bufferedReader().use { it.readText() })
            vm.executeVoidScript("""
                var factoryCalls=0,mintCalls=0,answer=null,failed=false;
                var signals=[function(integrity){
                    factoryCalls++;
                    return Promise.resolve(function(binding){
                        mintCalls++;
                        return Promise.resolve(new Uint8Array([integrity[0],binding[0]]));
                    });
                }];
                initializePoMinter(signals,new Uint8Array([7])).then(function(){return obtainPoToken(new Uint8Array([11]));})
                    .then(function(first){answer=Array.prototype.join.call(first,',');return initializePoMinter(signals,new Uint8Array([99]));})
                    .then(function(){return obtainPoToken(new Uint8Array([12]));})
                    .then(function(second){answer+=';'+Array.prototype.join.call(second,',');},function(){failed=true;});
            """.trimIndent())
            assertFalse(vm.executeBooleanScript("failed"))
            assertEquals("7,11;7,12", vm.executeStringScript("answer"))
            assertEquals(1, vm.executeIntegerScript("factoryCalls"))
            assertEquals(2, vm.executeIntegerScript("mintCalls"))
        } finally { deadline.close(); vm.release(false) }
    }

    @Test fun guestMinterRejectsAnUninitializedOrInvalidCallback() {
        allowed()
        val vm = V8.createV8Runtime()
        val deadline = BoundedV8Execution(vm, 1_000)
        try {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            vm.executeVoidScript(context.assets.open("standalone-player/minter.js").bufferedReader().use { it.readText() })
            vm.executeVoidScript("""
                var rejected=0;
                obtainPoToken(new Uint8Array([1])).catch(function(){rejected++;});
                initializePoMinter([function(){return Promise.resolve(42);}],new Uint8Array([1])).catch(function(){rejected++;});
            """.trimIndent())
            assertEquals(2, vm.executeIntegerScript("rejected"))
        } finally { deadline.close(); vm.release(false) }
    }

    @Test fun newPipeFunctionsUseTheCancelableNativeRunner(): Unit = kotlinx.coroutines.runBlocking {
        allowed()
        com.maxrave.kotlinytmusicscraper.utils.NewPipeUtils(com.maxrave.kotlinytmusicscraper.utils.NewPipeDownloaderImpl(null))
        assertEquals("decoded", org.schabi.newpipe.extractor.utils.JavaScript.run("function decode(value){return value;}", "decode", "decoded"))
        val started = java.util.concurrent.CountDownLatch(1)
        val stopped = java.util.concurrent.CountDownLatch(1)
        val task = launch(kotlinx.coroutines.Dispatchers.Default) {
            com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction.run {
                started.countDown()
                try { org.schabi.newpipe.extractor.utils.JavaScript.run("function decode(){for(;;){}}", "decode"); "unexpected" }
                finally { stopped.countDown() }
            }
        }
        assertTrue(started.await(3, java.util.concurrent.TimeUnit.SECONDS))
        kotlinx.coroutines.delay(100)
        task.cancel(); task.join()
        assertTrue(stopped.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("again", org.schabi.newpipe.extractor.utils.JavaScript.run("function decode(value){return value;}", "decode", "again"))
    }
    @Test fun cancellingTheLastConsumerTerminatesItsNativeScript() = kotlinx.coroutines.runBlocking {
        allowed()
        val started = java.util.concurrent.CountDownLatch(1)
        val stopped = java.util.concurrent.CountDownLatch(1)
        val task = launch(kotlinx.coroutines.Dispatchers.Default) {
            com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction.run {
                val vm = V8.createV8Runtime()
                val deadline = BoundedV8Execution(vm, 10_000)
                val registration = com.maxrave.kotlinytmusicscraper.utils.BlockingExtraction.onCancel(deadline::cancel)
                try { started.countDown(); vm.executeVoidScript("for (;;) {}"); "unexpected" }
                finally { registration.close(); deadline.close(); vm.release(false); stopped.countDown() }
            }
        }
        assertTrue(started.await(3, java.util.concurrent.TimeUnit.SECONDS))
        val start = SystemClock.elapsedRealtime()
        task.cancel()
        task.join()
        assertTrue(stopped.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(SystemClock.elapsedRealtime() - start < 3_000)
    }
    private fun allowed() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("v8DeadlineProbe") == "true")
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName == "com.maxrave.kotlinytmusicscraper.test")
    }

    @Test fun standaloneNativeDeadlineKeepsItsTimeoutCategory() {
        allowed()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = com.maxrave.kotlinytmusicscraper.utils.StandaloneWebPlayer(context)
        val vm = V8.createV8Runtime()
        try {
            val method = engine.javaClass.getDeclaredMethod("script", V8::class.java,
                java.lang.Long.TYPE, kotlin.jvm.functions.Function1::class.java).apply { isAccessible = true }
            val loop: (V8) -> String = { it.executeStringScript("for(;;){}") }
            val failure = runCatching { method.invoke(engine, vm, 150L, loop) }.exceptionOrNull()
            assertTrue(failure is java.lang.reflect.InvocationTargetException)
            assertTrue(failure?.cause is java.net.SocketTimeoutException)
        } finally { vm.release(false); engine.close() }
    }

    @Test fun anInfiniteNativeScriptStopsAndAFreshRuntimeStillWorks() {
        allowed()
        val vm = V8.createV8Runtime()
        val deadline = BoundedV8Execution(vm, 150)
        val start = SystemClock.elapsedRealtime()
        try {
            val failure = runCatching { vm.executeStringScript("for (;;) {}") }.exceptionOrNull()
            assertNotNull(failure)
            assertTrue(deadline.isExpired)
            assertTrue(SystemClock.elapsedRealtime() - start < 3_000)
        } finally { deadline.close(); vm.release(false) }
        val fresh = V8.createV8Runtime()
        try { assertEquals("ready", fresh.executeStringScript("'ready'")) }
        finally { fresh.release(false) }
    }

    @Test fun closingTheDeadlineBeforeReleasePreventsALateNativeCallback() {
        allowed()
        val vm = V8.createV8Runtime()
        val deadline = BoundedV8Execution(vm, 100)
        assertEquals("fast", vm.executeStringScript("'fast'"))
        deadline.close(); vm.release(false)
        Thread.sleep(180)
        assertFalse(deadline.isExpired)
    }

    @Test fun theSharedSignatureRuntimeRecoversAfterItsOwnTimeout() {
        allowed()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        com.maxrave.kotlinytmusicscraper.utils.withMediaServicePreferences(context) {
            val type = Class.forName("com.liskovsoft.youtubeapi.app.nsigsolver.impl.V8ChallengeProvider")
            val instance = type.getField("INSTANCE").get(null)
            val execute = type.getDeclaredMethod("runJsRuntime", String::class.java).apply { isAccessible = true }
            val shutdown = type.getDeclaredMethod("shutdown")
            try {
                assertEquals("warm", execute.invoke(instance, "'warm'"))
                val start = SystemClock.elapsedRealtime()
                assertNotNull(runCatching { execute.invoke(instance, "for (;;) {}") }.exceptionOrNull())
                assertTrue(SystemClock.elapsedRealtime() - start < 8_000)
                assertEquals("recovered", execute.invoke(instance, "'recovered'"))
            } finally { shutdown.invoke(instance) }
        }
    }

    @Test fun anIdleSignatureRuntimeIsReleasedAndCanBeCreatedAgain() {
        allowed()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        com.maxrave.kotlinytmusicscraper.utils.withMediaServicePreferences(context) {
            val type = Class.forName("com.liskovsoft.youtubeapi.app.nsigsolver.impl.V8ChallengeProvider")
            val instance = type.getField("INSTANCE").get(null)
            val execute = type.getDeclaredMethod("runJsRuntime", String::class.java).apply { isAccessible = true }
            val idle = type.getDeclaredField("idleClose").apply { isAccessible = true }
            val runtime = type.getDeclaredField("v8Runtime").apply { isAccessible = true }
            try {
                assertEquals("before", execute.invoke(instance, "'before'"))
                // Execute the scheduled expiry itself; no two-minute sleep or shortened shipping timeout.
                val expiry = idle.get(instance) as Runnable
                val worker = Thread(expiry).apply { start() }
                worker.join(3_000)
                assertFalse(worker.isAlive)
                assertNull(runtime.get(instance))
                assertEquals("after", execute.invoke(instance, "'after'"))
            } finally { type.getDeclaredMethod("shutdown").invoke(instance) }
        }
    }
}
