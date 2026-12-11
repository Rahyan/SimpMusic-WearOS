package com.maxrave.kotlinytmusicscraper

import android.content.Context
import com.liskovsoft.sharedutils.prefs.GlobalPreferences
import com.maxrave.kotlinytmusicscraper.utils.withMediaServicePreferences
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class MediaServicePreferencesTest {
    @Test fun firstCipherServiceReceivesApplicationPreferencesBeforeItIsCreated() {
        val activity = mock(Context::class.java)
        val application = mock(Context::class.java)
        `when`(activity.applicationContext).thenReturn(application)
        val order = mutableListOf<String>()
        mockStatic(GlobalPreferences::class.java).use { preferences ->
            preferences.`when`<GlobalPreferences> { GlobalPreferences.instance(application) }.thenAnswer {
                order += "preferences"
                mock(GlobalPreferences::class.java)
            }
            val service = Any()
            assertSame(service, withMediaServicePreferences(activity) { order += "service"; service })
            assertEquals(listOf("preferences", "service"), order)
            preferences.verify { GlobalPreferences.instance(application) }
            preferences.verifyNoMoreInteractions()
        }
    }

    @Test fun failedPreferencesDoNotCreateAnUnusableServiceAndCanBeRetried() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        var created = false
        mockStatic(GlobalPreferences::class.java).use { preferences ->
            preferences.`when`<GlobalPreferences> { GlobalPreferences.instance(context) }
                .thenThrow(IllegalStateException("Preferences unavailable"))
                .thenReturn(mock(GlobalPreferences::class.java))
            try {
                withMediaServicePreferences(context) { created = true }
                fail("Expected initialization to fail")
            } catch (_: IllegalStateException) { assertFalse(created) }
            withMediaServicePreferences(context) { created = true }
            assertTrue(created)
        }
    }
}
