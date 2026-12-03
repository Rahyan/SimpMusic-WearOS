package com.maxrave.simpmusic.companion

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

/** Extra scroll range beneath the overlay, without shrinking the content viewport. */
internal val LocalCompanionDockInset = staticCompositionLocalOf { 0.dp }
