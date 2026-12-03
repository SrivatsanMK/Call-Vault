package com.callvault.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.callvault.app.ui.theme.CallVaultTheme

internal fun secondaryButtonContentColor(
    colorScheme: ColorScheme,
    enabled: Boolean,
    isDark: Boolean
): Color = if (enabled) {
    colorScheme.onSurface
} else {
    colorScheme.onSurface.copy(alpha = if (isDark) 0.78f else 0.68f)
}

/**
 * CallVault Secondary / Liquid Glass Outlined Action Button:
 * - Full-round pill shape
 * - Guaranteed min 48dp touch target
 * - Frosted Liquid Glass translucent capsule with specular hairline border
 * - Accessible contrast across both enabled and disabled states
 * - Defaults to `fullWidth = false` so placing it inside a Row never squeezes sibling content
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    fullWidth: Boolean = false
) {
    val style = CallVaultTheme.liquidGlass
    val colorScheme = MaterialTheme.colorScheme
    val buttonModifier = if (fullWidth) {
        modifier.fillMaxWidth()
    } else {
        modifier
    }.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)

    val effectiveBrush = if (enabled) {
        style.secondaryButtonBrush
    } else {
        Brush.linearGradient(
            colors = listOf(
                style.secondaryBtnTop.copy(alpha = style.secondaryBtnTop.alpha * 0.72f),
                style.secondaryBtnBottom.copy(alpha = style.secondaryBtnBottom.alpha * 0.72f)
            )
        )
    }

    val effectiveBorder = if (enabled) {
        null
    } else {
        BorderStroke(
            width = 1.dp,
            brush = if (style.isDark) {
                Brush.linearGradient(
                    colors = listOf(
                        style.specularTopLeft.copy(alpha = 0.45f),
                        style.specularBottomRight.copy(alpha = 0.30f)
                    )
                )
            } else {
                Brush.linearGradient(
                    colors = listOf(
                        style.specularTopLeft.copy(alpha = 0.85f),
                        colorScheme.outline.copy(alpha = 0.65f)
                    )
                )
            }
        )
    }

    val glassPillModifier = buttonModifier.liquidGlassSurface(
        shape = CircleShape,
        isStrong = enabled,
        shadowElevation = if (enabled) 4.dp else 0.dp,
        borderWidth = 1.dp,
        customBrush = effectiveBrush,
        customBorder = effectiveBorder
    )

    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = secondaryButtonContentColor(colorScheme, enabled = true, isDark = style.isDark),
            disabledContainerColor = Color.Transparent,
            disabledContentColor = secondaryButtonContentColor(colorScheme, enabled = false, isDark = style.isDark)
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            focusedElevation = 0.dp,
            hoveredElevation = 0.dp,
            disabledElevation = 0.dp
        ),
        contentPadding = PaddingValues(
            horizontal = if (fullWidth) 24.dp else 16.dp,
            vertical = 12.dp
        ),
        modifier = glassPillModifier
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    }
}
