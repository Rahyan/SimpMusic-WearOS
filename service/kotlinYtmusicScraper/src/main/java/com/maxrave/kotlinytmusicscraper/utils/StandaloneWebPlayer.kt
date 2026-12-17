package com.maxrave.kotlinytmusicscraper.utils

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.eclipsesource.v8.JavaCallback
import com.eclipsesource.v8.V8
import com.liskovsoft.googlecommon.common.js.BoundedV8Execution
import com.maxrave.common.PlaybackUserAgents
import com.maxrave.common.PlaybackTimeouts
import com.maxrave.common.StreamResolutionException
import com.maxrave.common.WatchOfflinePolicy
import com.maxrave.common.playbackHttpHeaders
import com.maxrave.kotlinytmusicscraper.BuildConfig
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.maxrave.kotlinytmusicscraper.models.body.PlayerBody
import com.maxrave.kotlinytmusicscraper.models.response.PlayerResponse
import com.maxrave.kotlinytmusicscraper.utils.poTokenUtils.JavaScriptUtil
import io.ktor.http.URLBuilder
import io.ktor.http.parseQueryString
import java.io.DataInputStream
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl

// An uncompressed script can take over 30 s on the Bluetooth proxy even with steady reads.
// The parent lookup still cancels the call at its original deadline. Inherit the shorter
// connection and idle read limits, and keep compression away from media range requests.
internal fun OkHttpClient.forPublicPlayerScript(overBluetooth: Boolean): OkHttpClient = newBuilder()
    .callTimeout(PlaybackTimeouts.COLD_GUEST_MS, TimeUnit.MILLISECONDS)
    .apply { if (overBluetooth) addInterceptor(okhttp3.brotli.BrotliInterceptor) }
    .build()

/** Lazy guest fallback for watches without WebView. No account session or companion dependency.
 * One serialized, cancelable VM keeps its minter warm; idle/memory-pressure cleanup releases it. */
internal class StandaloneWebPlayer(
    context: Context,
    private val routePool: (String, Proxy?) -> okhttp3.ConnectionPool? = { _, _ -> null },
    private val proxy: () -> Proxy? = { null },
) :
    AutoCloseable, ComponentCallbacks2 {
    private val context = context.applicationContext
    private val lock = Any()
    private val epoch = AtomicLong()
    private val closed = AtomicBoolean()
    private val registered = AtomicBoolean()
    private val publicCache by lazy {
        PublicPlayerCache(java.io.File(this.context.cacheDir, "guest-public-player"), BuildConfig.GUEST_RUNTIME_SHA256)
    }
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private var http = OkHttpClient.Builder().cookieJar(GuestCookieJar()).connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
    private data class Key(val route: String, val locale: YouTubeLocale, val epoch: Long)
    private data class Ready(val key: Key, val expiresAt: Long)
    @Volatile private var readyHint: Ready? = null
    private class Session(val key: Key, val page: GuestWebContext, val vm: V8, val expiresAt: Long, setup: GuestPlayerSetup) {
        val timestamp = setup.timestamp
        var code: String? = if (setup.prepared) null else setup.source
        var preprocessed: String? = if (setup.prepared) setup.source else null
        var decoder: V8? = null
    }
    private var session: Session? = null
    private var idleClose: ScheduledFuture<*>? = null
    private var idleGeneration = 0L
    private var failedKey: Key? = null
    private var failedUntil = 0L
    @Volatile internal var phase = "idle"
        private set
    internal var failureType: String? = null
        private set
    internal var laterHttpCode: Int? = null
        private set
    internal var publicPlayerPath: String? = null
        private set
    internal var clientVersion: String? = null
        private set
    internal var tokenByteCount: Int? = null
        private set
    internal var contextRefreshCount = 0
        private set
    internal var browserErrorCodes: String? = null
        private set
    internal var reusedPublicPlayer = false
        private set

    internal fun timeoutMs(locale: YouTubeLocale, route: String): Long {
        val hint = readyHint
        return if (hint?.key == Key(route, locale, epoch.get()) && hint.expiresAt > SystemClock.elapsedRealtime())
            WARM_TIMEOUT_MS else TIMEOUT_MS
    }

    // The range belongs to this response, never to the engine's last lookup.
    class CheckedPlayer(val response: PlayerResponse, val verified: PlayerCandidate?)

    suspend fun player(videoId: String, cpn: String, locale: YouTubeLocale, route: String): PlayerResponse =
        checkedPlayer(videoId, cpn, locale, route).response

    suspend fun checkedPlayer(videoId: String, cpn: String, locale: YouTubeLocale, route: String): CheckedPlayer =
        BlockingExtraction.run(timeoutMs(locale, route)) {
            synchronized(lock) {
                resolveLocked(videoId, cpn, locale, route)
            }
        }

    private fun resolveLocked(videoId: String, cpn: String, locale: YouTubeLocale, route: String): CheckedPlayer {
        contextRefreshCount = 0
        BlockingExtraction.ensureActive()
        check(!closed.get()) { "Guest web player is closed" }
        val key = Key(route, locale, epoch.get())
        if (failedKey == key && SystemClock.elapsedRealtime() < failedUntil)
            throw IOException("Guest web fallback is cooling down")
        if (registered.compareAndSet(false, true)) context.registerComponentCallbacks(this)
        idleClose?.cancel(false)
        if (session?.let { it.key != key || it.expiresAt <= SystemClock.elapsedRealtime() } == true) discardLocked()
        val recovery = GuestContextRecovery()
        while (true) {
            var active: Session? = null
            val preparation = GuestPlayerSetup.Preparation(::preparePublicSource)
            try {
                // A newly created runtime is already locked by this thread.
                active = session?.also { it.vm.locker.acquire() } ?: createSession(key, preparation).also { session = it }
                phase = "mint"
                val token = awaitScript(active.vm, 2_000,
                    "obtainPoToken(${JavaScriptUtil.stringToU8(videoId)})",
                    "Array.prototype.join.call(__asyncValue,',')").let(JavaScriptUtil::u8ToBase64)
                tokenByteCount = android.util.Base64.decode(token, android.util.Base64.URL_SAFE).size
                val profile = YouTubeClient.WEB_REMIX.copy(clientVersion = active.page.clientVersion,
                    userAgent = PlaybackUserAgents.WEB)
                // A GVS token belongs on media URLs. It is not a player-request token.
                phase = "player_body"
                val body = json.encodeToString(PlayerBody(profile.toContext(locale, active.page.visitor), videoId, null, cpn,
                    playbackContext = PlayerBody.PlaybackContext(PlayerBody.PlaybackContext.ContentPlaybackContext(signatureTimestamp = active.timestamp))))
                phase = "player_http"
                val playerClient = client(key.route)
                val page = active.page
                val raw = GuestPlayerSetup.fetchWhileFinishing(
                    worker = bootstrapWorker,
                    fetch = {
                        request(
                            "https://music.youtube.com/youtubei/v1/player?prettyPrint=false&fields=$PLAYER_FIELDS", body, 2_000_000,
                            mapOf("Content-Type" to "application/json", "User-Agent" to PlaybackUserAgents.WEB, "Origin" to "https://music.youtube.com",
                            "Referer" to "https://music.youtube.com/", "X-Goog-Visitor-Id" to page.visitor,
                            "X-YouTube-Client-Name" to "67", "X-YouTube-Client-Version" to page.clientVersion),
                            client = playerClient,
                        )
                    },
                ) {
                    phase = "browser_trim"
                    script(active.vm, 5_000) { it.lowMemoryNotification() }
                    phase = "player_http"
                }
                phase = "player_json"
                val response = json.decodeFromString<PlayerResponse>(raw)
                playerAccessFailure(response.playabilityStatus.status, response.playabilityStatus.reason)?.let { throw StreamResolutionException(it) }
                if (response.videoDetails?.videoId != videoId) throw IOException("Guest web player returned a different recording")
                phase = "decipher"
                return decode(active, response, cpn, token, preparation).also {
                    readyHint = Ready(active.key, active.expiresAt)
                }
            } catch (failure: Exception) {
                failureType = failure.javaClass.simpleName
                if (failure is StreamResolutionException && failure.reason != com.maxrave.common.StreamFailureReason.YOUTUBE_REJECTED)
                    throw failure
                discardLocked()
                // Cancellation is not evidence that YouTube refused this guest context.
                BlockingExtraction.ensureActive()
                if (recovery.retryAfter(failure)) { contextRefreshCount++; continue }
                if (recovery.shouldCoolDown(failure)) {
                    failedKey = key; failedUntil = SystemClock.elapsedRealtime() + 60_000
                }
                if (failure is RejectedGuestMedia)
                    throw StreamResolutionException(com.maxrave.common.StreamFailureReason.YOUTUBE_REJECTED)
                if (failure is StreamResolutionException) throw failure
                // Interpreter messages may contain program/token data; never propagate them.
                throw IOException("Standalone guest web playback is unavailable")
            } finally {
                preparation.close()
                if (session === active && active != null) active.vm.locker.release()
                scheduleIdleCloseLocked()
            }
        }
    }

    // Brotli saves transfer time on the phone proxy, but its CPU cost slows direct Wi-Fi.
    // A process binding takes precedence over the system default while both are available.
    internal fun usesBluetoothInternet(): Boolean = try {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.boundNetworkForProcess ?: manager.activeNetwork
        manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) == true
    } catch (_: SecurityException) {
        false
    }

    private fun createSession(key: Key, preparation: GuestPlayerSetup.Preparation): Session {
        val home = "https://www.youtube.com/".toHttpUrl().newBuilder()
            .addQueryParameter("hl", key.locale.hl).addQueryParameter("gl", key.locale.gl).build().toString()
        // Resolve the proxy once on the owner. A cancelled worker must never borrow
        // a later session's client, cookies, or native runtime.
        val sourceClient = client(key.route)
        val bluetooth = usesBluetoothInternet()
        var browser: V8? = null
        val publicSource = GuestPublicSource(context, sourceClient, bluetooth)
        try {
            phase = "guest_page"
            val (binding, setup) = BlockingExtraction.fork(bootstrapWorker) {
                org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getYoutubeMusicClientVersion()
            }.use { profile ->
                val budget = GuestBrowserBudget(BROWSER_SETUP_MS, SystemClock::elapsedRealtime,
                    android.os.Process::getElapsedCpuTime)
                GuestPlayerSetup.load(
                    worker = bootstrapWorker,
                    fetchPage = {
                        val page = readGuestPage(home, publicSource.page)
                        val resource = if (bluetooth) readSmallResource(page.browser, sourceClient) else null
                        page to resource
                    },
                    cached = { (page, _) -> publicCache.get(page.context.playerUrl) },
                    download = { (page, _) ->
                        request(page.context.playerUrl, limit = 5_000_000,
                            client = publicSource.script(),
                            preview = if (publicSource.streaming) preparation else null)
                    },
                    source = publicSource,
                    preparation = preparation,
                    loadLocal = { checkTransfer ->
                        // Storage and inflation can stall when the watch is installing updates.
                        // They use the outer lookup budget, never the JavaScript execution budget.
                        checkTransfer()
                        profile.checkFailure()
                        phase = "dom_runtime"
                        val vm = V8.createV8Runtime().also { browser = it }
                        checkTransfer()
                        phase = "dom_asset"
                        val bundle = asset("jsdom.js")
                        checkTransfer()
                        profile.checkFailure()
                        budget.local {
                            loadBrowser(vm, bundle) {
                                checkTransfer()
                                profile.checkFailure()
                            }
                        }
                        phase = "guest_page_join"
                    },
                ) { (guestPage, resource), checkTransfer ->
                    phase = "client_profile"
                    val page = guestPage.context.copy(clientVersion = profile.await())
                    publicPlayerPath = page.playerUrl.toHttpUrl().encodedPath
                    clientVersion = page.clientVersion
                    checkTransfer()
                    val payload = initializeBrowser(checkNotNull(browser), guestPage.browser, budget,
                        sourceClient, resource, checkTransfer)
                    checkTransfer()
                    val expiry = finishInitialization(checkNotNull(browser), page, payload)
                    phase = "public_player_join"
                    page to expiry
                }
            }
            val (page, expiresAt) = binding
            val vm = checkNotNull(browser)
            reusedPublicPlayer = setup.prepared
            if (expiresAt <= SystemClock.elapsedRealtime()) throw IOException("Guest context expired during setup")
            return Session(key, page, vm, expiresAt, setup)
        } catch (failure: Throwable) {
            // No session is published until both halves succeed.
            browser?.release(false)
            throw failure
        }
    }

    /** Local APK assets only. These do not need any data from the guest page. */
    private fun loadBrowser(vm: V8, bundle: String, checkTransfer: () -> Unit) {
        val random = java.security.SecureRandom()
        vm.registerJavaMethod(JavaCallback { _, _ -> SystemClock.elapsedRealtime().toDouble() }, "__clock")
        vm.registerJavaMethod(JavaCallback { _, args -> android.util.Base64.encodeToString(
            args.getString(0).toByteArray(Charsets.ISO_8859_1), android.util.Base64.NO_WRAP) }, "__btoa")
        vm.registerJavaMethod(JavaCallback { _, args -> String(android.util.Base64.decode(args.getString(0), android.util.Base64.DEFAULT), Charsets.ISO_8859_1) }, "__atob")
        vm.registerJavaMethod(JavaCallback { _, args ->
            val size = args.getInteger(0); require(size in 0..65_536)
            String(ByteArray(size).also(random::nextBytes), Charsets.ISO_8859_1)
        }, "__random")
        checkTransfer()
        script(vm, BROWSER_SETUP_MS) {
            phase = "dom"
            it.executeVoidScript(asset("page-data.js"))
            it.executeVoidScript(asset("environment.js"))
            it.executeVoidScript("navigator.userAgent=${JsonPrimitive(ATTESTATION_USER_AGENT)};navigator.platform='MacIntel';")
            checkTransfer()
            phase = "dom_execute"
            it.executeVoidScript(bundle)
        }
    }

    // The Bluetooth proxy can serialize the responses even across hosts. Read
    // the small resource first while the owner loads the packaged browser.
    // Only run the data parser in this temporary VM. Never transfer VM objects.
    private fun readSmallResource(page: GuestBrowserPage, client: OkHttpClient): Pair<okhttp3.HttpUrl, String> {
        BlockingExtraction.ensureActive()
        val parser = V8.createV8Runtime()
        val url = try {
            script(parser, 2_000) { it.executeVoidScript(asset("page-data.js")) }
            resourceUrl(parser, page)
        } finally { parser.release(false) }
        return url to request(url.toString(), limit = 2_000_000, client = client)
    }

    private fun resourceUrl(vm: V8, browserPage: GuestBrowserPage): okhttp3.HttpUrl {
        // Leave the large parsed object in its owning runtime. Only the resource URL
        // crosses back to Kotlin, where the same origin checks and HTTP limits apply.
        val url = script(vm, 2_000) {
            it.add("__pageLiteral", browserPage.challengeLiteral)
            it.executeStringScript("""
                var __pageData = publicPageChallenge(__pageLiteral);
                __pageLiteral = null;
                __pageData.interpreterJavascript.privateDoNotAccessOrElseTrustedResourceUrlWrappedValue;
            """.trimIndent())
        }.let { if (it.startsWith("//")) "https:$it" else it }.toHttpUrl()
        if (url.scheme != "https" || url.host !in setOf("www.google.com", "www.gstatic.com", "www.youtube.com"))
            throw IOException("Unexpected interpreter origin")
        return url
    }

    private fun initializeBrowser(
        vm: V8,
        browserPage: GuestBrowserPage,
        budget: GuestBrowserBudget,
        sourceClient: OkHttpClient,
        prefetched: Pair<okhttp3.HttpUrl, String>?,
        checkTransfer: () -> Unit,
    ): String {
        phase = "challenge"
        val url = resourceUrl(vm, browserPage)
        checkTransfer()
        if (prefetched != null && prefetched.first != url) throw IOException("Guest resource changed during setup")
        // Window binding is local. The profile worker has already joined, so it
        // can fetch the checked resource while the owner creates the browser window.
        if (budget.remainingMs <= 0) throw java.net.SocketTimeoutException("Guest browser deadline exceeded")
        val pending = if (prefetched != null) null else BlockingExtraction.fork(bootstrapWorker) {
            request(url.toString(), limit = 2_000_000, client = sourceClient)
        }
        val resource = pending.use { transfer ->
            phase = "dom_window"
            budget.local { script(vm, budget.remainingMs) { it.executeVoidScript(asset("browser.js")) } }
            checkTransfer()
            phase = "resource"
            prefetched?.second ?: checkNotNull(transfer).await()
        }
        checkTransfer()
        if (budget.finalMs <= 0) throw java.net.SocketTimeoutException("Guest browser deadline exceeded")
        return script(vm, budget.finalMs) {
            phase = "configuration"
            it.add("__guestConfiguration", browserPage.configuration)
            it.executeVoidScript("var yt={config_:JSON.parse(__guestConfiguration)};__guestConfiguration=null;window.yt=yt;")
            phase = "minter_setup"
            it.executeVoidScript(asset("minter.js"))
            phase = "snapshot"
            it.add("__pageResource", resource)
            it.executeVoidScript("""
                var result = null, problem = null;
                __pageData.interpreterJavascript.privateDoNotAccessOrElseSafeScriptWrappedValue = __pageResource;
                __pageResource = null;
                runBotGuard(__pageData).then(function(value){result=value;},function(){problem=true;});
                __pageData = null;
            """.trimIndent())
            val until = SystemClock.elapsedRealtime() + 8_000
            while (!it.executeBooleanScript("result!==null||problem!==null") && SystemClock.elapsedRealtime() < until) {
                BlockingExtraction.ensureActive(); it.executeVoidScript("__pump();"); Thread.sleep(5)
            }
            if (!it.executeBooleanScript("result!==null&&typeof result.webPoSignalOutput[0]==='function'"))
                throw IOException("Guest browser challenge is unavailable")
            browserErrorCodes = it.executeStringScript("__vmCodes.join(',')").takeIf { value -> value.all { c -> c.isDigit() || c == ',' || c == '-' } }
            it.executeStringScript("JSON.stringify(['$REQUEST_KEY',result.botguardResponse])")
        }
    }

    private fun finishInitialization(vm: V8, page: GuestWebContext, payload: String): Long {
        phase = "integrity"
        val (integrity, ttl) = JavaScriptUtil.parseIntegrityTokenData(service("GenerateIT", payload))
        script(vm, 2_000) { it.executeVoidScript("var integrityToken=$integrity;") }
        // The factory is asynchronous. Let it settle before its first real binding, rather
        // than invoking a fresh callback inside the same native script turn.
        awaitScript(vm, 2_000, "initializePoMinter(result.webPoSignalOutput,integrityToken)")
        awaitScript(vm, 2_000, "obtainPoToken(${JavaScriptUtil.stringToU8(page.visitor)})")
        return SystemClock.elapsedRealtime() + minOf((ttl - 60).coerceAtLeast(1), 20 * 60) * 1_000
    }

    private fun decode(
        state: Session,
        response: PlayerResponse,
        cpn: String,
        token: String,
        preparation: GuestPlayerSetup.Preparation,
    ): CheckedPlayer {
        val data = response.streamingData ?: throw IOException("Guest web audio is unavailable")
        data class Format(val value: PlayerResponse.StreamingData.Format, val url: URLBuilder, val signature: String?, val parameter: String)
        val formats = data.adaptiveFormats.filter { it.isAudio }.mapNotNull { format ->
            val cipher = parseQueryString(format.signatureCipher.orEmpty())
            val raw = format.url ?: cipher["url"] ?: return@mapNotNull null
            Format(format, URLBuilder(raw), cipher["s"], cipher["sp"] ?: "signature")
        }
        if (formats.isEmpty()) throw IOException("Guest web audio is unavailable")
        val signatures = formats.mapNotNull { it.signature }.distinct()
        val throttling = formats.mapNotNull { it.url.parameters["n"] }.distinct()
        val challenges = listOf("sig" to signatures, "n" to throttling).filter { it.second.isNotEmpty() }
        // An earlier recording may have needed no decoder. Its cancelled task
        // never carries over, so prepare the retained source on demand in that case.
        val fresh = if (challenges.isEmpty()) null else state.code?.let { code ->
            phase = "syntax_join"
            preparation.await() ?: preparePublicSource(code)
        }
        val media = client(state.key.route)
        val status = AtomicReference<Int>()
        val connection = if (fresh != null && usesBluetoothInternet()) {
            val first = formats.firstOrNull { it.value.itag == 140 } ?: formats.first()
            val size = first.value.contentLength
            GuestAudioHandshake.start(bootstrapWorker, media, first.url.toString().toHttpUrl()) { client, address ->
                readLateRange(address, size, client, status::set)
            }
        } else null
        return connection.use {
            val solved = when {
                challenges.isEmpty() -> emptyMap()
                fresh == null -> solve(state, challenges, null)
                else -> publicCache.stageWhileChecking(bootstrapWorker, state.page.playerUrl, state.timestamp, fresh) {
                    solve(state, challenges, fresh)
                }.also { state.code = null }
            }
            val resolved = response.copy(streamingData = data.copy(formats = emptyList(), adaptiveFormats = formats.map { format ->
                format.signature?.let { format.url.parameters[format.parameter] = solved.getValue("sig").getValue(it) }
                format.url.parameters["n"]?.let { format.url.parameters["n"] = solved.getValue("n").getValue(it) }
                format.url.parameters["cpn"] = cpn
                format.url.parameters["pot"] = token
                format.value.copy(url = format.url.toString(), signatureCipher = null)
            }))
            CheckedPlayer(resolved, verifyAndTrim(state, resolved, media, status, connection))
        }
    }

    private fun verifyAndTrim(
        state: Session, response: PlayerResponse, client: OkHttpClient, status: AtomicReference<Int>,
        connection: GuestAudioHandshake?,
    ): PlayerCandidate? {
        try {
            return GuestPlayerSetup.fetchWhileFinishing(
                worker = bootstrapWorker,
                fetch = { validateLateAudio(response, client, status::set, connection) },
            ) {
                state.decoder?.let { decoder ->
                    phase = "decoder_trim"
                    decoder.locker.acquire()
                    try { script(decoder, 5_000) { it.lowMemoryNotification() } }
                    finally { decoder.locker.release() }
                }
                phase = "later_range"
            }
        } finally {
            // A cancelled request can no longer publish over the next lookup.
            laterHttpCode = status.get()
        }
    }

    private fun challengeJson(challenges: List<Pair<String, List<String>>>) = buildJsonArray {
        challenges.forEach { (kind, values) -> addJsonObject {
            put("type", kind); put("challenges", JsonArray(values.map(::JsonPrimitive)))
        } }
    }

    private fun solutions(output: JsonObject, kinds: List<String>): Map<String, Map<String, String>> {
        if (output["type"]?.jsonPrimitive?.content != "result") throw IOException("Public player decoder failed")
        val results = output.getValue("responses").jsonArray
        return kinds.mapIndexed { index, kind ->
            val result = results[index].jsonObject
            if (result["type"]?.jsonPrimitive?.content != "result") throw IOException("Public player function is unavailable")
            kind to result.getValue("data").jsonObject.mapValues { (_, value) -> value.jsonPrimitive.content.also {
                if (it.isBlank() || it.startsWith("enhanced_except_") || it == "undefined") throw IOException("Public player function failed")
            } }
        }.toMap()
    }

    // The short-lived worker VM only builds a syntax tree. It has no page, tokens,
    // media URLs or callbacks. Its owner releases it even if the user skips a track.
    private fun preparePublicSource(source: String): String =
        parsePublicSource { GuestPlayerSetup.Preparation.Part(true) { source } }

    private fun parsePublicSource(next: () -> GuestPlayerSetup.Preparation.Part): String {
        BlockingExtraction.ensureActive()
        val vm = V8.createV8Runtime()
        try {
            script(vm, 5_000, ::loadDecoder)
            var remaining = 24_000L
            while (true) {
                val part = next()
                BlockingExtraction.ensureActive()
                val started = SystemClock.elapsedRealtime()
                val text = part.text()
                if (part.complete) return script(vm, remaining) {
                    it.add("__decoderPlayer", text)
                    it.executeStringScript("typeof __parser === 'undefined' ? jsc.prepare(__decoderPlayer) : __parser.finish(__decoderPlayer)")
                }
                script(vm, remaining) {
                    it.add("__decoderPrefix", text)
                    it.executeVoidScript("""
                        var __parser = __parser || jsc.streamingParser();
                        __parser.scan(__decoderPrefix);
                        __decoderPrefix = null;
                    """.trimIndent())
                }
                remaining -= SystemClock.elapsedRealtime() - started
                if (remaining <= 0) throw java.net.SocketTimeoutException("Guest parser deadline exceeded")
            }
        } finally { vm.release(false) }
    }

    private fun loadDecoder(vm: V8) {
        vm.executeVoidScript(asset("solver-polyfill.js"))
        vm.executeVoidScript(asset("solver-lib.js"))
        vm.executeVoidScript(asset("solver-host.js"))
        vm.executeVoidScript(asset("solver-core.js"))
    }

    private fun solve(
        state: Session,
        challenges: List<Pair<String, List<String>>>,
        fresh: String?,
    ): Map<String, Map<String, String>> {
        // Public player code must not execute in the browser runtime.
        val decoder = state.decoder ?: V8.createV8Runtime().also { created ->
            state.decoder = created
            try {
                phase = "decoder_setup"
                script(created, 5_000) {
                    loadDecoder(it)
                    it.add("__decoderPrepared", checkNotNull(fresh ?: state.preprocessed))
                    state.preprocessed = null
                }
            } finally { created.locker.release() }
        }
        decoder.locker.acquire()
        try {
            phase = "decipher"
            return script(decoder, 8_000) { vm ->
                vm.add("__decoderRequests", challengeJson(challenges).toString())
                val output = json.parseToJsonElement(vm.executeStringScript("""
                    (function(){
                        var requests=JSON.parse(__decoderRequests);__decoderRequests=null;
                        return JSON.stringify(jsc.default({type:'preprocessed',
                            preprocessed_player:__decoderPrepared,requests:requests}));
                    })()
                """.trimIndent())).jsonObject
                solutions(output, challenges.map { it.first })
            }
        } catch (failure: Exception) {
            BlockingExtraction.ensureActive() // A cancelled lookup must not evict a healthy public decoder.
            if (fresh == null) runCatching { publicCache.remove(state.page.playerUrl) }
            throw failure
        } finally { decoder.locker.release() }
    }

    private fun service(name: String, body: String) = request("https://jnn-pa.googleapis.com/\$rpc/google.internal.waa.v1.Waa/$name", body, 2_000_000,
        mapOf("Content-Type" to "application/json+protobuf", "x-goog-api-key" to "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw", "x-user-agent" to "grpc-web-javascript/0.1"))

    /** Initial bytes can be served even when GVS later rejects the token. Check beyond that preview. */
    // A URL that worked on the phone can still be unusable on the watch. Check the
    // same later range here without touching the local guest session or its cookies.
    internal suspend fun verifyAssistedAudio(response: PlayerResponse, client: OkHttpClient) {
        BlockingExtraction.run(3_000L) { validateLateAudio(response, client) }
    }

    private fun validateLateAudio(
        response: PlayerResponse, client: OkHttpClient, onStatus: (Int) -> Unit = {},
        connection: GuestAudioHandshake? = null,
    ): PlayerCandidate? {
        val formats = response.streamingData?.adaptiveFormats.orEmpty()
        val format = formats.firstOrNull { it.itag == 140 } ?: formats.first()
        val rawUrl = checkNotNull(format.url)
        val url = rawUrl.toHttpUrl()
        if (url.scheme != "https" || !url.host.endsWith(".googlevideo.com")) throw IOException("Unexpected media origin")
        val complete = connection?.finish(url) ?: readLateRange(url, format.contentLength, client, onStatus)
        return if (complete && playbackHttpHeaders(url.queryParameter("c")) == playbackHttpHeaders("WEB_REMIX"))
            PlayerCandidate(format.itag, rawUrl) else null
    }

    private fun readLateRange(
        url: okhttp3.HttpUrl, size: Long?, client: OkHttpClient, onStatus: (Int) -> Unit,
    ): Boolean {
        val offset = minOf(2_097_152, (size?.minus(1) ?: 2_097_152).coerceAtLeast(0))
        val end = minOf(offset + 65_535, size?.minus(1) ?: offset + 65_535)
        val call = client.newCall(Request.Builder().url(url).header("User-Agent", PlaybackUserAgents.WEB)
            .header("Origin", "https://music.youtube.com").header("Referer", "https://music.youtube.com/")
            .header("Range", "bytes=$offset-$end").build())
        BlockingExtraction.request(call) {
            WatchOfflinePolicy.requireOnline()
            call.execute().use {
                onStatus(it.code)
                if (it.code == 403) throw RejectedGuestMedia()
                if (it.code != 206 || !it.header("Content-Range").orEmpty().startsWith("bytes $offset-$end/"))
                    throw IOException("Guest web media did not pass its later-range check")
                var remaining = end - offset + 1
                checkNotNull(it.body).byteStream().use { input ->
                    val buffer = ByteArray(8_192)
                    while (remaining > 0) {
                        BlockingExtraction.ensureActive()
                        val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        if (n < 0) throw IOException("Guest web later-range response was incomplete")
                        remaining -= n
                    }
                }
            }
        }
        // A short recording may have supplied only its final byte. Keep the
        // usual start-of-file check in that case.
        return offset == 2_097_152L && end - offset == 65_535L
    }

    private fun client(route: String? = null): OkHttpClient {
        BlockingExtraction.ensureActive(); WatchOfflinePolicy.requireOnline()
        val selectedProxy = proxy()
        if (http.proxy != selectedProxy) http = http.newBuilder().proxy(selectedProxy).build()
        val pool = route?.let { routePool(it, selectedProxy) } ?: return http
        return http.newBuilder().connectionPool(pool).build()
    }

    private fun readGuestPage(url: String, client: OkHttpClient): GuestPageReader.Page {
        // The homepage is also a large, progressively read bootstrap document.
        WatchOfflinePolicy.requireOnline()
        val call = client.newCall(Request.Builder().url(url).header("User-Agent", ATTESTATION_USER_AGENT).build())
            .apply { timeout().timeout(30, TimeUnit.SECONDS) }
        return BlockingExtraction.request(call) {
            call.execute().use { response ->
                if (response.code == 403 || response.code == 429)
                    throw StreamResolutionException(com.maxrave.common.StreamFailureReason.YOUTUBE_REJECTED)
                if (!response.isSuccessful) throw IOException("Guest web request was rejected")
                checkNotNull(response.body).byteStream().use { GuestPageReader.read(it, 5_000_000) }
            }
        }
    }

    private fun request(url: String, body: String? = null, limit: Int, headers: Map<String, String> = emptyMap(),
        client: OkHttpClient = client(), preview: GuestPlayerSetup.Preparation? = null): String {
        BlockingExtraction.ensureActive()
        WatchOfflinePolicy.requireOnline()
        val request = Request.Builder().url(url).header("User-Agent", ATTESTATION_USER_AGENT)
        headers.forEach { (name, value) -> request.header(name, value) }
        if (body != null) request.post(body.toRequestBody())
        val call = client.newCall(request.build())
        return BlockingExtraction.request(call) {
            call.execute().use { response ->
                if (response.code == 403 || response.code == 429)
                    throw StreamResolutionException(com.maxrave.common.StreamFailureReason.YOUTUBE_REJECTED)
                if (!response.isSuccessful) throw IOException("Guest web request was rejected")
                // The source is already buffered. Keep its pooled segments instead of
                // growing a second multi-megabyte array before converting to UTF-8.
                val input = checkNotNull(response.body).source()
                if (preview != null) {
                    // Share immutable Okio segments with the parser, never the socket.
                    // Only the final read supplies the timestamp or executable source.
                    for (size in longArrayOf(1_200L * 1024, 2_500L * 1024)) {
                        if (size >= limit || !input.request(size)) break
                        val prefix = okio.Buffer()
                        input.buffer.copyTo(prefix, 0, size)
                        preview.preview(bootstrapWorker, ::parsePublicSource) { prefix.readUtf8() }
                    }
                }
                if (input.request(limit.toLong() + 1)) throw IOException("Guest web response exceeded its limit")
                BlockingExtraction.ensureActive()
                input.readUtf8()
            }
        }
    }

    // AssetInputStream reports the remaining uncompressed length of the APK entry.
    // Avoid repeatedly growing and copying a multi-megabyte UTF-16 character buffer.
    private fun asset(name: String): String =
        context.assets.open("standalone-player/$name").use { input ->
            val bytes = ByteArray(input.available())
            DataInputStream(input).readFully(bytes)
            if (input.read() != -1) throw IOException("Incomplete local script")
            String(bytes, Charsets.UTF_8)
        }

    private fun awaitScript(vm: V8, timeoutMs: Long, expression: String, value: String = "''"): String = script(vm, timeoutMs) {
        it.executeVoidScript("var __asyncDone=false,__asyncFailed=false,__asyncValue=null;Promise.resolve().then(function(){return $expression;}).then(function(value){__asyncValue=value;__asyncDone=true;},function(){__asyncFailed=true;__asyncDone=true;});")
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (!it.executeBooleanScript("__asyncDone") && SystemClock.elapsedRealtime() < until) {
            BlockingExtraction.ensureActive(); it.executeVoidScript("__pump();"); Thread.sleep(5)
        }
        if (!it.executeBooleanScript("__asyncDone&&!__asyncFailed")) throw IOException("Guest minter is unavailable")
        it.executeStringScript(value).also { _ -> it.executeVoidScript("__asyncValue=null;") }
    }
    private fun <T> script(vm: V8, timeoutMs: Long, action: (V8) -> T): T {
        BlockingExtraction.ensureActive()
        val deadline = BoundedV8Execution(vm, timeoutMs)
        val cancellation = BlockingExtraction.onCancel(deadline::cancel)
        try {
            val result = action(vm)
            BlockingExtraction.ensureActive()
            if (deadline.isExpired) throw java.net.SocketTimeoutException("Guest JavaScript deadline exceeded")
            return result
        }
        catch (failure: Exception) {
            BlockingExtraction.ensureActive()
            if (deadline.isExpired) throw java.net.SocketTimeoutException("Guest JavaScript deadline exceeded")
            throw failure
        }
        finally { cancellation.close(); deadline.close() }
    }

    /** Invalidation never waits on a network or native script from the UI thread. */
    fun clear() {
        val invalidBefore = epoch.incrementAndGet()
        cleanup.execute { synchronized(lock) {
            if (session?.key?.epoch?.let { it < invalidBefore } == true) discardLocked()
            if (failedKey?.epoch?.let { it < invalidBefore } == true) failedKey = null
            if (session == null) { idleClose?.cancel(false); idleClose = null }
            if (closed.get() && registered.compareAndSet(true, false)) context.unregisterComponentCallbacks(this)
        } }
    }
    private fun discardLocked() {
        readyHint = null
        session?.let {
            it.decoder?.let { decoder -> decoder.locker.acquire(); decoder.release(false) }
            it.vm.locker.acquire(); it.vm.release(false)
        }
        session = null
        // A cancelled transfer can still be unwinding on the worker. Never let a late
        // response populate the next session's cookie jar or connection pool.
        http.connectionPool.evictAll()
        http = http.newBuilder().cookieJar(GuestCookieJar()).connectionPool(okhttp3.ConnectionPool()).build()
    }
    private fun scheduleIdleCloseLocked() {
        val generation = ++idleGeneration
        idleClose?.cancel(false)
        if (session == null) { idleClose = null; return }
        idleClose = cleanup.schedule({ synchronized(lock) { if (generation == idleGeneration) discardLocked() } }, 8, TimeUnit.MINUTES)
    }
    override fun onConfigurationChanged(configuration: Configuration) = Unit
    override fun onLowMemory() = clear()
    override fun onTrimMemory(level: Int) {
        if (level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) clear()
    }
    override fun close() {
        closed.set(true); clear()
    }
    companion object {
        internal const val TIMEOUT_MS = PlaybackTimeouts.COLD_GUEST_MS
        internal const val WARM_TIMEOUT_MS = PlaybackTimeouts.WARM_GUEST_MS
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        // Match the maintained headless attestation provider; do not claim a modern Chrome
        // runtime for the guest VM. Player requests and GVS keep their own matching web profile.
        private const val ATTESTATION_USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36(KHTML, like Gecko)"
        private val cleanup = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "guest-web-idle").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true }
        // Ask only for the response branches consumed by PlayerResponse. Keep access status
        // and recording identity. This provider always discards non-adaptive formats.
        private const val PLAYER_FIELDS = "responseContext,playabilityStatus,playerConfig," +
            "streamingData(adaptiveFormats,expiresInSeconds),videoDetails,playbackTracking,captions"
        private const val BROWSER_SETUP_MS = 20_000L
        private val bootstrapWorker = java.util.concurrent.ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            java.util.concurrent.ArrayBlockingQueue(2), { task -> Thread(task, "guest-web-bootstrap").apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }
    }
}
