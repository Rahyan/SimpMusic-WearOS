package com.maxrave.common

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

enum class ReleaseApp(private vararg val prefixes: String) {
    WATCH("SimpMusic-WearOS-", "Play-Off-WearOS-"),
    COMPANION("SimpMusic-Companion-", "Play-Off-Companion-", "Play-Off-Android-");

    fun matches(name: String): Boolean = name.endsWith(".apk") && prefixes.any { name.startsWith(it) }
}
data class AppUpdate(val tag: String, val version: String, val code: Long, val page: String) {
    val key: String get() = "$version:$code"
    fun toJson() = JSONObject().put("tag", tag).put("version", version).put("code", code).put("page", page)
}
data class UpdateCheck(val update: AppUpdate?, val error: String? = null)
data class ReleaseCandidate(val tag: String, val page: String, val manifest: String, val assetNames: Set<String>)

fun validReleasePage(url: String, tag: String): Boolean = ReleaseVersion.parse(tag) != null &&
    ForkReleases.releasePages.any { url == "$it/tag/$tag" }

fun releaseCandidates(raw: String, role: ReleaseApp, includePrereleases: Boolean): List<ReleaseCandidate> {
    val array = JSONArray(raw)
    return (0 until minOf(array.length(), 10)).mapNotNull { index ->
        val item = array.optJSONObject(index) ?: return@mapNotNull null
        if (item.optBoolean("draft")) return@mapNotNull null
        val tag = item.optString("tag_name"); val version = ReleaseVersion.parse(tag) ?: return@mapNotNull null
        if (!includePrereleases && (item.optBoolean("prerelease") || version.isPrerelease)) return@mapNotNull null
        val page = item.optString("html_url"); if (!validReleasePage(page, tag)) return@mapNotNull null
        val assets = item.optJSONArray("assets") ?: return@mapNotNull null
        val expected = "${page.removeSuffix("/tag/$tag")}/download/$tag/release-manifest.json"
        val names = (0 until assets.length()).mapNotNull { assets.optJSONObject(it)?.optString("name") }.toSet()
        if (names.none(role::matches)) return@mapNotNull null
        val manifest = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
            .firstOrNull { it.optString("name") == "release-manifest.json" && it.optString("browser_download_url") == expected }
            ?: return@mapNotNull null
        ReleaseCandidate(tag, page, manifest.getString("browser_download_url"), names)
    }.sortedWith(compareByDescending { ReleaseVersion.parse(it.tag) })
}

fun verifiedAppUpdate(candidate: ReleaseCandidate, rawManifest: String, role: ReleaseApp,
    currentName: String, currentCode: Long): AppUpdate? {
    val manifest = JSONObject(rawManifest)
    require(manifest.getString("package") == "io.github.rahyan.simpmusicwear" && !manifest.optBoolean("test_only", true) && !manifest.optBoolean("source_dirty", true))
    val version = manifest.getString("version_name"); val code = manifest.getLong("version_code")
    val parsed = ReleaseVersion.parse(version) ?: error("Invalid release version")
    require(parsed.compareTo(ReleaseVersion.parse(candidate.tag) ?: error("Invalid tag")) == 0)
    val artifacts = manifest.getJSONObject("artifacts")
    require(candidate.assetNames.any { name -> role.matches(name) &&
        artifacts.optJSONObject(name)?.let { artifact -> artifact.optLong("bytes") > 0 && artifact.optString("sha256").matches(Regex("[0-9a-fA-F]{64}")) } == true })
    val current = ReleaseVersion.installed(currentName) ?: return null
    return AppUpdate(candidate.tag, version, code, candidate.page).takeIf { parsed > current && code > currentCode }
}

private fun compactReleaseMetadata(raw: String): String {
    val source = JSONArray(raw); val result = JSONArray()
    repeat(minOf(source.length(), 10)) { index -> source.optJSONObject(index)?.let { release ->
        val assets = JSONArray(); val original = release.optJSONArray("assets")
        repeat(original?.length() ?: 0) { assetIndex -> original!!.optJSONObject(assetIndex)?.let { asset ->
            val name = asset.optString("name")
            if (name.endsWith(".apk") || name == "release-manifest.json") assets.put(JSONObject().put("name", name)
                .also { if (name == "release-manifest.json") it.put("browser_download_url", asset.optString("browser_download_url")) })
        } }
        result.put(JSONObject().put("tag_name", release.optString("tag_name")).put("html_url", release.optString("html_url"))
            .put("draft", release.optBoolean("draft")).put("prerelease", release.optBoolean("prerelease")).put("assets", assets))
    } }
    return result.toString()
}

fun updateCheckDue(now: Long, lastAttempt: Long, lastSuccess: Long): Boolean {
    val sinceSuccess = now - lastSuccess; val sinceAttempt = now - lastAttempt
    return !(lastSuccess > 0 && sinceSuccess in 0 until 86_400_000L) &&
        !(lastAttempt > 0 && sinceAttempt in 0 until 3_600_000L)
}

data class ReleaseHttpResponse(val code: Int, val body: String = "", val etag: String? = null)
fun interface ReleaseTransport { fun fetch(url: String, etag: String?): ReleaseHttpResponse }

/** Public release metadata only. No account cookies, credentials, APK fetching or background worker. */
class AppUpdateStore(
    context: Context,
    private val currentName: String,
    private val currentCode: Long,
    private val role: ReleaseApp,
    private val transport: ReleaseTransport = GithubReleaseTransport(),
    private val now: () -> Long = System::currentTimeMillis,
    private val canUseNetwork: () -> Boolean = { true },
) {
    private val preferences = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    private val installed = ReleaseVersion.installed(currentName)
    fun includeBetas() = preferences.getBoolean("include_betas", installed?.isPrerelease == true)
    fun setIncludeBetas(enabled: Boolean) { preferences.edit().putBoolean("include_betas", enabled).apply() }
    // An upgrade or a channel change invalidates the decision, but we can still reuse the GitHub list.
    private fun cacheKey(betas: Boolean) = "$currentName:$currentCode:$betas"
    private fun hasCurrentResult(betas: Boolean) = preferences.getString("checked_for", null) == cacheKey(betas)
    fun automaticEnabled() = preferences.getBoolean("automatic", true)
    fun setAutomatic(enabled: Boolean) { preferences.edit().putBoolean("automatic", enabled).apply() }
    private fun cached(): AppUpdate? = runCatching {
        val json = JSONObject(preferences.getString("available", "").orEmpty())
        AppUpdate(json.getString("tag"), json.getString("version"), json.getLong("code"), json.getString("page"))
            .takeIf { validReleasePage(it.page, it.tag) && ReleaseVersion.parse(it.version)?.compareTo(ReleaseVersion.parse(it.tag) ?: return@takeIf false) == 0 &&
                (ReleaseVersion.parse(it.version) ?: return@takeIf false) >
                (ReleaseVersion.installed(currentName) ?: return@takeIf false) && it.code > currentCode }
    }.getOrNull()
    fun later() { preferences.edit().putLong("remind_after", now() + 86_400_000L).apply() }
    fun skip(update: AppUpdate) { preferences.edit().putString("skipped", update.key).apply() }
    fun reminderAllowed(update: AppUpdate) = preferences.getString("skipped", "") != update.key && now() >= preferences.getLong("remind_after", 0)

    suspend fun automaticCheck(): AppUpdate? {
        if (!automaticEnabled() || !canUseNetwork()) return null
        val betas = includeBetas()
        val lastSuccess = if (hasCurrentResult(betas)) preferences.getLong("success", 0) else 0L
        val lastAttempt = if (preferences.getString("attempted_for", null) == cacheKey(betas)) preferences.getLong("attempt", 0) else 0L
        val result = if (updateCheckDue(now(), lastAttempt, lastSuccess)) check()
            else if (!hasCurrentResult(betas)) return null
            else UpdateCheck(cached())
        return result.update?.takeIf { automaticEnabled() && betas == includeBetas() && reminderAllowed(it) }
    }

    suspend fun check(): UpdateCheck = mutex.withLock { withContext(Dispatchers.IO) {
        if (!canUseNetwork()) return@withContext UpdateCheck(null, "Turn off offline mode before checking for updates.")
        val time = now()
        // Repeated manual taps reuse a result for one minute, including across process restarts.
        val betas = includeBetas()
        if (hasCurrentResult(betas) && time - preferences.getLong("success", 0) in 0 until 60_000L) return@withContext UpdateCheck(cached())
        preferences.edit().putString("attempted_for", cacheKey(betas)).putLong("attempt", time).apply()
        try {
            ensureActive()
            val priorTag = preferences.getString("etag", null)
            val byId = transport.fetch("${ForkReleases.API_URL}?per_page=10", priorTag)
            // Keep the documented name-based route if GitHub retires the numeric route.
            val response = if (byId.code == 404 || byId.code == 410) {
                ensureActive()
                transport.fetch("${ForkReleases.NAMED_API_URL}?per_page=10", null)
            } else byId
            val raw = if (response.code == 304) preferences.getString("release_list", null) ?: error("Missing cached release list")
                else { require(response.code == 200); response.body }
            val candidates = releaseCandidates(raw, role, betas)
            val current = installed ?: error("Invalid installed version")
            val next = candidates.firstOrNull { (ReleaseVersion.parse(it.tag) ?: current) > current }
            val update = next?.let {
                val manifest = transport.fetch(it.manifest, null); require(manifest.code == 200)
                verifiedAppUpdate(it, manifest.body, role, currentName, currentCode)
            }
            ensureActive()
            val etag = if (byId.code == 304) byId.etag ?: priorTag else byId.etag.takeIf { byId.code == 200 }
            preferences.edit().putString("checked_for", cacheKey(betas))
                .putString("release_list", compactReleaseMetadata(raw)).putString("etag", etag)
                .putLong("success", now()).putString("available", update?.toJson()?.toString().orEmpty()).apply()
            UpdateCheck(update.takeIf { includeBetas() == betas })
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { UpdateCheck(null, "Couldn’t check GitHub for updates. Try again later.") }
    } }

    companion object { private val mutex = Mutex() }
}

private class GithubReleaseTransport : ReleaseTransport {
    override fun fetch(url: String, etag: String?): ReleaseHttpResponse {
        var destination = URI(url)
        repeat(4) {
            require(destination.scheme == "https" && destination.userInfo == null && destination.port in listOf(-1, 443) &&
                destination.host in setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"))
            val connection = URL(destination.toString()).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8_000; connection.readTimeout = 8_000
                connection.setRequestProperty("User-Agent", "SimpMusic-WearOS-UpdateCheck")
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                if (etag != null && destination.host == "api.github.com") connection.setRequestProperty("If-None-Match", etag)
                val code = connection.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    destination = destination.resolve(connection.getHeaderField("Location") ?: error("Missing redirect"))
                } else {
                    val body = if (code == 200) connection.inputStream.use { input ->
                        val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
                        while (true) { val count = input.read(buffer); if (count < 0) break
                            require(output.size() + count <= 1_048_576) { "Release metadata too large" }; output.write(buffer, 0, count) }
                        output.toString(Charsets.UTF_8.name())
                    } else ""
                    return ReleaseHttpResponse(code, body, connection.getHeaderField("ETag"))
                }
            } finally { connection.disconnect() }
        }
        error("Too many release redirects")
    }
}
