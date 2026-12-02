package com.maxrave.simpmusic.companion.playback

import android.content.Context
import com.maxrave.common.*
import com.maxrave.domain.data.entities.GoogleAccountEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.simpmusic.companion.bridge.CompanionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import java.io.File

/** The phone owns its session/profile. Handoff never copies the watch's cookies or selection. */
internal class PhoneSession(private val context: Context) {
    private val mutex = Mutex()
    private var checked = false
    private var checkedHash = ""
    private val data: DataStoreManager get() = GlobalContext.get().get()
    private val accounts: AccountRepository get() = GlobalContext.get().get()
    private val youtube: YouTube get() = GlobalContext.get().get()

    suspend fun sanitizeLocalSession() = withContext(Dispatchers.IO) { mutex.withLock {
        val cookie = CompanionStore.getCookie(context)
        val hash = bridgeDigest(cookie)
        if (cookie.isBlank() || data.getString("phone_session_hash").first() != hash) {
            clearCoreSession()
            data.putString("phone_session_hash", hash)
        }
    } }

    suspend fun synchronize(force: Boolean = false) = withContext(Dispatchers.IO) { mutex.withLock {
        val cookie = CompanionStore.getCookie(context)
        val hash = bridgeDigest(cookie)
        if (!force && checked && checkedHash == hash) return@withLock
        checked = true; checkedHash = hash
        if (cookie.isBlank()) { clearCoreSession(); return@withLock }
        val previous = accounts.getUsedGoogleAccount().first()?.let { AccountProfileKey(it.email, it.pageId) }
        if (data.getString("phone_session_hash").first() != hash) clearCoreSession()
        try {
            val profiles = withTimeout(12_000) { accounts.getAccountInfo(cookie).first() }
                .distinctBy { AccountProfileKey(it.email, it.pageId) }
            require(profiles.isNotEmpty())
            val selected = selectAccountProfile(profiles.map { AccountProfileKey(it.email, it.pageId) }, previous)
            clearCoreSession()
            profiles.forEachIndexed { index, profile ->
                accounts.insertGoogleAccount(GoogleAccountEntity(profileStorageKey(profile.email, profile.pageId), profile.name,
                    profile.thumbnails.lastOrNull()?.url.orEmpty(), profile.pageId, cookie, index == selected,
                    relayCookiesToNetscape(cookie))).first()
            }
            if (selected != null) applySelected(accounts.getGoogleAccounts().first().orEmpty().single { it.isUsed })
            data.putString("phone_profile_selection_required", if (selected == null) DataStoreManager.TRUE else DataStoreManager.FALSE)
            data.putString("phone_session_hash", hash)
        } catch (error: Exception) {
            if (error is CancellationException && error !is TimeoutCancellationException) { checked = false; throw error }
            // Do not turn transient lookup failure into an auth-expired claim or select a brand profile.
            youtube.cookie = data.cookie.first().takeIf { it.isNotBlank() }
            youtube.pageId = data.pageId.first().takeIf { it.isNotBlank() }
            data.putString("phone_profile_lookup_failed", DataStoreManager.TRUE)
        }
    } }

    suspend fun profiles(refresh: Boolean = false): JSONObject {
        synchronize(refresh)
        return mutex.withLock {
            val rows = accounts.getGoogleAccounts().first().orEmpty()
            JSONObject().put("revision", revision(rows)).put("selectionRequired", data.getString("phone_profile_selection_required").first() == DataStoreManager.TRUE)
                .put("lookupFailed", data.getString("phone_profile_lookup_failed").first() == DataStoreManager.TRUE)
                .put("profiles", JSONArray().also { values -> rows.forEach { row -> values.put(JSONObject()
                    .put("id", key(row)).put("name", row.name).put("identifier", profileIdentifier(row.email)).put("selected", row.isUsed)) } })
        }
    }

    suspend fun select(payload: JSONObject): JSONObject {
        mutex.withLock {
            val rows = accounts.getGoogleAccounts().first().orEmpty()
            require(payload.getString("revision") == revision(rows)) { "Your profiles changed. Reload them before choosing." }
            val selected = rows.firstOrNull { key(it) == payload.getString("id") } ?: error("Profile not found. Reload your profiles.")
            rows.forEach { accounts.updateGoogleAccountUsed(it.email, it.email == selected.email).first() }
            applySelected(selected)
            data.putString("phone_profile_selection_required", DataStoreManager.FALSE)
        }
        return profiles()
    }

    suspend fun clear() = withContext(Dispatchers.IO) { mutex.withLock {
        clearCoreSession(); checked = false; checkedHash = ""
        data.putString("phone_session_hash", bridgeDigest(""))
    } }

    private suspend fun clearCoreSession() {
        accounts.getGoogleAccounts().first().orEmpty().forEach { accounts.deleteGoogleAccount(it.email) }
        data.setCookie("", null); data.setLoggedIn(false)
        youtube.cookie = null; youtube.pageId = null
        File(context.filesDir, "ytdlp-cookie.txt").delete()
        data.putString("phone_profile_selection_required", DataStoreManager.FALSE)
        data.putString("phone_profile_lookup_failed", DataStoreManager.FALSE)
    }
    private suspend fun applySelected(account: GoogleAccountEntity) {
        data.setCookie(account.cache.orEmpty(), account.pageId); data.setLoggedIn(true)
        youtube.cookie = account.cache; youtube.pageId = account.pageId
        File(context.filesDir, "ytdlp-cookie.txt").writeText(account.netscapeCookie.orEmpty())
    }
    private fun key(account: GoogleAccountEntity) = bridgeDigest(account.email + "\n" + account.pageId.orEmpty())
    private fun revision(rows: List<GoogleAccountEntity>) = bridgeDigest(rows.sortedBy(::key).joinToString("\n") { "${key(it)}:${it.isUsed}" })
}
