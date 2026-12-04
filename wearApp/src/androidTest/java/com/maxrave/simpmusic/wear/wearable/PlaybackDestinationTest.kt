package com.maxrave.simpmusic.wear.wearable

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.common.WatchOfflinePolicy
import com.maxrave.common.WearCompanionBridge
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.simpmusic.wear.WearMainActivity
import com.maxrave.simpmusic.wear.WearSimpMusicApplication
import com.maxrave.simpmusic.wear.tile.SimpMusicTileService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import java.util.concurrent.atomic.AtomicInteger

/** Spy on the real activity's transport dispatch; this fixture never plays or streams audio. */
class PlaybackDestinationTest {
    @Test fun tileAndComplicationOpeningKeepThePhoneSelectedWithoutLocalTransport() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "io.github.rahyan.simpmusicwear.experience.dev")
        assumeTrue(InstrumentationRegistry.getArguments().getString("playbackDestination") == "true")
        val app = context.applicationContext as WearSimpMusicApplication
        app.offlineScheduling?.join()
        app.preparePlaybackCaches()
        val phoneAvailable = try { app.phonePlayer.phoneNode(); true }
            catch (_: TimeoutCancellationException) { false }
            catch (_: IllegalArgumentException) { false }
        assumeTrue("The fixture requires a watch emulator with no paired phone", !phoneAvailable)
        val settings: DataStoreManager = GlobalContext.get().get()
        val previous = settings.getString(WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS).first()
        val prefs = context.getSharedPreferences("watch_offline_mode", Context.MODE_PRIVATE)
        val offlineBefore = prefs.getBoolean("enabled", false)
        val policyBefore = WatchOfflinePolicy.enabled
        val original = withContext(Dispatchers.Main) { GlobalContext.get().get<MediaPlayerHandler>() }
        val localCommands = AtomicInteger()
        val spy = object : MediaPlayerHandler by original {
            override suspend fun onPlayerEvent(playerEvent: PlayerEvent) {
                if (playerEvent in setOf(PlayerEvent.PlayPause, PlayerEvent.Next, PlayerEvent.Previous)) localCommands.incrementAndGet()
            }
        }
        try {
            loadKoinModules(module { single<MediaPlayerHandler> { spy } })
            prefs.edit().putBoolean("enabled", true).commit()
            WatchOfflinePolicy.enabled = true
            app.phonePlayer.setPhoneView(true)
            for (action in listOf(SimpMusicTileService.ACTION_PLAY_PAUSE, SimpMusicTileService.ACTION_OPEN)) {
                val intent = Intent(context, WearMainActivity::class.java).putExtra(SimpMusicTileService.EXTRA_TILE_ACTION, action)
                ActivityScenario.launch<WearMainActivity>(intent).use {
                    delay(if (action == SimpMusicTileService.ACTION_PLAY_PAUSE) 8_000 else 2_000)
                    assertEquals(DataStoreManager.TRUE, settings.getString(WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS).first())
                    assertEquals("A remote control/open action must not dispatch watch transport", 0, localCommands.get())
                }
            }
        } finally {
            loadKoinModules(module { single<MediaPlayerHandler> { original } })
            settings.putString(WearCompanionBridge.KEY_WEAR_PHONE_OFFLOAD_CONTROLS, previous ?: DataStoreManager.FALSE)
            prefs.edit().putBoolean("enabled", offlineBefore).commit()
            WatchOfflinePolicy.enabled = policyBefore
        }
    }
}
