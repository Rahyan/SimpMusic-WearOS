package com.maxrave.simpmusic.wear.auth

import android.content.Context
import com.maxrave.common.KEY_WEAR_PROFILE_SELECTION_REQUIRED
import com.maxrave.common.profileStorageKey
import com.maxrave.domain.data.entities.GoogleAccountEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.domain.repository.CommonRepository
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.File
import java.lang.reflect.Proxy

class WearAccountManagerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun startupDeclinesNullEmptyAndWhitespaceCachesWithoutChangingState() = runBlocking {
        for (cache in listOf(null, "", " \t")) {
            for (selected in listOf(true, false)) {
                for (bootstrap in listOf(true, false)) {
                    val profile = personal.copy(cache = cache, isUsed = selected)
                    val state = fixture(profile)
                    val before = state.snapshot()
                    val restored = if (bootstrap) {
                        state.manager.bootstrapSessionAtStartup()
                    } else {
                        state.manager.restoreUsedAccountIfNeeded()
                    }

                    assertEquals("cache=$cache selected=$selected bootstrap=$bootstrap",
                        false to before, restored to state.snapshot())
                    assertEquals(0, state.writes)
                }
            }
        }
    }

    @Test
    fun invalidSelectedProfileDoesNotReplaceEffectiveSessionOrSelectAnotherProfile() = runBlocking {
        val state = fixture(personal.copy(cache = null), brand.copy(isUsed = false))
        state.cookie = "SESSION=synthetic-effective"
        state.pageId = "effective-page"
        state.loggedIn = DataStoreManager.TRUE
        val before = state.snapshot()

        assertFalse(state.manager.restoreUsedAccountIfNeeded())

        assertEquals(before, state.snapshot())
        assertEquals(0, state.writes)
    }

    @Test
    fun bootstrapKeepsExistingEffectiveSessionAheadOfCachedProfile() = runBlocking {
        val state = fixture(personal)
        state.cookie = "SESSION=synthetic-effective"
        state.pageId = "effective-page"
        state.loggedIn = DataStoreManager.TRUE

        assertTrue(state.manager.bootstrapSessionAtStartup())

        assertEquals("SESSION=synthetic-effective", state.cookie)
        assertEquals("effective-page", state.pageId)
        assertEquals(DataStoreManager.TRUE, state.loggedIn)
        assertEquals(listOf(personal), state.accounts.values.toList())
    }

    @Test
    fun matchingEffectiveSessionNeedsNoWrites() = runBlocking {
        val state = fixture(personal)
        state.cookie = requireNotNull(personal.cache)
        state.pageId = personal.pageId.orEmpty()
        state.loggedIn = DataStoreManager.TRUE
        val before = state.snapshot()

        assertTrue(state.manager.restoreUsedAccountIfNeeded())

        assertEquals(before, state.snapshot())
        assertEquals(0, state.writes)
    }

    @Test
    fun restoresAValidLegacyOrCurrentProfile() = runBlocking {
        val legacyBrand = brand.copy(email = personal.email)
        for (profile in listOf(legacyBrand, brand)) {
            val state = fixture(profile)

            assertTrue(state.manager.bootstrapSessionAtStartup())

            assertEquals(profile.cache, state.cookie)
            assertEquals(profile.pageId, state.pageId)
            assertEquals(DataStoreManager.TRUE, state.loggedIn)
            assertEquals(profile.name, state.metadata["AccountName"])
            assertEquals(profile.netscapeCookie, state.export.readText())
            assertEquals(listOf(profile), state.accounts.values.toList())
        }
    }

    @Test
    fun startupHonorsExistingProfileChoiceRequirement() = runBlocking {
        val state = fixture(personal)
        state.metadata[KEY_WEAR_PROFILE_SELECTION_REQUIRED] = DataStoreManager.TRUE
        val before = state.snapshot()

        assertFalse(state.manager.bootstrapSessionAtStartup())
        assertFalse(state.manager.restoreUsedAccountIfNeeded())

        assertEquals(before, state.snapshot())
        assertEquals(0, state.writes)
    }

    @Test
    fun multipleUnselectedProfilesStillRequireAnExplicitChoice() = runBlocking {
        val profiles = listOf(personal.copy(isUsed = false), brand.copy(isUsed = false))
        val state = fixture(*profiles.toTypedArray())
        val before = state.snapshot()

        assertFalse(state.manager.bootstrapSessionAtStartup())

        assertEquals(before, state.snapshot().copy(metadata = before.metadata))
        assertEquals(before.metadata + (KEY_WEAR_PROFILE_SELECTION_REQUIRED to DataStoreManager.TRUE), state.metadata)
        assertEquals(1, state.writes)
    }

    private fun fixture(vararg profiles: GoogleAccountEntity) =
        Fixture(temporaryFolder.newFolder(), profiles.toList())

    private data class Snapshot(
        val cookie: String,
        val pageId: String,
        val loggedIn: String,
        val metadata: Map<String, String>,
        val accounts: List<GoogleAccountEntity>,
        val export: String,
    )

    private class Fixture(directory: File, profiles: List<GoogleAccountEntity>) {
        var cookie = ""
        var pageId = ""
        var loggedIn = DataStoreManager.FALSE
        var writes = 0
            private set
        val metadata = mutableMapOf("AccountName" to "Previous synthetic account", "AccountThumbUrl" to "previous-thumbnail")
        val accounts = profiles.associateByTo(linkedMapOf()) { it.email }
        val export = File(directory, "ytdlp-cookie.txt").apply { writeText("previous synthetic export") }

        private val repository = object : AccountRepository {
            override fun getGoogleAccounts() = flow { emit(accounts.values.toList()) }
            override fun getUsedGoogleAccount() = flow { emit(accounts.values.firstOrNull { it.isUsed }) }
            override fun updateGoogleAccountUsed(email: String, isUsed: Boolean) = flow {
                writes++
                accounts[email] = accounts.getValue(email).copy(isUsed = isUsed)
                emit(1)
            }
            override fun getYouTubeCookie() = error("Unexpected scraper access")
            override fun getAccountInfo(cookie: String) = error("Unexpected validation")
            override fun insertGoogleAccount(googleAccountEntity: GoogleAccountEntity) = error("Unexpected insert")
            override suspend fun deleteGoogleAccount(email: String) = error("Unexpected deletion")
        }
        private val store = fake<DataStoreManager> { method, args ->
            when (method) {
                "getCookie" -> flowOf(cookie)
                "getPageId" -> flowOf(pageId)
                "getLoggedIn" -> flowOf(loggedIn)
                "getString" -> flowOf(metadata[args[0] as String])
                "setCookie" -> {
                    writes++
                    cookie = args[0] as String
                    pageId = (args[1] as String?).orEmpty()
                }
                "setLoggedIn" -> {
                    writes++
                    loggedIn = if (args[0] == true) DataStoreManager.TRUE else DataStoreManager.FALSE
                }
                "putString" -> {
                    writes++
                    metadata[args[0] as String] = args[1] as String
                }
                else -> error("Unexpected store operation $method")
            }
        }
        private val files = fake<CommonRepository> { method, args ->
            check(method == "writeTextToFile")
            assertEquals(export.path, args[1])
            writes++
            export.writeText(args[0] as String)
            true
        }
        private val context = mock(Context::class.java).apply { `when`(filesDir).thenReturn(directory) }
        val manager = WearAccountManager(context, store, repository, files)

        fun snapshot() = Snapshot(cookie, pageId, loggedIn, metadata.toMap(), accounts.values.toList(), export.readText())
    }

    private companion object {
        val personal = GoogleAccountEntity(
            email = "listener@example.invalid",
            name = "Synthetic listener",
            thumbnailUrl = "https://example.invalid/thumbnail",
            cache = "SESSION=synthetic-personal",
            netscapeCookie = "synthetic personal export",
            isUsed = true,
        )
        val brand = personal.copy(
            email = profileStorageKey(personal.email, "synthetic-page"),
            name = "Synthetic brand",
            pageId = "synthetic-page",
            cache = "SESSION=synthetic-brand",
            netscapeCookie = "synthetic brand export",
        )

        inline fun <reified T> fake(crossinline invoke: (String, Array<Any?>) -> Any?): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
                invoke(method.name, args ?: emptyArray())
            } as T
    }
}
