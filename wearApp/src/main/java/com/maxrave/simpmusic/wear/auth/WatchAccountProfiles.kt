package com.maxrave.simpmusic.wear.auth

import android.content.Context
import com.maxrave.common.*
import com.maxrave.domain.data.entities.GoogleAccountEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.domain.repository.CommonRepository
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.context.GlobalContext

internal class WatchAccountProfiles(private val context: Context) {
    private val repository: AccountRepository get() = GlobalContext.get().get()
    private fun key(account: GoogleAccountEntity) = bridgeDigest(account.email + "\n" + account.pageId.orEmpty())
    private fun revision(accounts: List<GoogleAccountEntity>) = bridgeDigest(accounts.sortedBy(::key)
        .joinToString("\n") { "${key(it)}:${it.isUsed}:${it.name}" })

    suspend fun list(): JSONObject {
        val accounts = uniqueAccountProfiles(repository.getGoogleAccounts().first().orEmpty())
        val store: DataStoreManager = GlobalContext.get().get()
        return JSONObject().put("revision", revision(accounts))
            .put("selectionRequired", store.getString(KEY_WEAR_PROFILE_SELECTION_REQUIRED).first() == DataStoreManager.TRUE)
            .put("profiles", JSONArray().also { rows -> accounts.take(100).forEach { account ->
                rows.put(JSONObject().put("id", key(account)).put("name", account.name.take(160))
                    .put("identifier", profileIdentifier(account.email).take(160)).put("selected", account.isUsed))
            } })
    }

    suspend fun select(payload: JSONObject): JSONObject {
        val accounts = uniqueAccountProfiles(repository.getGoogleAccounts().first().orEmpty())
        require(payload.getString("revision") == revision(accounts)) { "Your profiles changed. Reload before choosing one." }
        val selected = accounts.firstOrNull { key(it) == payload.getString("id") } ?: error("Profile not found. Reload your profiles.")
        val changed = WearAccountManager(context, GlobalContext.get().get<DataStoreManager>(), repository,
            GlobalContext.get().get<CommonRepository>()).setUsedAccount(selected)
        check(changed) { "Profile unavailable. Reload your profiles or sign in again." }
        return list()
    }
}
