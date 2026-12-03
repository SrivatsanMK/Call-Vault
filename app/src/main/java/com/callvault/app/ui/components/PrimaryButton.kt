package com.callvault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.callvault.app.R
import com.callvault.app.ui.theme.CallVaultTheme

/**
 * CallVault Primary Action Button:
 * - Full-round pill shape
 * - Guaranteed min 48dp touch target
 * - Crystal Vault Blue liquid gradient with top specular highlight
 * - Built-in loading state with progress indicator
 * - Defaults to `fullWidth = false` so placing it inside a Row never squeezes sibling content
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    icon: ImageVector? = null,
    fullWidth: Boolean = false,
    colors: ButtonColors = ButtonDefaults.buttonColors(
        containerColor = Color.Transparent,
        contentColor = CallVaultTheme.liquidGlass.primaryButtonText,
        disabledContainerColor = Color.Transparent,
        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(
            alpha = if (CallVaultTheme.liquidGlass.isDark) 0.72f else 0.65f
        )
    )
) {
    val style = CallVaultTheme.liquidGlass
    val isInspection = LocalInspectionMode.current
    val isInteractive = enabled && !isLoading

    val widthModifier = if (fullWidth) {
        modifier.fillMaxWidth()
    } else {
        modifier
    }.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)

    val pillVisualModifier = widthModifier
        .then(
            if (isInteractive && !isInspection) {
                Modifier.shadow(
                    elevation = 8.dp,
                    shape = CircleShape,
                    clip = false,
                    ambientColor = style.primaryGradStart.copy(alpha = 0.38f),
                    spotColor = style.primaryGradStart.copy(alpha = 0.38f)
                )
            } else {
                Modifier
            }
        )
        .clip(CircleShape)
        .then(
            if (isInteractive) {
                Modifier
                    .background(style.primaryButtonBrush)
                    .drawWithContent {
                        drawContent()
                        val insetPx = 1.dp.toPx()
                        drawLine(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.White.copy(alpha = 0.48f),
                                    Color.Transparent
                                )
                            ),
                            start = Offset(size.width * 0.12f, insetPx),
                            end = Offset(size.width * 0.88f, insetPx),
                            strokeWidth = 1.dp.toPx()
                        )
                    }
                    .border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = if (style.isDark) 0.28f else 0.36f),
                        shape = CircleShape
                    )
            } else {
                Modifier
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f))
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f),
                        shape = CircleShape
                    )
            }
        )

    Button(
        onClick = onClick,
        enabled = isInteractive,
        shape = CircleShape,
        colors = colors,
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
        modifier = pillVisualModifier
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (isLoading) {
                val loadingDesc = stringResource(R.string.status_loading)
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(20.dp)
                        .semantics { contentDescription = loadingDesc },
                    strokeWidth = 2.5.dp,
                    color = style.primaryButtonText
                )
            } else {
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
    }
}
