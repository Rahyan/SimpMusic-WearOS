package com.maxrave.simpmusic.wear.auth

import android.content.Context
import com.maxrave.common.Config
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

    /**
     * Startup bootstrap for watch standalone mode.
     *
     * Priority:
     * 1) Existing DataStore cookie (if present) -> mark logged-in immediately.
     * 2) Otherwise restore from used account in DB.
     */
    suspend fun bootstrapSessionAtStartup(): Boolean =
        withContext(Dispatchers.IO) {
            val currentCookie = dataStoreManager.cookie.first()
            val currentPageId = dataStoreManager.pageId.first()
            if (currentCookie.isNotBlank()) {
                dataStoreManager.setCookie(currentCookie, currentPageId)
                dataStoreManager.setLoggedIn(true)

                val used = accountRepository.getUsedGoogleAccount().firstOrNull()
                if (used != null) {
                    dataStoreManager.putString("AccountName", used.name)
                    dataStoreManager.putString("AccountThumbUrl", used.thumbnailUrl)
                    used.netscapeCookie?.let {
                        commonRepository.writeTextToFile(it, File(context.filesDir, "ytdlp-cookie.txt").path)
                    }
                }
                return@withContext true
            }

            restoreUsedAccountIfNeeded()
        }

    /**
     * Restores the previously selected account into DataStore/cookie state.
     *
     * On WearOS this must run early (app start), otherwise repositories may execute with an empty
     * cookie and fail with `LOGIN_REQUIRED` until the user opens account UI.
     */
    suspend fun restoreUsedAccountIfNeeded(): Boolean =
        withContext(Dispatchers.IO) {
            if (dataStoreManager.getString(KEY_WEAR_PROFILE_SELECTION_REQUIRED).first() == DataStoreManager.TRUE) return@withContext false
            val used = accountRepository.getUsedGoogleAccount().firstOrNull()
            val accounts = uniqueAccountProfiles(accountRepository.getGoogleAccounts().firstOrNull().orEmpty())
            val candidate = used ?: accounts.singleOrNull() ?: run {
                if (accounts.size > 1) dataStoreManager.putString(KEY_WEAR_PROFILE_SELECTION_REQUIRED, DataStoreManager.TRUE)
                return@withContext false
            }

            val currentCookie = dataStoreManager.cookie.first()
            val currentPageId = dataStoreManager.pageId.first()
            val currentLoggedIn = dataStoreManager.loggedIn.first() == DataStoreManager.TRUE
            val targetCookie = candidate.cache.orEmpty()
            val targetPageId = candidate.pageId.orEmpty()

            val alreadySynced =
                currentLoggedIn &&
                    currentCookie.isNotBlank() &&
                    currentCookie == targetCookie &&
                    currentPageId == targetPageId
            if (alreadySynced) return@withContext true

            setUsedAccount(candidate)
            true
        }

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

    suspend fun setUsedAccount(acc: GoogleAccountEntity?) = sessionMutex.withLock { applyUsedAccount(acc) }

    private suspend fun applyUsedAccount(acc: GoogleAccountEntity?) {
        withContext(Dispatchers.IO) {
            val all = accountRepository.getGoogleAccounts().lastOrNull()?.orEmpty().orEmpty()
            all.forEach { existing ->
                accountRepository.updateGoogleAccountUsed(existing.email, false).singleOrNull()
            }

            if (acc == null) {
                dataStoreManager.putString("AccountName", "")
                dataStoreManager.putString("AccountThumbUrl", "")
                dataStoreManager.setLoggedIn(false)
                dataStoreManager.setCookie("", null)
                File(context.filesDir, "ytdlp-cookie.txt").delete()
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
                File(context.filesDir, "ytdlp-cookie.txt").path,
            )

            dataStoreManager.setCookie(acc.cache ?: "", acc.pageId)
            dataStoreManager.setLoggedIn(true)
            dataStoreManager.putString(KEY_WEAR_PROFILE_SELECTION_REQUIRED, DataStoreManager.FALSE)
            dataStoreManager.putString("wear_login_status", "success")
            dataStoreManager.putString("wear_login_message", "Signed in with your selected YouTube profile.")
            dataStoreManager.putString(com.maxrave.common.WearCompanionBridge.KEY_WEAR_EXPLICIT_LOGOUT, DataStoreManager.FALSE)
        }
    }

    suspend fun logOutAll() {
        withContext(Dispatchers.IO) {
            dataStoreManager.putString(com.maxrave.common.WearCompanionBridge.KEY_WEAR_EXPLICIT_LOGOUT, DataStoreManager.TRUE)
            accountRepository.getGoogleAccounts().lastOrNull()?.orEmpty()?.forEach { account ->
                accountRepository.deleteGoogleAccount(account.email)
            }
            setUsedAccount(null)
        }
    }
}

/** Keep legacy identifiers readable while preferring the active/new stored form of each profile. */
internal fun uniqueAccountProfiles(accounts: List<GoogleAccountEntity>): List<GoogleAccountEntity> = accounts
    .sortedWith(compareByDescending<GoogleAccountEntity> { it.isUsed }.thenByDescending { it.email == profileStorageKey(it.email, it.pageId) })
    .distinctBy { AccountProfileKey(profileIdentifier(it.email), it.pageId?.takeIf(String::isNotBlank)) }
