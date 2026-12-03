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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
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
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ProvideTextStyle(MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold)) { title() }
                    val scroll = if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier
                    Box(Modifier.weight(1f, fill = false).then(scroll)) {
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
