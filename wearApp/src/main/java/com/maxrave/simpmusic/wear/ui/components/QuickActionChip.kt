package com.maxrave.simpmusic.wear.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

private val chipPadding = 5.dp
private val inlineIconSize = 22.dp
private val inlineGap = 8.dp

internal data class QuickAction(val label: String, val icon: ImageVector, val onClick: () -> Unit)

internal fun quickActionColumns(width: Int, gap: Int, cellWidth: Int, count: Int): Int =
    (minOf(count, 3) downTo 2).firstOrNull { columns ->
        cellWidth * columns + gap * (columns - 1) <= width
    } ?: 1

/** Give the longest label enough room at the user's text size, including dynamic queue counts. */
@Composable
internal fun QuickActions(vararg actions: QuickAction) {
    val style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 14.sp)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val gap = 8.dp
        val widest = actions.maxOf { measurer.measure(it.label, style, softWrap = false).size.width }
        val cell = with(density) { maxOf(48.dp.roundToPx(), widest + 2 * chipPadding.roundToPx()) }
        val columns = quickActionColumns(constraints.maxWidth, with(density) { gap.roundToPx() }, cell, actions.size)
        val fitsInline = cell + with(density) { inlineIconSize.roundToPx() + inlineGap.roundToPx() } <= constraints.maxWidth
        val compact = maxWidth < 165.dp
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            actions.asList().chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { action ->
                        QuickActionChip(
                            action, style, inline = row.size == 1 && fitsInline,
                            modifier = Modifier.weight(1f).heightIn(min = if (row.size == 1 || compact) 48.dp else 62.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickActionChip(
    action: QuickAction,
    style: TextStyle,
    inline: Boolean,
    modifier: Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(18.dp)
    val button = modifier.clip(shape)
        .background(MaterialTheme.colorScheme.surfaceContainer)
        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .10f), shape)
        .clickable(role = Role.Button) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            action.onClick()
        }.padding(horizontal = chipPadding, vertical = 4.dp)
    val content: @Composable () -> Unit = {
        Icon(action.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(if (inline) inlineIconSize else 20.dp))
        Text(action.label, style = style, color = MaterialTheme.colorScheme.onPrimaryContainer,
            textAlign = TextAlign.Center)
    }
    if (inline) {
        Row(button, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(inlineGap, Alignment.CenterHorizontally)) { content() }
    } else {
        Column(button, horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) { content() }
    }
}
