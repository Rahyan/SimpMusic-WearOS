package com.maxrave.common

/** Wire identities shared by extraction, preflight, playback and downloads. */
object PlaybackUserAgents {
    const val WEB = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    const val VISIONOS = "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; US)"
    const val IOS = "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)"
    const val ANDROID = "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11) gzip"
    const val ANDROID_VR = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; en_US; Quest 3) gzip"
    const val TV = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)"
    const val EMBEDDED = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)"
}

data class PlaybackHttpHeaders(val userAgent: String, val origin: String? = null, val referer: String? = null)

fun playbackHttpHeaders(clientId: String?): PlaybackHttpHeaders = when (clientId?.uppercase()) {
    "VISIONOS" -> PlaybackHttpHeaders(PlaybackUserAgents.VISIONOS)
    "IOS" -> PlaybackHttpHeaders(PlaybackUserAgents.IOS, "https://music.youtube.com", "https://music.youtube.com/")
    "ANDROID", "ANDROID_MUSIC" -> PlaybackHttpHeaders(PlaybackUserAgents.ANDROID)
    "ANDROID_VR" -> PlaybackHttpHeaders(PlaybackUserAgents.ANDROID_VR)
    "TVHTML5" -> PlaybackHttpHeaders(PlaybackUserAgents.TV)
    "WEB_EMBEDDED_PLAYER" -> PlaybackHttpHeaders(PlaybackUserAgents.EMBEDDED, "https://www.youtube.com", "https://www.youtube.com/")
    else -> PlaybackHttpHeaders(PlaybackUserAgents.WEB, "https://music.youtube.com", "https://music.youtube.com/")
}
