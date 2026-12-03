package com.maxrave.media3.service

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList

/** Keep Media3's rendering and controls; scope only notification dismissals to their occurrence. */
@UnstableApi
internal class ScopedMediaNotificationProvider(
    private val service: Service,
    private val delegate: MediaNotification.Provider,
    private val currentToken: () -> String,
) : MediaNotification.Provider by delegate {
    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification {
        val token = currentToken()
        val scopedFactory = object : MediaNotification.ActionFactory by actionFactory {
            override fun createNotificationDismissalIntent(mediaSession: MediaSession): PendingIntent {
                // Extras alone do not distinguish PendingIntents. Keep this token in the URI too,
                // so a delivered dismissal cannot inherit a newer notification's identity.
                val intent = Intent(service, service.javaClass)
                    .setAction(Intent.ACTION_MEDIA_BUTTON)
                    .setData(Uri.Builder().scheme("simpmusic-notification").authority(service.packageName)
                        .appendPath("dismiss").appendPath(token).build())
                    .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_STOP))
                    .putExtra(MediaNotification.NOTIFICATION_DISMISSED_EVENT_KEY, true)
                    .putExtra(EXTRA_OCCURRENCE_TOKEN, token)
                return PendingIntent.getService(service, KeyEvent.KEYCODE_MEDIA_STOP, intent, PendingIntent.FLAG_IMMUTABLE)
            }
        }
        return delegate.createNotification(mediaSession, mediaButtonPreferences, scopedFactory, onNotificationChangedCallback)
    }

    companion object {
        const val EXTRA_OCCURRENCE_TOKEN = "com.maxrave.media3.NOTIFICATION_OCCURRENCE"
    }
}
