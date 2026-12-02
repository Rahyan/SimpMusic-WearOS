package com.maxrave.simpmusic.wear.tile

import android.content.Context
import androidx.wear.tiles.TileService
import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogKind
import org.json.JSONObject

class MusicShortcuts(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("music_tile_shortcuts", Context.MODE_PRIVATE)
    fun get(slot: Int): CatalogItem? {
        require(slot in 0..3)
        return prefs.getString("slot_$slot", null)?.let { runCatching { CatalogItem.fromJson(JSONObject(it)) }.getOrNull() } ?: if (slot == 0 && !prefs.getBoolean("cleared_0", false))
            CatalogItem(CatalogKind.PLAYLIST, com.maxrave.common.SHUFFLE_DOWNLOADS_ID, "Shuffle downloads", "All downloaded music") else null
    }
    fun set(slot: Int, item: CatalogItem?) {
        require(slot in 0..3 && (item == null || item.kind != CatalogKind.ARTIST))
        check(prefs.edit().putBoolean("cleared_$slot", item == null).apply { if (item == null) remove("slot_$slot") else putString("slot_$slot", item.copy(replaces = "").toJson().toString()) }.commit())
        TileService.getUpdater(context).requestUpdate(MusicShortcutsTileService::class.java)
    }
}
