package com.callvault.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CardElevation
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.callvault.app.ui.theme.CallVaultShapes
import com.callvault.app.ui.theme.CallVaultTheme

/**
 * CallVault Standard Container Card:
 * - 24dp Crystal Vault squircle corners (configurable)
 * - Translucent Liquid Glass backdrop blur + multi-stop glass gradient
 * - Diagonal white specular rim highlight & subtle ambient shadow
 * - Accessible minimum touch sizing when clickable
 * - Supports onClick and onLongClick
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CvCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    shape: Shape = CallVaultShapes.medium,
    border: BorderStroke? = null,
    colors: CardColors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface
    ),
    elevation: CardElevation = CardDefaults.cardElevation(
        defaultElevation = 0.dp,
        pressedElevation = 2.dp,
        hoveredElevation = 1.dp
    ),
    customBrush: Brush? = null,
    isStrong: Boolean = false,
    enableHaze: Boolean = true,
    contentPadding: Dp = CallVaultTheme.spacing.default,
    content: @Composable () -> Unit
) {
    val style = CallVaultTheme.liquidGlass
    val glassModifier = modifier.liquidGlassSurface(
        shape = shape,
        isStrong = isStrong,
        shadowElevation = if (style.isDark) 12.dp else 9.dp,
        borderWidth = 1.25.dp,
        customBrush = customBrush,
        customBorder = border,
        enableHaze = enableHaze
    )

    val interactiveModifier = if (onClick != null || onLongClick != null) {
        glassModifier.combinedClickable(
            role = Role.Button,
            onClickLabel = onClickLabel,
            onClick = onClick ?: {},
            onLongClick = onLongClick
        )
    } else {
        glassModifier
    }

    Box(modifier = interactiveModifier.padding(contentPadding)) {
        CompositionLocalProvider(LocalContentColor provides colors.contentColor) {
            content()
        }
    }
}
