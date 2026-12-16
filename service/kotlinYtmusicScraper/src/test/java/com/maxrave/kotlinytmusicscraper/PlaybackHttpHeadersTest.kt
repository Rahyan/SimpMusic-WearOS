package com.maxrave.kotlinytmusicscraper

import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.common.playbackHttpHeaders
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

class PlaybackHttpHeadersTest {
    @Test fun nativeStreamsUseTheExtractingClientsAgentInsteadOfDesktopSafari() {
        val headers = playbackHttpHeaders("VISIONOS")
        assertEquals(YoutubeParsingHelper.getVisionOsUserAgent(Localization("en", "US")), headers.userAgent)
        assertNull(headers.origin); assertNull(headers.referer)
    }
    @Test fun otherClientsStayAlignedAndNamesAreCaseInsensitive() {
        assertEquals(YouTubeClient.WEB_REMIX.userAgent, playbackHttpHeaders("web_remix").userAgent)
        assertEquals(YouTubeClient.ANDROID_MUSIC.userAgent, playbackHttpHeaders("ANDROID_MUSIC").userAgent)
        assertEquals("https://www.youtube.com", playbackHttpHeaders("WEB_EMBEDDED_PLAYER").origin)
    }
}
