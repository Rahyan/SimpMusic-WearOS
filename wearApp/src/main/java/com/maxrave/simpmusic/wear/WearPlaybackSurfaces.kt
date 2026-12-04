package com.maxrave.simpmusic.wear

import android.content.ComponentName
import android.content.Context
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.wear.complication.PlaybackStatusComplicationService
import com.maxrave.simpmusic.wear.tile.SimpMusicTileService

/** Tile/watch-face reads must not construct ExoPlayer, its caches or extraction dependencies. */
class WearPlaybackSurfaces(private val context: Context) {
    data class Snapshot(val title: String = "", val isPlaying: Boolean = false, val onPhone: Boolean = false)
    @Volatile private var local: Snapshot? = null
    @Volatile private var phone: Snapshot? = null
    @Volatile private var selectedPhone: Boolean? = null
    @Volatile private var published: Snapshot? = null
    private val preferences by lazy { context.getSharedPreferences("playback_surface", Context.MODE_PRIVATE) }

    fun snapshot(): Snapshot = if (selectedPhone ?: preferences.getBoolean("phone_selected", false))
        phone ?: Snapshot(preferences.getString("phone_title", "Phone player").orEmpty(), onPhone = true)
        else local ?: Snapshot(preferences.getString("title", "").orEmpty())

    @Synchronized fun selectPhone(selected: Boolean) {
        selectedPhone = selected
        preferences.edit().putBoolean("phone_selected", selected).apply()
        publish(snapshot())
    }

    @Synchronized fun onPhonePlayback(title: String, playing: Boolean) {
        phone = Snapshot(title.ifBlank { "Phone player" }, playing, onPhone = true)
        preferences.edit().putString("phone_title", phone!!.title).apply()
        publish(snapshot())
    }

    @Synchronized fun onMediaItemChanged(item: GenericMediaItem?) {
        val title = item?.metadata?.title?.toString().orEmpty()
        local = (local ?: Snapshot()).copy(title = title, isPlaying = item != null && local?.isPlaying == true)
        preferences.edit().putString("title", title).apply()
        publish(snapshot())
    }

    @Synchronized fun onPlayingChanged(playing: Boolean) {
        local = (local ?: Snapshot(preferences.getString("title", "").orEmpty())).copy(isPlaying = playing)
        publish(snapshot())
    }

    private fun publish(next: Snapshot) {
        if (published == next) return
        published = next
        try {
            androidx.wear.tiles.TileService.getUpdater(context).requestUpdate(SimpMusicTileService::class.java)
            androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester.create(
                context, ComponentName(context, PlaybackStatusComplicationService::class.java)).requestUpdateAll()
        } catch (_: SecurityException) {
            Logger.w("WearSurface", "System denied playback surface refresh")
        }
    }
}
