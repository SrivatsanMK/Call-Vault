package com.callvault.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * CallVault Shapes:
 * - 24dp Crystal Vault squircle cards
 * - 28dp for bottom sheets / dialogs (large & extraLarge)
 * - Full-round (CircleShape / RoundedCornerShape(50)) applied explicitly on pills, chips, buttons, and avatars
 */
val CardCornerRadius = 24.dp
val DialogCornerRadius = 28.dp
val ButtonCornerRadius = 100.dp // Full-round pill

val CallVaultShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(CardCornerRadius), // 24dp cards
    large = RoundedCornerShape(DialogCornerRadius), // 28dp dialogs / bottom sheets
    extraLarge = RoundedCornerShape(28.dp) // 28dp dialogs / bottom sheets (never CircleShape)
)
