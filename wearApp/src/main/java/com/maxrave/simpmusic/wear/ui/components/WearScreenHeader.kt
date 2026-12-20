package com.maxrave.simpmusic.wear.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.*

@Composable
fun WearScreenHeader(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null) {
    // Use part of WearList's 16dp leading gutter for the back target on small watches.
    // Move both the target and the title together so the touch area still ends at the label.
    val shift = if (onBack != null && LocalConfiguration.current.screenWidthDp <= 180) 10.dp else 0.dp
    Row(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(-shift),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) IconButton(onClick = onBack, modifier = Modifier.offset(x = -shift).size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), horizontalAlignment = if (onBack == null) Alignment.CenterHorizontally else Alignment.Start) {
            // Fit a single navigation label beside the full-size back target. Keep music titles
            // and longer headings free to wrap, especially at larger accessibility sizes.
            if (onBack != null && subtitle == null && title.none { it.isWhitespace() }) {
                BasicText(
                    text = title,
                    style = LocalTextStyle.current.copy(
                        color = LocalContentColor.current, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold,
                    ),
                    autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 18.sp, stepSize = 0.5.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(title, fontSize = if (onBack == null) 20.sp else 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = if (onBack == null) TextAlign.Center else TextAlign.Start, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
