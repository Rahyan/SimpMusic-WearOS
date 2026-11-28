package com.maxrave.simpmusic.wear.tile

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.tiles.ResourceBuilders
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.maxrave.simpmusic.wear.WearMainActivity

/** Static labels only: opening a tile never starts the player or makes network requests. */
class MusicShortcutsTileService : TileService() {
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val store = MusicShortcuts(this)
        val width = ((requestParams.deviceConfiguration?.screenWidthDp ?: 192) - 48f).div(2).coerceIn(56f, 76f)
        val height = ((requestParams.deviceConfiguration?.screenHeightDp ?: 192) - 84f).div(2).coerceIn(44f, 60f)
        fun button(slot: Int): LayoutElementBuilders.Box {
            val item = store.get(slot)
            val action = ActionBuilders.LaunchAction.Builder().setAndroidActivity(ActionBuilders.AndroidActivity.Builder()
                .setPackageName(packageName).setClassName(WearMainActivity::class.java.name)
                .addKeyToExtraMapping(SimpMusicTileService.EXTRA_TILE_ACTION,
                    ActionBuilders.AndroidStringExtra.Builder().setValue("shortcut:$slot").build()).build()).build()
            return LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.dp(width)).setHeight(DimensionBuilders.dp(height))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(ModifiersBuilders.Modifiers.Builder()
                    .setClickable(ModifiersBuilders.Clickable.Builder().setId("music_$slot").setOnClick(action).build())
                    .setPadding(ModifiersBuilders.Padding.Builder().setAll(DimensionBuilders.dp(6f)).build())
                    .setBackground(ModifiersBuilders.Background.Builder().setColor(ColorBuilders.argb(0xFF1D2A35.toInt()))
                        .setCorner(ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(16f)).build()).build()).build())
                .addContent(LayoutElementBuilders.Text.Builder().setText(item?.title?.take(50) ?: "Pin music")
                    .setMaxLines(2).setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                    .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                    .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(DimensionBuilders.sp(12f))
                        .setColor(ColorBuilders.argb(0xFFF2F6FA.toInt())).build()).build()).build()
        }
        val column = LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(LayoutElementBuilders.Text.Builder().setText("Your music")
                .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(DimensionBuilders.sp(15f))
                    .setColor(ColorBuilders.argb(0xFF8BB5FF.toInt())).build()).build())
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(8f)).build())
        repeat(2) { row ->
            column.addContent(LayoutElementBuilders.Row.Builder().addContent(button(row * 2))
                .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(8f)).build())
                .addContent(button(row * 2 + 1)).build())
            if (row == 0) column.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(8f)).build())
        }
        val root = LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setBackground(ModifiersBuilders.Background.Builder()
                .setColor(ColorBuilders.argb(0xFF0B1015.toInt())).build()).build()).addContent(column.build()).build()
        return Futures.immediateFuture(TileBuilders.Tile.Builder().setResourcesVersion("1").setFreshnessIntervalMillis(3_600_000)
            .setTileTimeline(TimelineBuilders.Timeline.Builder().addTimelineEntry(TimelineBuilders.TimelineEntry.Builder()
                .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(root).build()).build()).build()).build())
    }

    override fun onResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion("1").build())
}
