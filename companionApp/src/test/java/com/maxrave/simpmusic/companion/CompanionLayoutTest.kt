package com.maxrave.simpmusic.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionLayoutTest {
    @Test fun roomyScreensKeepEqualTabs() {
        assertEquals(listOf(90, 90, 90, 90), tabColumnWidths(384, 8, listOf(48, 52, 52, 76)))
        assertEquals(listOf(132, 132), tabColumnWidths(272, 8, listOf(91, 104)))
    }

    @Test fun longerDownloadsLabelCanBorrowWidthWithoutForcingTwoRows() {
        assertEquals(listOf(56, 56, 56, 80), tabColumnWidths(272, 8, listOf(48, 53, 55, 80)))
    }

    @Test fun largeTextUsesTwoAlignedColumnsWithoutLosingAnOddPixel() {
        val widths = tabColumnWidths(273, 8, listOf(92, 112, 100, 140))
        assertEquals(listOf(125, 140), widths)
    }

    @Test fun extremeTextCanWrapWithoutPushingTheOtherTabOffScreen() {
        assertEquals(listOf(104, 104), tabColumnWidths(216, 8, listOf(110, 115, 130, 164)))
    }

    @Test fun resizingKeepsAllLabelsWithinBounds() {
        val labels = listOf(65, 75, 83, 133)
        for (width in 220..900) {
            val columns = tabColumnWidths(width, 8, labels)
            assertEquals(width, columns.sum() + (columns.size - 1) * 8)
            assertTrue(columns.all { it >= 48 })
            if (width >= 83 + 133 + 8) {
                labels.forEachIndexed { index, text -> assertTrue(columns[index % columns.size] >= text) }
            }
        }
    }
}
