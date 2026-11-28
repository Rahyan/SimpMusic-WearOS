package com.maxrave.simpmusic.wear

import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.simpmusic.wear.offline.OfflineMixes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Opt-in acceptance check of a real, already prepared mix; no fixtures, UI, playback or radio changes. */
class OfflineMixSmokeTest {
    @Test fun completedMixUsesVerifiedFilesAndReportsSkippedRecordings() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(isIsolatedTestPackage(context.packageName))
        assumeTrue(args.getString("mixSmoke") == "true")
        val id = requireNotNull(args.getString("mixId"))
        require(id.matches(Regex("[a-f0-9]{32}")))
        val store = OfflineMixes(context)
        val status = store.status().single { it.mix.id == id }
        val tracks = store.readyTracks(id)
        val downloads = withContext(Dispatchers.Main) { GlobalContext.get().get<DownloadHandler>() }
        val verified = downloads.completedAudioIds()
        assertTrue(tracks.isNotEmpty())
        assertTrue(tracks.all { it.videoId in verified })
        assertTrue(status.mix.pending.isEmpty())
        args.getString("expectedReady")?.toInt()?.let { assertEquals(it, tracks.size) }
        args.getString("expectedSkipped")?.toInt()?.let { assertEquals(it, status.mix.skipped) }
        println("Mix acceptance: ready=${tracks.size}, skipped=${status.mix.skipped}, seconds=${status.availableSeconds}")
    }
}
