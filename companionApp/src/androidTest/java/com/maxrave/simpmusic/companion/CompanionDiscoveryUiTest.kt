package com.maxrave.simpmusic.companion

import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.simpmusic.companion.bridge.CompanionStore
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Rendered production components with a debug-only catalogue; no Wear network calls. */
class CompanionDiscoveryUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    @Before fun emulatorOnly() {
        val args = InstrumentationRegistry.getArguments()
        val phoneSettings = args.getString("settingsReview") == "true" && context.packageName == "io.github.rahyan.simpmusicwear.tools.dev"
        assumeTrue(phoneSettings || args.getString("emulatorReview") == "true")
        if (!phoneSettings) check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(context.packageName in setOf("io.github.rahyan.simpmusicwear.dev", "io.github.rahyan.simpmusicwear.tools.dev"))
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = automation.rootInActiveWindow ?: return emptyList()
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            result.add(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
        }
        visit(root)
        return result
    }

    private fun find(label: String) = nodes().lastOrNull {
        it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label)
    }

    private fun await(label: String, timeoutMs: Long = 15_000): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            find(label)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Missing UI: $label. Visible: ${nodes().mapNotNull { it.text }}")
    }

    private fun click(label: String) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            var node: AccessibilityNodeInfo? = find(label)
            while (node != null && !node.isClickable) node = node.parent
            if (node?.isEnabled == true && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                SystemClock.sleep(350) // The fixture's controlled catalogue delay is 250 ms.
                automation.waitForIdle(200, 5_000)
                return
            }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Cannot click enabled control: $label")
    }

    private fun awaitHome() {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (find("Not now") != null && find("Save history") != null) click("Not now")
            if (find("Browse") != null && find("Player") != null) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Missing player navigation. Visible: ${nodes().mapNotNull { it.text }}")
    }

    private fun selectedRadio(label: String): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            var node: AccessibilityNodeInfo? = find(label)
            while (node != null) {
                if (node.isCheckable) {
                    if (node.isChecked) return true
                    break
                }
                node = node.parent
            }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Colour choice did not expose its selected radio state: $label")
    }

    private fun preview(failPage: Boolean = false) = ActivityScenario.launch<CompanionPreviewActivity>(
        Intent(context, CompanionPreviewActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("discovery", true).putExtra("fail_page", failPage))

    private fun search(query: String) {
        val field = nodes().first { it.isEditable }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
        }))
        click("Search music")
    }

    @Test fun openingAnArtistDuringADragStillLoadsTheCollection() {
        preview().use { scenario ->
            val entry = await("Open AZ")
            val bounds = Rect().also(entry::getBoundsInScreen)
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int, dy: Int = 0) {
                scenario.onActivity { activity ->
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        bounds.exactCenterX(), bounds.exactCenterY() - dy, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
                }
            }
            // An accessibility action can navigate while a finger still owns the list scroll.
            touch(MotionEvent.ACTION_DOWN)
            try {
                val distance = (48 * context.resources.displayMetrics.density).toInt()
                touch(MotionEvent.ACTION_MOVE, distance / 2)
                touch(MotionEvent.ACTION_MOVE, distance)
                click("Open AZ")
            } finally {
                touch(MotionEvent.ACTION_CANCEL)
            }
            await("ARTIST")
            await("Open The Format")
        }
    }

    @Test fun collectionFocusAndBackHistorySurviveRecreation() {
        preview().use { scenario ->
            click("Open AZ")
            await("ARTIST")
            click("Open The Format")
            await("Play on watch")
            assertNull("Search controls should not crowd collection details", find("Search music or paste a link"))
            scenario.recreate()
            await("Play on watch")
            click("Back to results")
            await("ARTIST")
            click("Back to results")
            await("Search music or paste a link")
        }
    }

    @Test fun errorAndEmptyResultsCanBeRecoveredWithAnotherSearch() {
        preview().use {
            await("Search music or paste a link")
            search("error")
            await("Preview connection failed. Try again.")
            search("empty")
            await("Nothing here yet")
            search("AZ")
            await("Open Track 2")
            assertNull(find("Nothing here yet"))
        }
    }

    @Test fun longPastedPlaylistLinkKeepsItsIdentifierAndOpensAPreview() {
        preview().use {
            await("Search music or paste a link")
            search("https://music.youtube.com/playlist?si=" + "x".repeat(300) + "&list=PL_long_link")
            await("PLAYLIST")
            await("Play on watch")
            await("Shared playlist")
            assertNotNull(find("Local design preview · no device connection"))
        }
    }

    @Test fun overlongSearchShowsValidationAndCanBeCorrected() {
        preview().use {
            await("Search music or paste a link")
            search("x".repeat(201))
            await("Enter a search of 1–200 characters.")
            assertNull(find("Couldn’t load music"))
            search("AZ")
            await("Open Track 2")
            assertNull(find("Enter a search of 1–200 characters."))
        }
    }

    @Test fun aNewSavedPhoneSessionDiscardsThePreviousSharePreview() {
        CompanionStore.clearCookie(context)
        val share = Intent(context, CompanionMainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://music.youtube.com/watch?v=0123456789_")
        try {
            ActivityScenario.launch<CompanionMainActivity>(share).use { scenario ->
                await("On your watch")
                scenario.onActivity { CompanionStore.saveCookie(it, "local-emulator-fixture") }
                // Browse refreshes the session every 15 seconds. Allow the next tick and render.
                await("Find your next track.", timeoutMs = 25_000)
                assertNull(find("On your watch"))
            }
        } finally { CompanionStore.clearCookie(context) }
    }

    @Test fun anExistingSavedSessionKeepsTheSharedPreviewAcrossRefreshAndRecreation() {
        CompanionStore.saveCookie(context, "local-emulator-fixture")
        val share = Intent(context, CompanionMainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://music.youtube.com/watch?v=0123456789_")
        try {
            ActivityScenario.launch<CompanionMainActivity>(share).use { scenario ->
                await("On your watch")
                click("Settings")
                await("Colours")
                // Returning to the foreground refreshes the connection and saved account.
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                click("Back from settings")
                await("On your watch")
                scenario.recreate()
                await("On your watch")
                assertNull(find("Play on watch"))
            }
        } finally { CompanionStore.clearCookie(context) }
    }

    @Test fun wallpaperColourChoicePersistsThroughRecreation() {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        appearancePreferences(context).edit().putString(COMPANION_PALETTE, "original")
            .putBoolean(MATCH_PHONE_COLOURS, false).commit()
        ActivityScenario.launch<CompanionMainActivity>(Intent(context, CompanionMainActivity::class.java)).use { scenario ->
            awaitHome()
            assertNull(find("Colours"))
            assertNull(find("Optional YouTube account"))
            click("Settings")
            await("Colours")
            assertNull("Settings should have one header", find("WATCH COMPANION"))
            click("Colours")
            click("Phone wallpaper")
            assertTrue(appearancePreferences(context).getBoolean(MATCH_PHONE_COLOURS, false))
            assertTrue(selectedRadio("Phone wallpaper"))
            click("Back from settings")
            await("Watch settings")
            scenario.recreate()
            click("Colours")
            assertTrue(appearancePreferences(context).getBoolean(MATCH_PHONE_COLOURS, false))
            assertTrue(selectedRadio("Phone wallpaper"))
            click("SimpMusic colours")
            assertFalse(appearancePreferences(context).getBoolean(MATCH_PHONE_COLOURS, true))
            assertTrue(selectedRadio("SimpMusic colours"))
            click("Back from settings")
            click("Back from settings")
            awaitHome()
            assertNull(find("Colours"))
        }
    }

    @Test fun downloadsTabSurvivesSettingsAndRecreation() {
        ActivityScenario.launch<CompanionMainActivity>(Intent(context, CompanionMainActivity::class.java)).use { scenario ->
            awaitHome()
            click("Downloads")
            await("Connect your watch to manage its downloads.")
            click("Settings")
            await("Colours")
            scenario.recreate()
            click("Back from settings")
            await("Connect your watch to manage its downloads.")
            click("Player")
            await("Listen from your wrist.")
        }
    }

    @Test fun settingsReturnToThePreviousTabWithoutLosingSearch() {
        ActivityScenario.launch<CompanionMainActivity>(Intent(context, CompanionMainActivity::class.java)).use { scenario ->
            awaitHome()
            click("Browse")
            await("Search music or paste a link")
            val field = nodes().first { it.isEditable }
            assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "M83")
            }))
            click("Settings")
            await("Colours")
            scenario.recreate()
            await("Colours")
            click("Back from settings")
            await("Find your next track.")
            assertTrue(nodes().any { it.isEditable && it.text?.toString() == "M83" })
            assertNull(find("Colours"))
        }
    }

    @Test fun mixReadinessRefreshesWithoutTappingRefreshOrStartingPlayback() {
        ActivityScenario.launch<CompanionPreviewActivity>(Intent(context, CompanionPreviewActivity::class.java)
            .putExtra("library", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)).use {
            click("Offline mixes")
            await("Preparing music")
            assertNull(find("Preview: played After dark"))
            await("Ready to go")
            assertNull(find("Preview: played After dark"))
            click("Play ready music")
            await("Preview: played After dark")
        }
    }

    @Test fun coldAndWarmSharesOpenWithoutStartingPlayback() {
        val valid = Intent(context, CompanionMainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://music.youtube.com/watch?v=0123456789_")
        ActivityScenario.launch<CompanionMainActivity>(valid).use { scenario ->
            await("On your watch")
            await("Bring your watch online.")
            assertNull(find("Play on watch"))
            scenario.recreate()
            await("On your watch")
            click("Back to results")
            scenario.onActivity { activity ->
                activity.startActivity(Intent(valid).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(Intent.EXTRA_TEXT, "https://example.com/watch?v=0123456789_"))
            }
            await("Share a YouTube or YouTube Music song or playlist link.")
            await("Search music or paste a link")
            assertNull(find("On your watch"))
            assertNull(find("Play on watch"))
        }
    }
}
