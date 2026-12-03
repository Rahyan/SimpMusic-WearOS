package com.maxrave.simpmusic.wear.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPaginationTest {
    @Test fun keepsAnExistingFullOrPartialPage() {
        assertEquals(20, downloadPageOffset(20, 40))
        assertEquals(40, downloadPageOffset(40, 45))
    }

    @Test fun returnsToTheLastExistingPageAfterRemovals() {
        assertEquals(20, downloadPageOffset(40, 40))
        assertEquals(20, downloadPageOffset(100, 21))
        assertEquals(0, downloadPageOffset(40, 1))
    }

    @Test fun emptyDownloadsReturnToTheFirstPage() {
        assertEquals(0, downloadPageOffset(100, 0))
    }

    @Test fun invalidPaginationIsRejected() {
        assertTrue(runCatching { downloadPageOffset(-1, 20) }.isFailure)
        assertTrue(runCatching { downloadPageOffset(0, -1) }.isFailure)
        assertTrue(runCatching { downloadPageOffset(0, 20, 0) }.isFailure)
    }
}
