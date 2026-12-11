package com.maxrave.kotlinytmusicscraper.utils

import android.content.Context
import com.liskovsoft.sharedutils.prefs.GlobalPreferences

/** Cipher decoding can be the first fallback used; prepare its context before creating a service. */
internal fun <T> withMediaServicePreferences(context: Context, factory: () -> T): T {
    synchronized(GlobalPreferences::class.java) {
        GlobalPreferences.instance(context.applicationContext)
    }
    return factory()
}
