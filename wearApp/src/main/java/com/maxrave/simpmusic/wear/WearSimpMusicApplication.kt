package com.maxrave.simpmusic.wear

import android.app.Application
import com.maxrave.data.di.loader.loadAllModules
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.domain.repository.CommonRepository
import com.maxrave.simpmusic.wear.auth.WearAccountManager
import com.maxrave.simpmusic.wear.net.ProcessNetworkBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import com.maxrave.logger.Logger
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin

/**
 * Wear entrypoint.
 *
 * We keep this separate from the phone app Application so we don’t inherit
 * phone-specific crash/restart wiring or UI assumptions.
 */
class WearSimpMusicApplication : Application(), coil3.SingletonImageLoader.Factory, com.maxrave.common.GuestAssistPreference {
    override suspend fun bluetoothHelpEnabled(): Boolean {
        val settings: DataStoreManager = GlobalContext.get().get()
        return settings.getString(com.maxrave.common.WatchSetting.BT_ASSIST.key).first() == DataStoreManager.TRUE
    }

    override fun newImageLoader(context: android.content.Context): coil3.ImageLoader =
        coil3.ImageLoader.Builder(context).components {
            add(object : coil3.intercept.Interceptor {
                override suspend fun intercept(chain: coil3.intercept.Interceptor.Chain): coil3.request.ImageResult {
                    val request = if (com.maxrave.common.WatchOfflinePolicy.enabled)
                        chain.request.newBuilder().networkCachePolicy(coil3.request.CachePolicy.DISABLED).build()
                    else chain.request
                    return chain.withRequest(request).proceed()
                }
            })
        }.build()

    private val _sessionReady = MutableStateFlow(false)
    val sessionReady: StateFlow<Boolean> = _sessionReady
    private var networkBinder: ProcessNetworkBinder? = null
    val playbackSurfaces by lazy { WearPlaybackSurfaces(this) }
    val watchVolume by lazy { WatchVolume(this) }
    val phonePlayer by lazy { com.maxrave.simpmusic.wear.wearable.WatchPhonePlayback(this) }
    @Volatile var playbackHandler: com.maxrave.domain.mediaservice.handler.MediaPlayerHandler? = null
        private set
    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var offlineScheduling: kotlinx.coroutines.Job? = null
        private set
    private val cachePreparation = Mutex()

    suspend fun preparePlaybackCaches() = cachePreparation.withLock {
        withContext(Dispatchers.IO) { GlobalContext.get().get<com.maxrave.domain.repository.CacheRepository>(); Unit }
    }

    /** Reconcile saved pause intent before restarting Media3's service after a process interruption. */
    internal suspend fun restoreDownloadService() {
        preparePlaybackCaches()
        val mode = com.maxrave.simpmusic.wear.offline.OfflineMode(this)
        if (mode.enabled()) {
            mode.refreshReady()
            withContext(Dispatchers.Main.immediate) { GlobalContext.get().get<com.maxrave.domain.mediaservice.handler.DownloadHandler>() }.setDownloadsSuspended(true)
            mode.pruneQueue()
            return
        }
        val downloads = withContext(Dispatchers.Main.immediate) { GlobalContext.get().get<com.maxrave.domain.mediaservice.handler.DownloadHandler>() }
        val pending = downloads.audioDownloadInventory().filterValues {
            it.state in com.maxrave.simpmusic.wear.offline.activeDownloadStates
        }.keys + mode.pendingIds()
        if (pending.isEmpty()) { mode.finishResuming(downloads); return }
        com.maxrave.simpmusic.wear.offline.OfflineQueue(this).reconcilePausedRequests(pending)
        com.maxrave.simpmusic.wear.offline.OfflinePlaylists(this).reconcilePausedRequests(pending)
        mode.finishResuming(downloads)
        downloads.resumePendingDownloads()
    }

    override fun onCreate() {
        super.onCreate()
        com.maxrave.simpmusic.wear.offline.OfflineMode(this).initialize()
        Logger.configure(java.io.File(filesDir, "diagnostics"), BuildConfig.DEBUG)

        val localMembership = com.maxrave.simpmusic.wear.wearable.WatchLocalMembership(this)
        com.maxrave.common.LocalLibraryEdits.listener = localMembership::record

        // Prefer validated Wi-Fi when available to avoid YouTube signed URL 403s caused by
        // network path/IP mismatch (Wi-Fi vs phone-proxied Bluetooth).
        networkBinder = ProcessNetworkBinder(this).also { it.start() }

        startKoin {
            androidContext(this@WearSimpMusicApplication)
            loadAllModules(
                onMediaItemChanged = { playbackSurfaces.onMediaItemChanged(it) },
                onPlayingChanged = { _, playing ->
                    playbackSurfaces.onPlayingChanged(playing)
                    if (playing) phonePlayer.localPlaybackStarted()
                },
                onPlaybackCreated = { playbackHandler = it; watchVolume.attach(it.player) },
            )
        }
        startupScope.launch {
            val settings: DataStoreManager = GlobalContext.get().get()
            settings.getString(com.maxrave.common.WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS).distinctUntilChanged().collect {
                playbackSurfaces.selectPhone(it == DataStoreManager.TRUE)
            }
        }
        startupScope.launch {
            val settings: DataStoreManager = GlobalContext.get().get()
            if (settings.getString(com.maxrave.simpmusic.wear.ui.theme.KEY_WEAR_ACCENT_PRESET).first() == "phone") {
                refreshPhonePalette(this@WearSimpMusicApplication, settings)
            }
        }
        val offlinePlaylists = com.maxrave.simpmusic.wear.offline.OfflinePlaylists(this)
        val offlineQueue = com.maxrave.simpmusic.wear.offline.OfflineQueue(this)
        com.maxrave.common.WatchOfflineDownloadEvents.onManualDownload = {
            offlinePlaylists.manualDownload(it)
            offlineQueue.manualDownload(it)
        }
        com.maxrave.common.WatchOfflineDownloadEvents.onPolicyChanged = {
            offlinePlaylists.requestRefresh()
            offlineQueue.ensureScheduled(replace = true)
        }
        offlineScheduling = startupScope.launch {
            try {
                offlinePlaylists.ensureScheduled()
                offlineQueue.ensureScheduled()
                com.maxrave.simpmusic.wear.offline.OfflineMixes(this@WearSimpMusicApplication).schedule(false)
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { Logger.w("OfflinePlaylists", "Could not restore the refresh schedule") }
        }
        startupScope.launch {
            // Startup restore reads local account state only; it does not validate against YouTube.
            runCatching {
                val koin = GlobalContext.get()
                val dataStoreManager: DataStoreManager = koin.get()
                val accountRepository: AccountRepository = koin.get()
                val commonRepository: CommonRepository = koin.get()

                withTimeout(8_000) {
                    WearAccountManager(context = applicationContext, dataStoreManager = dataStoreManager,
                        accountRepository = accountRepository, commonRepository = commonRepository).bootstrapSessionAtStartup()
                }
            }.onFailure {
                Logger.w("WearStartup", "Account restore unavailable; opening guest library.")
            }
            _sessionReady.value = true
        }
    }

    override fun onTerminate() {
        networkBinder?.stop()
        networkBinder = null
        super.onTerminate()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            com.maxrave.simpmusic.wear.offline.OfflinePlaylists.trimMemory()
            com.maxrave.simpmusic.wear.offline.OfflineQueue.trimMemory()
        }
    }
}
