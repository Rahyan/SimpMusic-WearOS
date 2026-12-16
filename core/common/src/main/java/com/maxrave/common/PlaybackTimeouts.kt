package com.maxrave.common

/** One bounded lookup, followed by enough time for the destination to buffer audio. */
object PlaybackTimeouts {
    const val NATIVE_LOOKUP_MS = 20_000L
    const val COLD_GUEST_MS = 60_000L
    const val WARM_GUEST_MS = 20_000L
    const val EMBEDDED_LOOKUP_MS = NATIVE_LOOKUP_MS + COLD_GUEST_MS + 2_000L
    const val LEGACY_LOOKUP_MS = 42_000L
    const val SOURCE_LOOKUP_MS = EMBEDDED_LOOKUP_MS + 3_000L
    const val HANDOFF_PREPARATION_MS = SOURCE_LOOKUP_MS + 8_000L
    const val DOWNLOAD_LOOKUP_MS = SOURCE_LOOKUP_MS + 3_000L
    fun sourceLookupMs(embedded: Boolean): Long = if (embedded) SOURCE_LOOKUP_MS else LEGACY_LOOKUP_MS + 3_000L
}
