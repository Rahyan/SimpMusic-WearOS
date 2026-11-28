package com.maxrave.simpmusic.companion

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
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

    private fun await(label: String): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 15_000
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
                await("Find your next track.")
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
                click("Refresh connection")
                click("Back from settings")
                await("On your watch")
                scenario.recreate()
                await("On your watch")
                assertNull(find("Play on watch"))
            }
        } finally { CompanionStore.clearCookie(context) }
    }

    @Test fun wallpaperColourChoicePersistsThroughRecreation() {
        appearancePreferences(context).edit().putBoolean(MATCH_PHONE_COLOURS, false).commit()
        ActivityScenario.launch<CompanionMainActivity>(Intent(context, CompanionMainActivity::class.java)).use { scenario ->
            await("Your watch")
            assertNull(find("Colours"))
            assertNull(find("Optional YouTube account"))
            click("Settings")
            await("Colours")
            assertNull("Settings should have one header", find("WATCH COMPANION"))
            click("Colours")
            click("Match phone colours")
            assertTrue(appearancePreferences(context).getBoolean(MATCH_PHONE_COLOURS, false))
            assertTrue(selectedRadio("Match phone colours"))
            click("Done")
            scenario.recreate()
            click("Colours")
            assertTrue(appearancePreferences(context).getBoolean(MATCH_PHONE_COLOURS, false))
            assertTrue(selectedRadio("Match phone colours"))
            click("SimpMusic colours")
            assertFalse(appearancePreferences(context).getBoolean(MATCH_PHONE_COLOURS, true))
            assertTrue(selectedRadio("SimpMusic colours"))
            click("Done")
            click("Back from settings")
            await("Your watch")
            assertNull(find("Colours"))
        }
    }

    @Test fun settingsReturnToThePreviousTabWithoutLosingSearch() {
        ActivityScenario.launch<CompanionMainActivity>(Intent(context, CompanionMainActivity::class.java)).use { scenario ->
            click("Find music")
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
