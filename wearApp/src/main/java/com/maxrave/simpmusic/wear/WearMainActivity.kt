package com.maxrave.simpmusic.wear

import android.os.Bundle
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.maxrave.common.Config
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.simpmusic.wear.tile.SimpMusicTileService
import com.maxrave.simpmusic.wear.ui.WearAppRoot
import com.maxrave.simpmusic.wear.ui.theme.WearTheme
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

class WearMainActivity : ComponentActivity() {
    private val mediaPlayerHandler: MediaPlayerHandler by inject()
    private var readyHandler by androidx.compose.runtime.mutableStateOf<MediaPlayerHandler?>(null)
    private var startupFailed by androidx.compose.runtime.mutableStateOf(false)
    private var startupJob: kotlinx.coroutines.Job? = null

    private val debugVideoId: String?
        get() = intent?.getStringExtra(EXTRA_DEBUG_VIDEO_ID)

    private var didDebugAutoplay = false
    private var pendingTileAction: String? = null
    private var normalLaunch by androidx.compose.runtime.mutableStateOf(false)
    private var tileRoute by androidx.compose.runtime.mutableStateOf<String?>(null)

    private var shouldUnbind = false
    private val serviceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                service: IBinder?,
            ) {
                mediaPlayerHandler.setActivitySession(this@WearMainActivity, WearMainActivity::class.java, service)
                Log.w("WearMainActivity", "onServiceConnected")
                maybeDebugAutoplay()
                dispatchPendingTileAction()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                Log.w("WearMainActivity", "onServiceDisconnected")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        normalLaunch = savedInstanceState?.getBoolean(STATE_NORMAL_LAUNCH) ?: isNormalLaunch(intent)
        consumeTileActionFromIntent(intent)
        preparePlayback()
        setContent {
            WearTheme {
                val handler = readyHandler
                if (handler != null) {
                    WearAppRoot(mediaPlayerHandler = handler, requestedRoute = tileRoute, normalLaunch = normalLaunch,
                        onRouteHandled = { tileRoute = null })
                } else {
                    com.maxrave.simpmusic.wear.ui.components.WearStartupState(startupFailed, ::preparePlayback)
                }
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun preparePlayback() {
        if (startupJob?.isActive == true) return
        startupFailed = false
        startupJob = lifecycleScope.launch {
            try {
                (application as WearSimpMusicApplication).preparePlaybackCaches()
                try { (application as WearSimpMusicApplication).restoreDownloadService() }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { Log.w("WearMainActivity", "Pending downloads will retry when the app can start their service") }
                val handler = mediaPlayerHandler
                com.maxrave.media3.service.PlaybackServiceConnection.get(applicationContext).ensureConnected()
                readyHandler = handler
                lifecycleScope.launch {
                    try { com.maxrave.simpmusic.wear.offline.OfflineMode(applicationContext).refreshReady() }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { Log.w("WearMainActivity", "Saved music details will retry on the next library refresh") }
                }
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) bindPlayback()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                startupFailed = true
            }
        }
    }

    private fun bindPlayback() {
        if (shouldUnbind || readyHandler == null) return
        mediaPlayerHandler.startMediaService(this, serviceConnection)
        shouldUnbind = true
        maybeDebugAutoplay()
        dispatchPendingTileAction()
    }

    private fun maybeDebugAutoplay() {
        if (readyHandler == null) return
        if (!BuildConfig.DEBUG) return
        val videoId = debugVideoId?.trim().orEmpty()
        if (videoId.isBlank()) return
        if (didDebugAutoplay) return
        didDebugAutoplay = true

        // Useful for reproducing playback issues via ADB without UI interactions:
        // adb shell am start -n io.github.rahyan.simpmusicwear.dev/com.maxrave.simpmusic.wear.WearMainActivity --es debug_video_id <id>
        lifecycleScope.launch {
            // Give DI/service binding a moment; loadMediaItem is still safe if the service is not
            // fully connected yet (we mainly want logs and extraction behavior).
            kotlinx.coroutines.delay(1500)
            mediaPlayerHandler.loadMediaItem(
                anyTrack =
                    Track(
                        album = null,
                        artists = null,
                        duration = null,
                        durationSeconds = null,
                        isAvailable = true,
                        isExplicit = false,
                        likeStatus = null,
                        thumbnails = null,
                        title = intent?.getStringExtra(EXTRA_DEBUG_TITLE) ?: "Debug Track",
                        videoId = videoId,
                        videoType = null,
                        category = null,
                        feedbackTokens = null,
                        resultType = null,
                        year = null,
                    ),
                type = Config.SONG_CLICK,
                index = null,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        com.maxrave.common.WatchPlaybackWork.activityVisible = true
        bindPlayback()
    }

    override fun onStop() {
        com.maxrave.common.WatchPlaybackWork.activityVisible = false
        super.onStop()
        // WearOS can stop activities aggressively (screen off, ambient, etc).
        // If we unbind here and `startService` was blocked, we can inadvertently kill playback.
    }

    override fun onDestroy() {
        if (shouldUnbind) {
            runCatching { unbindService(serviceConnection) }
            shouldUnbind = false
        }
        super.onDestroy()
    }

    // Tile actions are consumed before the UI starts. Keep the entry point across recreation.
    private fun isNormalLaunch(source: Intent) =
        (source.action == null || source.action == Intent.ACTION_MAIN) &&
            !source.hasExtra(SimpMusicTileService.EXTRA_TILE_ACTION) && !source.hasExtra(EXTRA_DEBUG_VIDEO_ID)

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_NORMAL_LAUNCH, normalLaunch)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        normalLaunch = isNormalLaunch(intent)
        consumeTileActionFromIntent(intent)
        // Allow repeated ADB launches with different extras to trigger again.
        didDebugAutoplay = false
        maybeDebugAutoplay()
        dispatchPendingTileAction()
    }

    private fun consumeTileActionFromIntent(sourceIntent: Intent?) {
        val action = sourceIntent?.getStringExtra(SimpMusicTileService.EXTRA_TILE_ACTION).orEmpty()
        if (action.isBlank()) return
        sourceIntent?.removeExtra(SimpMusicTileService.EXTRA_TILE_ACTION)
        if (action == SimpMusicTileService.ACTION_OPEN) {
            tileRoute = "now_playing"
        } else pendingTileAction = action
    }

    private fun dispatchPendingTileAction() {
        if (readyHandler == null) return
        val tileAction = pendingTileAction ?: return
        pendingTileAction = null
        lifecycleScope.launch {
            when (tileAction) {
                SimpMusicTileService.ACTION_PLAY_PAUSE, SimpMusicTileService.ACTION_NEXT, SimpMusicTileService.ACTION_PREVIOUS -> {
                    tileRoute = "now_playing"
                    try { (application as WearSimpMusicApplication).phonePlayer.transport(tileAction) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { android.widget.Toast.makeText(this@WearMainActivity, "Couldn’t reach the selected player. Check your phone’s connection.", android.widget.Toast.LENGTH_LONG).show() }
                }
                SimpMusicTileService.ACTION_OFFLINE -> {
                    try {
                        com.maxrave.simpmusic.wear.offline.OfflineQueue(applicationContext).play(mediaPlayerHandler)
                        tileRoute = "now_playing"
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { tileRoute = "downloads" }
                }
                else -> if (tileAction.startsWith("shortcut:")) {
                    try {
                        val slot = tileAction.removePrefix("shortcut:").toInt()
                        val item = com.maxrave.simpmusic.wear.tile.MusicShortcuts(applicationContext).get(slot)
                            ?: error("Pin music from the companion’s Library page first.")
                        com.maxrave.simpmusic.wear.wearable.WatchCatalog(applicationContext).command(item, com.maxrave.common.CatalogCommand.PLAY)
                        tileRoute = "now_playing"
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        android.widget.Toast.makeText(applicationContext, error.message?.take(160) ?: "Couldn’t open this shortcut.", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private companion object {
        const val STATE_NORMAL_LAUNCH = "normal_launch"
        private const val EXTRA_DEBUG_VIDEO_ID = "debug_video_id"
        private const val EXTRA_DEBUG_TITLE = "debug_title"
    }
}
