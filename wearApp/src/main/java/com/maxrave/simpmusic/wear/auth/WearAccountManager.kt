package com.maxrave.simpmusic.wear.auth

import android.content.Context
import com.maxrave.common.WearCompanionBridge.KEY_WEAR_EXPLICIT_LOGOUT
import com.maxrave.common.AccountProfileKey
import com.maxrave.common.KEY_WEAR_PROFILE_SELECTION_REQUIRED
import com.maxrave.common.selectAccountProfile
import com.maxrave.common.profileStorageKey
import com.maxrave.common.sameAccountProfile
import com.maxrave.common.profileIdentifier
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.maxrave.domain.data.entities.GoogleAccountEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.domain.repository.CommonRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.withContext
import java.io.File

class WearAccountManager(
    private val context: Context,
    private val dataStoreManager: DataStoreManager,
    private val accountRepository: AccountRepository,
    private val commonRepository: CommonRepository,
) {
    companion object { private val sessionMutex = Mutex() }

    suspend fun bootstrapSessionAtStartup(): Boolean = restoreSession(startup = true)

    suspend fun restoreUsedAccountIfNeeded(): Boolean = restoreSession(startup = false)

    // Serialize startup with profile switches and sign-out, including the read side. A sign-out
    // marker is durable before the first delete, so a killed process can finish the cleanup.
    private suspend fun restoreSession(startup: Boolean): Boolean = sessionMutex.withLock {
        withContext(Dispatchers.IO) {
            val currentCookie = dataStoreManager.cookie.first()
            val currentPageId = dataStoreManager.pageId.first()
            val loggedIn = dataStoreManager.loggedIn.first() == DataStoreManager.TRUE
            val choosing = dataStoreManager.getString(KEY_WEAR_PROFILE_SELECTION_REQUIRED).first() == DataStoreManager.TRUE
            val rows = accountRepository.getGoogleAccounts().firstOrNull().orEmpty()
            if (signedOut()) {
                // Older builds left the marker set when a fresh sign-in needed a profile choice.
                if (choosing && rows.isNotEmpty() && rows.none { it.isUsed } && !loggedIn && currentCookie.isEmpty() &&
                    dataStoreManager.getString("wear_login_status").first() == "choose_profile") {
                    dataStoreManager.putString(KEY_WEAR_EXPLICIT_LOGOUT, DataStoreManager.FALSE)
                } else if (rows.isNotEmpty() || currentCookie.isNotEmpty() || loggedIn || choosing || export().exists()) {
                    finishSignOut(rows)
                }
                return@withContext false
            }
            val accounts = uniqueAccountProfiles(rows)
            val active = accounts.filter { it.isUsed }
            if (active.size > 1) {
                if (!choosing) dataStoreManager.putString(KEY_WEAR_PROFILE_SELECTION_REQUIRED, DataStoreManager.TRUE)
                return@withContext false
            }
            if (startup && currentCookie.isNotBlank()) {
                // Preserve the effective session. Never combine its cookie with a different
                // profile's name, thumbnail or exported credentials.
                val match = active.singleOrNull()?.takeIf {
                    it.cache == currentCookie && it.pageId.orEmpty() == currentPageId
                }
                if (!loggedIn) dataStoreManager.setLoggedIn(true)
                dataStoreManager.putString("AccountName", match?.name.orEmpty())
                dataStoreManager.putString("AccountThumbUrl", match?.thumbnailUrl.orEmpty())
                commonRepository.writeTextToFile(
                    match?.netscapeCookie ?: relayCookiesToNetscape(currentCookie), export().path,
                )
                return@withContext true
            }
            if (choosing) return@withContext false
            val candidate = active.singleOrNull() ?: accounts.singleOrNull() ?: run {
                if (accounts.size > 1) dataStoreManager.putString(KEY_WEAR_PROFILE_SELECTION_REQUIRED, DataStoreManager.TRUE)
                return@withContext false
            }
            val targetCookie = candidate.cache?.takeIf(String::isNotBlank) ?: return@withContext false
            if (loggedIn && currentCookie == targetCookie && currentPageId == candidate.pageId.orEmpty()) {
                return@withContext true
            }
            applyUsedAccount(candidate)
            true
        }
    }

    private fun export() = File(context.filesDir, "ytdlp-cookie.txt")

    private suspend fun signedOut() =
        dataStoreManager.getString(KEY_WEAR_EXPLICIT_LOGOUT).first() == DataStoreManager.TRUE

    /**
     * Adds a YouTube Music account based on the raw cookie string returned by WebView.
     *
     * Mirrors the phone app logic in `SettingsViewModel.addAccount`, but lives in the Wear module
     * so the watch can be standalone.
     */
    suspend fun addAccountFromCookie(cookie: String): Boolean = sessionMutex.withLock {
        withContext(Dispatchers.IO) {
            val currentCookie = dataStoreManager.cookie.first()
            val currentPageId = dataStoreManager.pageId.first()
            val currentLoggedIn = dataStoreManager.loggedIn.first() == DataStoreManager.TRUE
            val previous = accountRepository.getUsedGoogleAccount().firstOrNull()
            try {
                val profiles = accountRepository.getAccountInfo(cookie).lastOrNull()?.takeIf { it.isNotEmpty() }
                    ?: return@withContext false
                val selectedIndex = selectAccountProfile(profiles.map { AccountProfileKey(it.email, it.pageId) },
                    previous?.let { AccountProfileKey(it.email, it.pageId) })
                val netscapeCookie = relayCookiesToNetscape(cookie)
                profiles.forEach { account ->
                    accountRepository.insertGoogleAccount(GoogleAccountEntity(
                        email = profileStorageKey(account.email, account.pageId), name = account.name,
                        thumbnailUrl = account.thumbnails.lastOrNull()?.url.orEmpty(), cache = cookie,
                        isUsed = previous?.let { sameAccountProfile(AccountProfileKey(it.email, it.pageId), AccountProfileKey(account.email, account.pageId)) } == true,
                        netscapeCookie = netscapeCookie, pageId = account.pageId,
                    )).firstOrNull()
                }
                if (selectedIndex == null) {
                    // Keep any existing session usable, but never silently activate a new profile.
                    dataStoreManager.putString(KEY_WEAR_PROFILE_SELECTION_REQUIRED, DataStoreManager.TRUE)
                    dataStoreManager.putString(KEY_WEAR_EXPLICIT_LOGOUT, DataStoreManager.FALSE)
                    dataStoreManager.putString("wear_login_status", "choose_profile")
                    dataStoreManager.putString("wear_login_message", "Choose your YouTube profile on the watch or in companion Settings.")
                } else {
                    val selected = profiles[selectedIndex]
                    val account = accountRepository.getGoogleAccounts().firstOrNull().orEmpty()
                        .first { it.email == profileStorageKey(selected.email, selected.pageId) && it.pageId == selected.pageId }
                    applyUsedAccount(account)
                }
                true
            } catch (error: Exception) {
                withContext(NonCancellable) {
                    dataStoreManager.setCookie(currentCookie, currentPageId)
                    dataStoreManager.setLoggedIn(currentLoggedIn)
                }
                if (error is CancellationException) throw error
                false
            }
        }
    }

    suspend fun setUsedAccount(acc: GoogleAccountEntity): Boolean = sessionMutex.withLock {
        if (signedOut()) return@withLock false
        val latest = accountRepository.getGoogleAccounts().firstOrNull().orEmpty()
            .singleOrNull { it.email == acc.email && it.pageId.orEmpty() == acc.pageId.orEmpty() }
            ?.takeUnless { it.cache.isNullOrBlank() } ?: return@withLock false
        applyUsedAccount(latest)
        true
    }

    private suspend fun applyUsedAccount(acc: GoogleAccountEntity?) {
        withContext(Dispatchers.IO) {
            val all = accountRepository.getGoogleAccounts().firstOrNull().orEmpty()
            all.filter { it.isUsed }.forEach { existing ->
                accountRepository.updateGoogleAccountUsed(existing.email, false).singleOrNull()
            }

            if (acc == null) {
                dataStoreManager.putString("AccountName", "")
                dataStoreManager.putString("AccountThumbUrl", "")
                dataStoreManager.setLoggedIn(false)
                dataStoreManager.setCookie("", null)
                export().delete()
                dataStoreManager.putString(KEY_WEAR_PROFILE_SELECTION_REQUIRED, DataStoreManager.FALSE)
                dataStoreManager.putString("wear_login_status", "")
                dataStoreManager.putString("wear_login_message", "")
                return@withContext
            }

            dataStoreManager.putString("AccountName", acc.name)
            dataStoreManager.putString("AccountThumbUrl", acc.thumbnailUrl)
            accountRepository.updateGoogleAccountUsed(acc.email, true).singleOrNull()

            commonRepository.writeTextToFile(
                acc.netscapeCookie ?: relayCookiesToNetscape(acc.cache.orEmpty()),
                export().path,
            )

            dataStoreManager.setCookie(acc.cache ?: "", acc.pageId)
            dataStoreManager.setLoggedIn(true)
            dataStoreManager.putString(KEY_WEAR_PROFILE_SELECTION_REQUIRED, DataStoreManager.FALSE)
            dataStoreManager.putString("wear_login_status", "success")
            dataStoreManager.putString("wear_login_message", "Signed in with your selected YouTube profile.")
            dataStoreManager.putString(KEY_WEAR_EXPLICIT_LOGOUT, DataStoreManager.FALSE)
        }
    }

    suspend fun logOutAll() = sessionMutex.withLock {
        withContext(Dispatchers.IO) {
            dataStoreManager.putString("wear_login_status", "")
            dataStoreManager.putString(KEY_WEAR_EXPLICIT_LOGOUT, DataStoreManager.TRUE)
            finishSignOut(accountRepository.getGoogleAccounts().firstOrNull().orEmpty())
        }
    }

    private suspend fun finishSignOut(rows: List<GoogleAccountEntity>) {
        rows.forEach { accountRepository.deleteGoogleAccount(it.email) }
        applyUsedAccount(null)
    }
}

/** Keep legacy identifiers readable while preferring the active/new stored form of each profile. */
internal fun uniqueAccountProfiles(accounts: List<GoogleAccountEntity>): List<GoogleAccountEntity> = accounts
    .sortedWith(compareByDescending<GoogleAccountEntity> { it.isUsed }.thenByDescending { it.email == profileStorageKey(it.email, it.pageId) })
    .distinctBy { AccountProfileKey(profileIdentifier(it.email), it.pageId?.takeIf(String::isNotBlank)) }
