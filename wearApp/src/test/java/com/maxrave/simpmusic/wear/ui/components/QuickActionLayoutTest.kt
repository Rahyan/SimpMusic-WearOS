package com.maxrave.simpmusic.wear.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickActionLayoutTest {
    @Test fun twoChipsUseTheLastPixelAndReflowBelowTheBoundary() {
        assertEquals(2, quickActionColumns(width = 187, gap = 8, cellWidth = 89, count = 2))
        assertEquals(2, quickActionColumns(width = 186, gap = 8, cellWidth = 89, count = 2))
        assertEquals(1, quickActionColumns(width = 185, gap = 8, cellWidth = 89, count = 2))
    }

    @Test fun libraryUsesUpToThreeColumnsAndLargerLabelsGetMoreRoom() {
        assertEquals(3, quickActionColumns(196, 8, 60, 6))
        assertEquals(2, quickActionColumns(196, 8, 65, 6))
        assertEquals(1, quickActionColumns(128, 8, 75, 6))
        assertEquals(1, quickActionColumns(128, 8, 160, 1))
    }

    @Test fun adjacentButtonsAlwaysFitAtTheMeasuredTextWidth() {
        for (screen in 128..228) for (required in 48..115) {
            val columns = quickActionColumns(screen, 8, required, 6)
            assertTrue(columns in 1..3)
            assertTrue(columns * required + (columns - 1) * 8 <= screen)
        }
    }
}
