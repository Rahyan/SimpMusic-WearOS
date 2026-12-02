package com.maxrave.data.dataStore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.maxrave.common.SELECTED_LANGUAGE
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogLocaleTest {
    private class MemoryStore(initial: Preferences) : DataStore<Preferences> {
        override val data = MutableStateFlow(initial)
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }
    @Test fun unconfiguredInstallUsesEnglishUS() = runBlocking {
        val manager = DataStoreManagerImpl(MemoryStore(emptyPreferences()))
        assertEquals("US", manager.location.first())
        assertEquals("en-US", manager.language.first())
    }
    @Test fun explicitRegionAndLanguageSurvive() = runBlocking {
        val manager = DataStoreManagerImpl(MemoryStore(preferencesOf(
            stringPreferencesKey("location") to "CA", stringPreferencesKey(SELECTED_LANGUAGE) to "fr-CA")))
        assertEquals("CA", manager.location.first())
        assertEquals("fr-CA", manager.language.first())
        manager.setLocation("VN")
        assertEquals("VN", manager.location.first())
    }
}
