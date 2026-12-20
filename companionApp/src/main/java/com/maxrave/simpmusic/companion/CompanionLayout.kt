package com.maxrave.simpmusic.companion

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** Extra scroll range beneath the overlay, without shrinking the content viewport. */
internal val LocalCompanionDockInset = staticCompositionLocalOf { 0.dp }

/** The Watch player has four tabs, the Phone player has two. Use the actual
 * label widths so narrow screens, font scaling and bold text work alike. */
internal fun tabColumnWidths(width: Int, gap: Int, labels: List<Int>): List<Int> {
    val split = labels.size == 4 && labels.sum() + 3 * gap > width
    val minimum = if (split) listOf(maxOf(labels[0], labels[2]), maxOf(labels[1], labels[3])) else labels
    var remaining = (width - (minimum.size - 1) * gap).coerceAtLeast(0)
    val fits = minimum.sum() <= remaining
    val widths = MutableList(minimum.size) { 0 }
    // Reserve space for the longest labels first. Shorter labels still share
    // the rest equally. With extreme constraints the text can wrap.
    minimum.indices.sortedByDescending { minimum[it] }.forEachIndexed { index, column ->
        val share = remaining / (minimum.size - index)
        widths[column] = if (fits) maxOf(share, minimum[column]) else share
        remaining -= widths[column]
    }
    return widths
}

@Composable
internal fun CompanionTabs(content: @Composable () -> Unit) {
    Layout(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).selectableGroup(),
        content = content,
    ) { tabs, constraints ->
        val gap = 8.dp.roundToPx()
        val widths = tabColumnWidths(constraints.maxWidth, gap, tabs.map { it.maxIntrinsicWidth(Constraints.Infinity) })
        val rows = tabs.mapIndexed { index, tab ->
            tab.measure(Constraints.fixedWidth(widths[index % widths.size]))
        }.chunked(widths.size)
        val heights = rows.map { row -> row.maxOf { it.height } }
        layout(constraints.maxWidth, heights.sum() + (rows.size - 1) * gap) {
            var y = 0
            rows.forEachIndexed { rowIndex, row ->
                var x = 0
                row.forEach { tab ->
                    tab.placeRelative(x, y + (heights[rowIndex] - tab.height) / 2)
                    x += tab.width + gap
                }
                y += heights[rowIndex] + gap
            }
        }
    }
}

@Composable
internal fun CompanionTab(label: String, active: Boolean, onClick: () -> Unit) {
    Action(label, Modifier.semantics {
        role = Role.Tab
        selected = active
    }, primary = active, compact = true, onClick = onClick)
}
