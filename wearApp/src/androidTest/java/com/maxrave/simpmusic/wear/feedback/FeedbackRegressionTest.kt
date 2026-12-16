package com.maxrave.simpmusic.wear.feedback

import android.content.Context
import android.media.AudioManager
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.*
import com.maxrave.domain.data.entities.GoogleAccountEntity
import com.maxrave.domain.data.model.account.AccountInfo
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.domain.repository.CommonRepository
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import com.maxrave.simpmusic.wear.auth.WearAccountManager
import com.maxrave.simpmusic.wear.offline.WatchDownloads
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.koin.core.context.GlobalContext
import java.lang.reflect.Proxy

/** Dummy profiles and public release fixtures only; restricted to the explicitly opted-in disposable app. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class FeedbackRegressionTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var fake: Store
    private lateinit var accounts: Accounts
    private lateinit var manager: WearAccountManager
    private val personal = AccountInfo("Personal fixture", "personal@fixture.invalid", null, emptyList())
    private val branded = AccountInfo("Brand fixture", "@fixturebrand", "brand-page", emptyList())
    private val preferences get() = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    private var time = 200_000_000L
    private var release = "9.0.0-beta.1"
    private var releaseCode = 100L
    private var requests = 0
    private var failNetwork = false
    private var qualityBefore: String? = null
    private val isolated get() = context.packageName in setOf("io.github.rahyan.simpmusicwear.experience.dev", "watch.faceoff.simpmusic.test041.dev")

    @Before fun isolate() = runBlocking {
        assumeTrue(isolated)
        assumeTrue(InstrumentationRegistry.getArguments().getString("feedbackTests") == "true")
        val app = context.applicationContext as WearSimpMusicApplication
        app.offlineScheduling?.join(); app.preparePlaybackCaches()
        fake = Store(); accounts = Accounts(listOf(branded, personal))
        val common = Proxy.newProxyInstance(CommonRepository::class.java.classLoader, arrayOf(CommonRepository::class.java)) { _, method, _ ->
            if (method.name == "writeTextToFile") true else error("Unexpected repository method: ${method.name}")
        } as CommonRepository
        manager = WearAccountManager(context, fake.store, accounts, common)
        preferences.edit().clear().commit()
        qualityBefore = context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE).getString(DownloadAudioQuality.KEY, null)
    }
    @After fun restore() {
        if (!isolated ||
            InstrumentationRegistry.getArguments().getString("feedbackTests") != "true") return
        preferences.edit().clear().putBoolean("automatic", false).commit()
        context.getSharedPreferences("watch_download_policy", Context.MODE_PRIVATE).edit().putString(DownloadAudioQuality.KEY, qualityBefore).commit()
    }
    private suspend fun login() = assertTrue(manager.addAccountFromCookie("SAPISID=non-network-fixture"))
    @Test fun newLoginWithBrandFirstRequiresChoice() = runBlocking {
        login(); assertEquals(DataStoreManager.TRUE, fake.value(KEY_WEAR_PROFILE_SELECTION_REQUIRED))
        assertEquals("", fake.cookie.value); assertEquals(DataStoreManager.FALSE, fake.logged.value)
        assertTrue(accounts.saved.none { it.isUsed })
    }
    @Test fun personalSelectionAppliesCorrectProfile() = runBlocking {
        login(); manager.setUsedAccount(accounts.saved.single { it.email == personal.email })
        assertEquals(personal.email, accounts.saved.single { it.isUsed }.email)
        assertEquals("", fake.page.value); assertEquals(DataStoreManager.TRUE, fake.logged.value)
        assertEquals(DataStoreManager.FALSE, fake.value(KEY_WEAR_PROFILE_SELECTION_REQUIRED))
    }
    @Test fun refreshKeepsExplicitPersonalDespiteBrandFirst() = runBlocking {
        login(); manager.setUsedAccount(accounts.saved.single { it.email == personal.email }); login()
        assertEquals(personal.email, accounts.saved.single { it.isUsed }.email)
        assertEquals(DataStoreManager.FALSE, fake.value(KEY_WEAR_PROFILE_SELECTION_REQUIRED))
    }
    @Test fun explicitBrandedSelectionIsNotOverridden() = runBlocking {
        login(); manager.setUsedAccount(accounts.saved.single { it.pageId == branded.pageId }); accounts.profiles = listOf(personal, branded); login()
        assertEquals(branded.pageId, fake.page.value); assertEquals(branded.email, profileIdentifier(accounts.saved.single { it.isUsed }.email))
    }
    @Test fun profilesWithSameGoogleIdentifierRemainSeparatelySelectable() = runBlocking {
        accounts.profiles = listOf(branded.copy(email = personal.email), personal); login()
        assertEquals(2, accounts.saved.size)
        manager.setUsedAccount(accounts.saved.single { it.pageId == null }); assertEquals("", fake.page.value)
        manager.setUsedAccount(accounts.saved.single { it.pageId == branded.pageId }); assertEquals(branded.pageId, fake.page.value)
        assertEquals(personal.email, profileIdentifier(accounts.saved.single { it.isUsed }.email))
    }
    @Test fun refreshingLegacyBrandIdentityKeepsChoiceWithoutDuplicateVisibleProfiles() = runBlocking {
        accounts.saved.add(GoogleAccountEntity(email = branded.email, name = branded.name, pageId = branded.pageId, cache = "fixture", isUsed = true))
        login(); assertEquals(branded.pageId, fake.page.value)
        assertEquals(2, com.maxrave.simpmusic.wear.auth.uniqueAccountProfiles(accounts.saved).size)
        assertEquals(1, accounts.saved.count { it.isUsed })
    }
    @Test fun pendingSelectionDoesNotBecomeFirstAccountOnStartup() = runBlocking {
        login(); assertFalse(manager.restoreUsedAccountIfNeeded()); assertFalse(manager.bootstrapSessionAtStartup())
        assertEquals(DataStoreManager.FALSE, fake.logged.value)
    }
    @Test fun singleProfileCanCompleteLogin() = runBlocking {
        accounts.profiles = listOf(personal); login(); assertEquals(DataStoreManager.TRUE, fake.logged.value)
        assertEquals(personal.email, accounts.saved.single { it.isUsed }.email)
    }
    @Test fun failedLookupKeepsWorkingSession() = runBlocking {
        accounts.profiles = listOf(personal); login(); val before = fake.cookie.value
        accounts.profiles = emptyList(); assertFalse(manager.addAccountFromCookie("SAPISID=another-fixture"))
        assertEquals(before, fake.cookie.value); assertEquals(DataStoreManager.TRUE, fake.logged.value)
    }
    @Test fun lookupCancellationKeepsWorkingSession() = runBlocking {
        accounts.profiles = listOf(personal); login(); accounts.cancel = true
        try { manager.addAccountFromCookie("SAPISID=cancelled-fixture"); fail("Expected cancellation") } catch (_: CancellationException) { }
        assertEquals(DataStoreManager.TRUE, fake.logged.value); assertEquals(personal.email, accounts.saved.single { it.isUsed }.email)
    }
    @Test fun ambiguousLegacyAccountsAreNotRestoredArbitrarily() = runBlocking {
        login(); fake.put(KEY_WEAR_PROFILE_SELECTION_REQUIRED, DataStoreManager.FALSE)
        assertFalse(manager.restoreUsedAccountIfNeeded()); assertEquals(DataStoreManager.TRUE, fake.value(KEY_WEAR_PROFILE_SELECTION_REQUIRED))
    }
    @Test fun qualitySettingRoundTripsThroughDownloadController() = runBlocking {
        val controller = WatchDownloads(context)
        val result = controller.action(JSONObject().put("action", "quality").put("quality", "low"))
        assertEquals("low", result.getString("quality")); assertEquals("low", WatchDownloads(context).status().getString("quality"))
    }
    @Test fun invalidQualityCannotChangeSavedPreference() = runBlocking {
        val controller = WatchDownloads(context)
        controller.action(JSONObject().put("action", "quality").put("quality", "standard"))
        try { controller.action(JSONObject().put("action", "quality").put("quality", "invalid")); fail("Expected validation") } catch (_: IllegalStateException) { }
        assertEquals("standard", controller.status().getString("quality"))
    }

    private fun store(installed: String = "0.4.0-beta.1", canUseNetwork: () -> Boolean = { true }) = AppUpdateStore(context, installed, 47, ReleaseApp.WATCH,
        ReleaseTransport { url, etag ->
            requests++; if (failNetwork) error("Fixture failure")
            if (etag == "fixture-etag" && reuseList) return@ReleaseTransport ReleaseHttpResponse(304)
            val tag = "v$release"; val name = "SimpMusic-WearOS-$release-armeabi-v7a.apk"
            if (url == "${ForkReleases.API_URL}?per_page=10") ReleaseHttpResponse(200, JSONArray().put(JSONObject()
                .put("tag_name", tag).put("html_url", "${ForkReleases.PAGE_URL}/tag/$tag").put("prerelease", true)
                .put("draft", false).put("assets", JSONArray().put(JSONObject().put("name", name)).put(JSONObject()
                    .put("name", "release-manifest.json").put("browser_download_url", "${ForkReleases.PAGE_URL}/download/$tag/release-manifest.json")))).toString(), "fixture-etag")
            else { assertEquals("${ForkReleases.PAGE_URL}/download/$tag/release-manifest.json", url)
                ReleaseHttpResponse(200, JSONObject().put("package", "io.github.rahyan.simpmusicwear").put("version_name", release)
                    .put("version_code", releaseCode).put("source_dirty", false).put("test_only", false)
                    .put("artifacts", JSONObject().put(name, JSONObject().put("bytes", 1000).put("sha256", "a".repeat(64)))).toString()) }
        }, { time }, canUseNetwork)
    private var reuseList = false

    @Test fun switchingChannelsReusesTheListButNeverTheWrongPrompt() = runBlocking {
        val stable = store("0.4.1")
        assertFalse(stable.includeBetas())
        assertNull(stable.check().update)
        assertEquals(1, requests)
        reuseList = true
        stable.setIncludeBetas(true)
        assertNotNull(store("0.4.1").automaticCheck())
        assertEquals(3, requests)
        stable.setIncludeBetas(false)
        assertNull(stable.check().update)
        assertNull(store("0.4.1").automaticCheck())
        assertEquals(4, requests)
    }

    @Test fun upgradeDoesNotInheritThePreviousBetaPrompt() = runBlocking {
        assertNotNull(store().automaticCheck())
        assertNull(store("0.4.1").automaticCheck())
        assertEquals(3, requests)
    }

    @Test fun unavailableNumericRouteFallsBackOnceAndRateLimitsDoNotRetry() = runBlocking {
        val calls = mutableListOf<String>()
        var status = 404
        val update = AppUpdateStore(context, "0.4.1", 49, ReleaseApp.WATCH,
            ReleaseTransport { url, _ ->
                calls += url
                if (url.startsWith(ForkReleases.API_URL)) ReleaseHttpResponse(status) else ReleaseHttpResponse(200, "[]")
            }, { time })
        assertNull(update.check().error)
        assertEquals(listOf("${ForkReleases.API_URL}?per_page=10", "${ForkReleases.NAMED_API_URL}?per_page=10"), calls)
        status = 429
        time += 90_000
        assertNotNull(update.check().error)
        assertEquals(3, calls.size)
    }
    @Test fun automaticUpdateUsesDailyCacheAcrossStoreInstances() = runBlocking {
        assertNotNull(store().automaticCheck()); assertEquals(2, requests)
        assertNotNull(store().automaticCheck()); assertEquals(2, requests)
        time += 86_400_001; assertNotNull(store().automaticCheck()); assertEquals(4, requests)
    }
    @Test fun skipReleaseDoesNotSuppressFollowingRelease() = runBlocking {
        val first = store().automaticCheck()!!; store().skip(first); assertNull(store().automaticCheck())
        release = "9.0.0-beta.2"; releaseCode++; time += 86_400_001
        assertEquals(release, store().automaticCheck()!!.version)
    }
    @Test fun laterSnoozesWithoutDisablingChecks() = runBlocking {
        assertNotNull(store().automaticCheck()); store().later(); assertNull(store().automaticCheck())
        assertTrue(store().automaticEnabled()); time += 86_400_001; assertNotNull(store().automaticCheck())
    }
    @Test fun manualCheckStillWorksWithAutomaticDisabledAndSkipped() = runBlocking {
        store().setAutomatic(false); assertNull(store().automaticCheck()); assertEquals(0, requests)
        val found = store().check().update!!; store().skip(found)
        assertNotNull(store().check().update); assertFalse(store().automaticEnabled())
    }
    @Test fun offlineUpdateMakesNoNetworkRequest() = runBlocking {
        assertNull(store { false }.automaticCheck()); assertNotNull(store { false }.check().error); assertEquals(0, requests)
    }
    @Test fun failedAutomaticCheckBacksOffAndCanRetryLater() = runBlocking {
        failNetwork = true; assertNull(store().automaticCheck()); assertEquals(1, requests)
        assertNull(store().automaticCheck()); assertEquals(1, requests)
        failNetwork = false; time += 3_600_001; assertNotNull(store().automaticCheck()); assertEquals(3, requests)
    }
    @Test fun realPlayerGainFillsNativeVolumeGapAndUsesFivePercentSteps() = runBlocking {
        withContext(Dispatchers.Main) {
            val app = context.applicationContext as WearSimpMusicApplication
            val player = GlobalContext.get().get<com.maxrave.domain.mediaservice.handler.MediaPlayerHandler>().player
            player.pause()
            val volume = app.watchVolume; val before = volume.snapshot()
            val audio = context.getSystemService(AudioManager::class.java)
            try {
                volume.setStep(5)
                val middle = volume.setPercent(50)
                assertEquals(50, middle.percent)
                assertEquals(middle.gain, player.volume, .0001f)
                if (middle.nativeMaximum == 15) { assertEquals(8, middle.nativeIndex); assertTrue(middle.gain < 1f) }
                assertEquals(55, volume.adjust(1).percent)
                assertEquals(50, volume.adjust(-1).percent)
                val details = JSONObject().put("nativeMaximum", middle.nativeMaximum).put("nativeIndexAt50", middle.nativeIndex)
                    .put("gainAt50", middle.gain).put("effectivePercent", middle.percent).put("up", 55).put("down", 50)
                java.io.File(context.filesDir, "feedback-volume.json").writeText(details.toString(2))
            } finally {
                volume.setStep(before.step); volume.setPercent(before.percent)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, before.nativeIndex, 0); volume.snapshot()
            }
        }
    }
    @Test fun externalSystemVolumeChangeRebasesFineControl() = runBlocking {
        withContext(Dispatchers.Main) {
            val app = context.applicationContext as WearSimpMusicApplication
            val player = GlobalContext.get().get<com.maxrave.domain.mediaservice.handler.MediaPlayerHandler>().player
            player.pause()
            val volume = app.watchVolume; val before = volume.snapshot()
            val audio = context.getSystemService(AudioManager::class.java)
            try {
                volume.setStep(5); volume.setPercent(50)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                assertEquals(0, volume.snapshot().percent); assertEquals(1f, player.volume, .0001f)
            } finally {
                volume.setStep(before.step); volume.setPercent(before.percent)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, before.nativeIndex, 0); volume.snapshot()
            }
        }
    }

    @Test fun partialDownloadCannotPrependAnotherEncodingToAStream() = withPlaybackCaches { saved, streamed ->
        cacheBytes(saved, "fixture-song", "OPUS".toByteArray(), 12)
        val expected = "AAC-complete".toByteArray()
        val factory = com.maxrave.media3.service.WatchPlaybackCache.factory(saved, streamed,
            androidx.media3.datasource.DataSource.Factory { androidx.media3.datasource.ByteArrayDataSource(expected) })
        assertArrayEquals(expected, readCached(factory, "https://fixture.invalid/audio?itag=140&lmt=1"))
        assertEquals(4L, saved.getCachedBytes("fixture-song", 0, 12))
    }

    @Test fun unfinishedLegacyDownloadCannotAppendAnUnverifiedEncoding() = runBlocking {
        assertFalse(WatchOfflinePolicy.enabled)
        val handler = withContext(Dispatchers.Main) { GlobalContext.get().get<com.maxrave.domain.mediaservice.handler.DownloadHandler>() }
        val cache = handler.javaClass.getDeclaredField("downloadCache").apply { isAccessible = true }.get(handler) as androidx.media3.datasource.cache.SimpleCache
        val factory = handler.javaClass.getDeclaredField("dataSourceFactory").apply { isAccessible = true }.get(handler) as androidx.media3.datasource.DataSource.Factory
        val id = "feedback-unpinned-${java.util.UUID.randomUUID()}"
        try {
            withContext(Dispatchers.IO) {
                cacheBytes(cache, id, "OLD!".toByteArray(), 12)
                val source = factory.createDataSource()
                try {
                    source.open(androidx.media3.datasource.DataSpec.Builder().setUri(id).setKey(id).setPosition(4).build())
                    fail("Unverified partial bytes must fail before any source lookup")
                } catch (expected: java.io.IOException) { assertTrue(expected.message.orEmpty().contains("needs to restart")) }
                finally { source.close() }
                assertEquals(4L, cache.getCachedBytes(id, 0, 12))
            }
        } finally { withContext(Dispatchers.IO) { cache.removeResource(id) } }
    }

    @Test fun completeDownloadStillPlaysWithoutAnUpstreamRequest() = withPlaybackCaches { saved, streamed ->
        val expected = "saved-audio".toByteArray()
        cacheBytes(saved, "fixture-song", expected, expected.size.toLong())
        val factory = com.maxrave.media3.service.WatchPlaybackCache.factory(saved, streamed,
            androidx.media3.datasource.DataSource.Factory { countedSource(expected) { error("A complete download must not use the network") } })
        assertArrayEquals(expected, readCached(factory, "https://fixture.invalid/audio?itag=140&lmt=1"))
    }

    @Test fun streamCacheSeparatesEncodingsAndFileRevisions() = withPlaybackCaches { saved, streamed ->
        var body = "opus-content".toByteArray(); var requests = 0
        val factory = com.maxrave.media3.service.WatchPlaybackCache.factory(saved, streamed,
            androidx.media3.datasource.DataSource.Factory { countedSource(body) { requests++ } })
        val opus = "https://fixture.invalid/audio?itag=251&lmt=1&expire=10"
        assertArrayEquals(body, readCached(factory, opus))
        body = "aac-content".toByteArray()
        assertArrayEquals(body, readCached(factory, "https://fixture.invalid/audio?itag=140&lmt=1"))
        body = "new-revision".toByteArray()
        assertArrayEquals(body, readCached(factory, "https://fixture.invalid/audio?itag=140&lmt=2"))
        val before = requests
        assertArrayEquals("opus-content".toByteArray(), readCached(factory, opus.replace("expire=10", "expire=20")))
        assertEquals(before, requests)
    }

    private fun withPlaybackCaches(block: (androidx.media3.datasource.cache.SimpleCache, androidx.media3.datasource.cache.SimpleCache) -> Unit) {
        val folder = java.io.File(context.cacheDir, "feedback-cache-${java.util.UUID.randomUUID()}")
        val database = androidx.media3.database.StandaloneDatabaseProvider(context)
        val saved = androidx.media3.datasource.cache.SimpleCache(java.io.File(folder, "saved"), androidx.media3.datasource.cache.NoOpCacheEvictor(), database)
        val streamed = androidx.media3.datasource.cache.SimpleCache(java.io.File(folder, "streamed"), androidx.media3.datasource.cache.NoOpCacheEvictor(), database)
        try { block(saved, streamed) } finally { saved.release(); streamed.release(); database.close(); folder.deleteRecursively() }
    }

    private fun cacheBytes(cache: androidx.media3.datasource.cache.SimpleCache, key: String, bytes: ByteArray, length: Long) {
        val hole = cache.startReadWrite(key, 0, length)
        val sink = androidx.media3.datasource.cache.CacheDataSink.Factory().setCache(cache).createDataSink()
        sink.open(androidx.media3.datasource.DataSpec.Builder().setUri("https://fixture.invalid").setKey(key).setLength(bytes.size.toLong()).build())
        try { sink.write(bytes, 0, bytes.size) } finally { sink.close(); cache.releaseHoleSpan(hole) }
        val metadata = androidx.media3.datasource.cache.ContentMetadataMutations()
        androidx.media3.datasource.cache.ContentMetadataMutations.setContentLength(metadata, length)
        cache.applyContentMetadataMutations(key, metadata)
    }

    private fun readCached(factory: androidx.media3.datasource.DataSource.Factory, url: String): ByteArray {
        val source = factory.createDataSource(); val result = java.io.ByteArrayOutputStream()
        try {
            source.open(androidx.media3.datasource.DataSpec.Builder().setUri(url).setKey("fixture-song").build())
            val buffer = ByteArray(128)
            while (true) { val count = source.read(buffer, 0, buffer.size); if (count < 0) break; result.write(buffer, 0, count) }
        } finally { source.close() }
        return result.toByteArray()
    }

    private fun countedSource(bytes: ByteArray, onOpen: () -> Unit): androidx.media3.datasource.DataSource {
        val source = androidx.media3.datasource.ByteArrayDataSource(bytes)
        return object : androidx.media3.datasource.DataSource by source {
            override fun open(spec: androidx.media3.datasource.DataSpec): Long { onOpen(); return source.open(spec) }
        }
    }

    private class Store {
        val cookie = MutableStateFlow(""); val page = MutableStateFlow(""); val logged = MutableStateFlow(DataStoreManager.FALSE)
        private val values = mutableMapOf<String, MutableStateFlow<String?>>()
        fun value(key: String) = values[key]?.value
        fun put(key: String, value: String) { values.getOrPut(key) { MutableStateFlow(null) }.value = value }
        val store = Proxy.newProxyInstance(DataStoreManager::class.java.classLoader, arrayOf(DataStoreManager::class.java)) { _, method, args ->
            when (method.name) {
                "getCookie" -> cookie; "getPageId" -> page; "getLoggedIn" -> logged
                "getString" -> values.getOrPut(args!![0] as String) { MutableStateFlow(null) }
                "putString" -> { put(args!![0] as String, args[1] as String); Unit }
                "setCookie" -> { cookie.value = args!![0] as String; page.value = (args[1] as? String).orEmpty(); Unit }
                "setLoggedIn" -> { logged.value = if (args!![0] as Boolean) DataStoreManager.TRUE else DataStoreManager.FALSE; Unit }
                else -> error("Unexpected preference method: ${method.name}")
            }
        } as DataStoreManager
    }
    private class Accounts(var profiles: List<AccountInfo>) : AccountRepository {
        val saved = mutableListOf<GoogleAccountEntity>(); var cancel = false
        override fun getAccountInfo(cookie: String): Flow<List<AccountInfo>> = flow { if (cancel) throw CancellationException(); emit(profiles) }
        override fun getYouTubeCookie(): String? = null
        override fun insertGoogleAccount(googleAccountEntity: GoogleAccountEntity): Flow<Long> = flow {
            saved.removeAll { it.email == googleAccountEntity.email }; saved.add(googleAccountEntity); emit(1L)
        }
        override fun getGoogleAccounts(): Flow<List<GoogleAccountEntity>?> = flowOf(saved.toList())
        override fun getUsedGoogleAccount(): Flow<GoogleAccountEntity?> = flowOf(saved.firstOrNull { it.isUsed })
        override suspend fun deleteGoogleAccount(email: String) { saved.removeAll { it.email == email } }
        override fun updateGoogleAccountUsed(email: String, isUsed: Boolean): Flow<Int> = flow {
            saved.replaceAll { if (it.email == email) it.copy(isUsed = isUsed) else it }; emit(1)
        }
    }
}
