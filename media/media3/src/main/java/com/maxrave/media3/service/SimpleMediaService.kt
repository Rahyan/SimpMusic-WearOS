package com.maxrave.media3.service

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.maxrave.common.Config
import com.maxrave.common.MEDIA_NOTIFICATION
import com.maxrave.common.R
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.logger.Logger
import com.maxrave.media3.utils.CoilBitmapLoader
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named

@UnstableApi
internal class SimpleMediaService :
    MediaLibraryService(),
    KoinComponent {
    private val player: ExoPlayer by inject<ExoPlayer>(named(Config.MAIN_PLAYER))
    private val coilBitmapLoader: CoilBitmapLoader by inject<CoilBitmapLoader>()

    private var mediaSession: MediaLibrarySession? = null

    private val simpleMediaSessionCallback: MediaLibrarySession.Callback by inject<MediaLibrarySession.Callback>()

    private val simpleMediaServiceHandler: MediaPlayerHandler by inject<MediaPlayerHandler>()

    private val binder = MusicBinder()
    private val notificationDismissals = NotificationDismissalScope()
    private val dismissalTransitions = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            notificationDismissals.onMediaItemTransition()
        }
        override fun onPlaybackStateChanged(playbackState: Int) {
            notificationDismissals.onPlaybackStateChanged(playbackState)
        }
    }

    inner class MusicBinder : Binder() {
        val service: SimpleMediaService
            get() = this@SimpleMediaService

        fun setActivitySession(
            context: Context,
            activity: Class<out Activity>,
        ) {
            mediaSession?.setSessionActivity(
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, activity),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        Logger.w("Service", "Simple Media Service Bound")
        return super.onBind(intent) ?: binder
    }

    @UnstableApi
    override fun onCreate() {
        super.onCreate()
        (application as? MediaServiceBootstrap)?.initializePlayback()
        current = this
        notificationDismissals.onPlaybackStateChanged(player.playbackState)
        player.addListener(dismissalTransitions)
        setListener(object : androidx.media3.session.MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                player.pause()
                PlaybackServiceConnection.get(this@SimpleMediaService).reportBackgroundStartBlocked()
            }
        })
        Logger.w("Service", "Simple Media Service Created")
        setMediaNotificationProvider(ScopedMediaNotificationProvider(
            this,
            DefaultMediaNotificationProvider(
                this,
                { MEDIA_NOTIFICATION.NOTIFICATION_ID },
                MEDIA_NOTIFICATION.NOTIFICATION_CHANNEL_ID,
                R.string.notification_channel_name,
            ).apply {
                setSmallIcon(R.drawable.mono)
            },
        ) { notificationDismissals.token(simpleMediaServiceHandler.queueEpoch) })

        mediaSession =
            provideMediaLibrarySession(
                this,
                player,
                simpleMediaSessionCallback,
            )
        packageManager.getLaunchIntentForPackage(packageName)?.let { launchIntent ->
            // Launcher aliases can change with the companion palette. A media notification
            // must keep targeting the real, permanently enabled player activity.
            packageManager.resolveActivity(launchIntent, 0)?.activityInfo?.targetActivity?.let { target ->
                launchIntent.component = android.content.ComponentName(packageName, target)
            }
            if (applicationContext is com.maxrave.common.EmbeddedPlaybackClient) {
                launchIntent.action = Intent.ACTION_VIEW
                launchIntent.data = android.net.Uri.parse("simpmusicwear://player/phone")
            }
            mediaSession?.setSessionActivity(PendingIntent.getActivity(this, 0, launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
    }

    @UnstableApi
    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        Logger.w("Service", "Simple Media Service Received Action: ${intent?.action}")
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON) {
            // Keep diagnostics limited to control codes; media intents may carry private data.
            val event = runCatching {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            }.getOrNull()
            val dismissed = runCatching {
                intent.getBooleanExtra(MediaNotification.NOTIFICATION_DISMISSED_EVENT_KEY, false)
            }.getOrDefault(false)
            Logger.w("Service", "Media button: keyCode=${event?.keyCode}, keyAction=${event?.action}, notificationDismissed=$dismissed")
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    @UnstableApi
    override fun onUpdateNotification(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ) {
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    @UnstableApi
    override fun onDestroy() {
        player.removeListener(dismissalTransitions)
        // Ensure the session is released so the service can be recreated in the same process.
        // Otherwise Media3 throws: "Session ID must be unique".
        runCatching {
            mediaSession?.release()
        }
        mediaSession = null

        if (current === this) current = null
        super.onDestroy()
        Logger.w("Service", "Simple Media Service Destroyed")
    }

    override fun onTrimMemory(level: Int) {
        Logger.w("Service", "Simple Media Service Trim Memory Level: $level")
        simpleMediaServiceHandler.mayBeSaveRecentSong()
    }

    @UnstableApi
    override fun onTaskRemoved(rootIntent: Intent?) {
        Logger.w("Service", "Simple Media Service Task Removed")
        if (simpleMediaServiceHandler.shouldReleaseOnTaskRemoved()) {
            // Player/handler are process singletons also used by the UI and download workers.
            // Keep them reusable when the task is opened again; never kill unrelated work.
            simpleMediaServiceHandler.mayBeSaveRecentSong()
            simpleMediaServiceHandler.mayBeSavePlaybackState()
            player.pause()
            player.stop()
            stopSelf()
        } else {
            super.onTaskRemoved(rootIntent)
        }
    }

    companion object { internal var current: SimpleMediaService? = null; private set }

    // Can't inject by Koin because it depend on service
    @UnstableApi
    private fun provideMediaLibrarySession(
        service: MediaLibraryService,
        player: ExoPlayer,
        callback: MediaLibrarySession.Callback,
    ): MediaLibrarySession {
        val scopedCallback = object : MediaLibrarySession.Callback by callback {
            override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
                val event = runCatching {
                    IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                }.getOrNull()
                val dismissed = runCatching {
                    intent.getBooleanExtra(MediaNotification.NOTIFICATION_DISMISSED_EVENT_KEY, false)
                }.getOrDefault(false)
                val token = runCatching { intent.getStringExtra(ScopedMediaNotificationProvider.EXTRA_OCCURRENCE_TOKEN) }.getOrNull()
                if (notificationDismissals.shouldIgnore(dismissed, event?.keyCode == KeyEvent.KEYCODE_MEDIA_STOP,
                        token, simpleMediaServiceHandler.queueEpoch)) {
                    Logger.w("Service", "Ignored stale notification dismissal")
                    return true
                }
                return callback.onMediaButtonEvent(session, controllerInfo, intent)
            }
        }
        return MediaLibrarySession
            .Builder(
                service,
                player,
                scopedCallback,
            ).setId(this.javaClass.name)
            .setBitmapLoader(coilBitmapLoader)
            .build()
    }
}
