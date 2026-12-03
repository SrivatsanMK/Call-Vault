package com.callvault.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 4dp grid spacing standard for CallVault:
 * - Screen horizontal/vertical padding: 16dp
 * - Space between cards: 12dp
 * - Minimum touch target size: 48dp (Accessibility rule)
 */
@Immutable
data class CallVaultSpacing(
    val xxs: Dp = 2.dp,
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp, // 12dp between cards
    val default: Dp = 16.dp, // 16dp screen padding
    val lg: Dp = 20.dp,
    val xl: Dp = 24.dp,
    val xxl: Dp = 32.dp,
    val xxxl: Dp = 48.dp,
    val minTouchTarget: Dp = 48.dp
)

val LocalSpacing = staticCompositionLocalOf { CallVaultSpacing() }
