package com.maxrave.common

import org.json.*
import org.junit.Assert.*
import org.junit.Test

class AppUpdatesTest {
    private val tag = "v0.4.0-beta.10"
    private val name = "SimpMusic-Companion-0.4.0-beta.10.apk"
    private fun release() = JSONObject().put("tag_name", tag).put("html_url", "${ForkReleases.PAGE_URL}/tag/$tag")
        .put("prerelease", true).put("draft", false).put("assets", JSONArray().put(JSONObject().put("name", name))
            .put(JSONObject().put("name", "release-manifest.json").put("browser_download_url", "${ForkReleases.PAGE_URL}/download/$tag/release-manifest.json")))
    private fun manifest() = JSONObject().put("package", "io.github.rahyan.simpmusicwear").put("version_name", "0.4.0-beta.10")
        .put("version_code", 56).put("source_dirty", false).put("test_only", false)
        .put("artifacts", JSONObject().put(name, JSONObject().put("bytes", 3000000).put("sha256", "a".repeat(64))))
    private fun candidate() = releaseCandidates(JSONArray().put(release()).toString(), ReleaseApp.COMPANION, true).single()
    @Test fun legacyAndRenamedReleasesCanBeOfferedWithoutTheIntermediateUpdate() {
        val next = "0.5.0"
        val currentRepo = ForkReleases.PAGE_URL
        val renamed = "https://github.com/Rahyan/Play-Off/releases"
        listOf(
            Triple(currentRepo, "SimpMusic-WearOS-0.5.0-arm-universal.apk", ReleaseApp.WATCH),
            Triple(currentRepo, "SimpMusic-Companion-0.5.0.apk", ReleaseApp.COMPANION),
            Triple(currentRepo, "Play-Off-Android-0.5.0.apk", ReleaseApp.COMPANION),
            Triple(renamed, "Play-Off-Companion-0.5.0.apk", ReleaseApp.COMPANION),
            Triple(renamed, "Play-Off-WearOS-0.5.0-arm64-v8a.apk", ReleaseApp.WATCH),
        ).forEach { (repo, apk, role) ->
            val metadata = release().put("tag_name", "v$next").put("prerelease", false)
                .put("html_url", "$repo/tag/v$next")
            val assets = metadata.getJSONArray("assets")
            assets.getJSONObject(0).put("name", apk)
            assets.getJSONObject(1).put("browser_download_url", "$repo/download/v$next/release-manifest.json")
            val raw = JSONArray().put(metadata).toString()
            val candidate = releaseCandidates(raw, role, false).single()
            assertTrue(releaseCandidates(raw, ReleaseApp.entries.single { it != role }, false).isEmpty())
            val data = manifest().put("version_name", next)
            data.getJSONObject("artifacts").apply { put(apk, remove(name)) }
            listOf("0.4.0-beta.2", "0.4.1", "0.4.1-companion").forEach { from ->
                assertEquals("$repo/tag/v$next", verifiedAppUpdate(candidate, data.toString(), role, from, 49)?.page)
            }
            assets.getJSONObject(1).put("browser_download_url",
                "${if (repo == currentRepo) renamed else currentRepo}/download/v$next/release-manifest.json")
            assertTrue(releaseCandidates(JSONArray().put(metadata).toString(), role, false).isEmpty())
        }
    }
    @Test fun stableChannelRejectsBothKindsOfBetaAndUntrustedReleaseUrls() {
        val flagged = release().put("tag_name", "v0.5.0").put("html_url", "${ForkReleases.PAGE_URL}/tag/v0.5.0")
        flagged.getJSONArray("assets").getJSONObject(1)
            .put("browser_download_url", "${ForkReleases.PAGE_URL}/download/v0.5.0/release-manifest.json")
        val list = JSONArray().put(flagged).put(release().put("prerelease", false)).toString()
        assertEquals(2, releaseCandidates(list, ReleaseApp.COMPANION, true).size)
        assertTrue(releaseCandidates(list, ReleaseApp.COMPANION, false).isEmpty())
        listOf("https://github.com/Rahyan/Play-Off-other/releases/tag/$tag", "http://github.com/Rahyan/Play-Off/releases/tag/$tag",
            "https://github.com/Rahyan/Play-Off/releases/tag/$tag?x", "https://github.com@evil.example/Rahyan/Play-Off/releases/tag/$tag")
            .forEach { assertFalse(validReleasePage(it, tag)) }
    }
    @Test fun betaOrderingIsNumericAndNewerCodeIsRequired() {
        assertNotNull(verifiedAppUpdate(candidate(), manifest().toString(), ReleaseApp.COMPANION, "0.4.0-beta.2", 48))
        assertNull(verifiedAppUpdate(candidate(), manifest().toString(), ReleaseApp.COMPANION, "0.4.0-beta.2", 56))
    }
    @Test fun stableInstallDoesNotGetBetaPrompt() { assertTrue(releaseCandidates(JSONArray().put(release()).toString(), ReleaseApp.COMPANION, false).isEmpty()) }
    @Test fun actualCompanionVersionSuffixDoesNotHideTheNextBeta() {
        assertNotNull(verifiedAppUpdate(candidate(), manifest().toString(), ReleaseApp.COMPANION, "0.4.0-beta.2-companion", 48))
        assertNotNull(verifiedAppUpdate(candidate(), manifest().toString(), ReleaseApp.COMPANION, "0.4.0-beta.2-companion-dev", 48))
    }
    @Test fun newerInstalledBuildNeverDowngrades() { assertNull(verifiedAppUpdate(candidate(), manifest().toString(), ReleaseApp.COMPANION, "0.5.0-beta.1", 60)) }
    @Test fun draftsAndOtherAppAssetsAreIgnored() { assertTrue(releaseCandidates(JSONArray().put(release().put("draft", true)).toString(), ReleaseApp.COMPANION, true).isEmpty()); assertTrue(releaseCandidates(JSONArray().put(release()).toString(), ReleaseApp.WATCH, true).isEmpty()) }
    @Test fun anotherRepositoryCannotSupplyAnUpdateLink() { assertFalse(validReleasePage("https://github.com/evil/project/releases/tag/$tag", tag)); assertTrue(releaseCandidates(JSONArray().put(release().put("html_url", "https://example.com")).toString(), ReleaseApp.COMPANION, true).isEmpty()) }
    @Test fun manifestMustMatchTagAndPublicChannel() {
        listOf(manifest().put("package", "other"), manifest().put("test_only", true), manifest().put("source_dirty", true), manifest().put("version_name", "0.9.0")).forEach {
            try { verifiedAppUpdate(candidate(), it.toString(), ReleaseApp.COMPANION, "0.4.0-beta.2", 48); fail("Invalid manifest") } catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun automaticChecksHaveDailySuccessAndHourlyFailureBackoff() { val now = 200_000_000L
        assertFalse(updateCheckDue(now, now - 1000, 0)); assertFalse(updateCheckDue(now, now - 4_000_000, now - 80_000_000))
        assertTrue(updateCheckDue(now, now - 4_000_000, now - 90_000_000)); assertTrue(updateCheckDue(now, now + 1000, now + 1000)) }
    @Test fun unsafeOrIncompleteManifestArtifactIsRejected() { try {
        verifiedAppUpdate(candidate(), manifest().put("artifacts", JSONObject()).toString(), ReleaseApp.COMPANION, "0.4.0-beta.2", 48); fail("Missing APK")
    } catch (_: IllegalArgumentException) { } }
}
