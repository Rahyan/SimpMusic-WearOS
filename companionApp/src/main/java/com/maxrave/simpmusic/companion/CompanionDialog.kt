package com.maxrave.simpmusic.companion

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Compact companion modal; content owns its scrolling when it contains a lazy list or form. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun CompanionDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit = {},
    scrollable: Boolean = true,
    dismissible: Boolean = true,
) {
    Dialog(onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false,
        dismissOnBackPress = dismissible, dismissOnClickOutside = dismissible, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime).union(WindowInsets.displayCutout))
            .padding(20.dp), contentAlignment = Alignment.Center) {
            Surface(color = Panel, shape = RoundedCornerShape(16.dp), shadowElevation = 12.dp,
                border = BorderStroke(1.dp, Color.White.copy(alpha = .08f)),
                modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(max = maxHeight)) {
                // On short screens a pinned title and two rows of actions can squeeze
                // the message out entirely. Leave forms with their own scroller alone.
                val scrollTogether = scrollable && maxHeight < 240.dp * LocalDensity.current.fontScale
                val position = rememberScrollState()
                val scroll = if (scrollable) Modifier.verticalScroll(position) else Modifier
                val bar = Muted.copy(alpha = .65f)
                // Keep the scroll cue in the card gutter, clear of the text and buttons.
                val card = Modifier.drawWithContent {
                    drawContent()
                    val range = position.maxValue
                    if (scrollable && range in 1 until Int.MAX_VALUE) {
                        val inset = 16.dp.toPx()
                        val track = size.height - 2 * inset
                        val viewport = position.viewportSize.toFloat()
                        val thumb = track * viewport / (viewport + range)
                        val top = inset + (track - thumb) * position.value / range
                        val x = if (layoutDirection == LayoutDirection.Ltr) size.width - 6.dp.toPx() else 6.dp.toPx()
                        drawLine(bar, Offset(x, top), Offset(x, top + thumb), 2.dp.toPx(), StrokeCap.Round)
                    }
                }.then(if (scrollTogether) scroll else Modifier)
                Column(card.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ProvideTextStyle(MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold)) { title() }
                    val body = if (scrollTogether) Modifier else Modifier.weight(1f, fill = false).then(scroll)
                    Box(body) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp)) { text() }
                    }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        dismissButton(); confirmButton()
                    }
                }
            }
        }
    }
}
