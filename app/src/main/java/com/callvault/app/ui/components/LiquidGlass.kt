package com.callvault.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.callvault.app.ui.theme.CallVaultMotion
import com.callvault.app.ui.theme.CallVaultShapes
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/**
 * Ambient refractive mesh backdrop for Crystal Vault Liquid Glass.
 * Combines a diagonal gradient base, curved subtle wave ribbons, and soft radial light pools
 * so frosted cards, top bars, and the floating dock visibly catch color and depth.
 */
@Composable
fun LiquidGlassBackdrop(
    modifier: Modifier = Modifier
) {
    val style = CallVaultTheme.liquidGlass
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(style.backdropBrush)
    ) {
        val w = size.width
        val h = size.height

        // Subtle curved wave ribbons behind glass panels
        val waveAlpha = if (style.isDark) 0.14f else 0.10f
        val wavePath1 = Path().apply {
            moveTo(-w * 0.10f, h * 0.20f)
            cubicTo(w * 0.26f, h * 0.13f, w * 0.62f, h * 0.32f, w * 1.10f, h * 0.21f)
            lineTo(w * 1.10f, h * 0.46f)
            cubicTo(w * 0.65f, h * 0.54f, w * 0.28f, h * 0.37f, -w * 0.10f, h * 0.46f)
            close()
        }
        drawPath(
            path = wavePath1,
            brush = Brush.linearGradient(
                colors = listOf(
                    style.orbPrimary.copy(alpha = waveAlpha),
                    style.orbSecondary.copy(alpha = waveAlpha * 0.8f),
                    Color.Transparent
                )
            )
        )

        val wavePath2 = Path().apply {
            moveTo(-w * 0.10f, h * 0.66f)
            cubicTo(w * 0.34f, h * 0.59f, w * 0.66f, h * 0.78f, w * 1.10f, h * 0.68f)
            lineTo(w * 1.10f, h * 1.02f)
            lineTo(-w * 0.10f, h * 1.02f)
            close()
        }
        drawPath(
            path = wavePath2,
            brush = Brush.linearGradient(
                colors = listOf(
                    style.orbSecondary.copy(alpha = waveAlpha * 0.9f),
                    style.orbAccent.copy(alpha = waveAlpha),
                    Color.Transparent
                )
            )
        )

        // Smooth radial atmospheric light orbs
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(style.orbPrimary, Color.Transparent),
                center = Offset(w * 0.12f, h * 0.10f),
                radius = w * 0.62f
            ),
            radius = w * 0.62f,
            center = Offset(w * 0.12f, h * 0.10f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(style.orbSecondary, Color.Transparent),
                center = Offset(w * 0.92f, h * 0.38f),
                radius = w * 0.60f
            ),
            radius = w * 0.60f,
            center = Offset(w * 0.92f, h * 0.38f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(style.orbAccent, Color.Transparent),
                center = Offset(w * 0.16f, h * 0.74f),
                radius = w * 0.65f
            ),
            radius = w * 0.65f,
            center = Offset(w * 0.16f, h * 0.74f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(style.orbPrimary.copy(alpha = style.orbPrimary.alpha * 0.75f), Color.Transparent),
                center = Offset(w * 0.85f, h * 0.92f),
                radius = w * 0.55f
            ),
            radius = w * 0.55f,
            center = Offset(w * 0.85f, h * 0.92f)
        )
    }
}

/**
 * Applies Crystal Vault Apple Liquid Glass surface treatment:
 * 1. Soft colored ambient shadow
 * 2. Shape clipping
 * 3. Optional real-time Haze backdrop blur (Android 12+ RenderEffect with <API 31 fallback)
 * 4. Diagonal translucent glass gradient fill
 * 5. Subtle inner top specular reflection & bottom edge depth
 * 6. Diagonal specular rim gradient border
 */
fun Modifier.liquidGlassSurface(
    shape: Shape = CallVaultShapes.medium,
    hazeState: HazeState? = null,
    isStrong: Boolean = false,
    shadowElevation: Dp = 10.dp,
    borderWidth: Dp = 1.25.dp,
    blurRadius: Dp? = null,
    customBrush: Brush? = null,
    customBorder: BorderStroke? = null,
    enableHaze: Boolean = true
): Modifier = composed {
    val style = CallVaultTheme.liquidGlass
    val resolvedHaze = if (enableHaze) hazeState ?: LocalBackdropHazeState.current else null
    val isInspection = LocalInspectionMode.current

    val fillBrush = customBrush ?: if (isStrong) style.cardStrongBrush else style.cardBrush
    val borderStroke = customBorder ?: BorderStroke(borderWidth, style.specularBorderBrush)
    val effectiveBlur = blurRadius ?: if (isStrong) style.dockBlurRadius else style.cardBlurRadius

    val shadowMod = if (shadowElevation > 0.dp && !isInspection) {
        this.shadow(
            elevation = shadowElevation,
            shape = shape,
            clip = false,
            ambientColor = style.cardShadowColor,
            spotColor = style.cardShadowColor
        )
    } else {
        this
    }

    val clipped = shadowMod.clip(shape)

    val hazed = if (resolvedHaze != null && !isInspection) {
        clipped.hazeEffect(
            state = resolvedHaze,
            style = HazeStyle(
                backgroundColor = Color.Transparent,
                tint = HazeTint(if (isStrong) style.hazeStrongTintColor else style.hazeTintColor),
                blurRadius = effectiveBlur,
                noiseFactor = 0.025f
            )
        )
    } else {
        clipped
    }

    hazed
        .background(fillBrush)
        .drawWithContent {
            drawContent()
            val insetPx = 1.dp.toPx()
            // Top inner specular catch-light
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        style.innerTopHighlight,
                        style.innerTopHighlight.copy(alpha = style.innerTopHighlight.alpha * 0.45f),
                        Color.Transparent
                    )
                ),
                start = Offset(x = size.width * 0.08f, y = insetPx),
                end = Offset(x = size.width * 0.92f, y = insetPx),
                strokeWidth = 1.2.dp.toPx()
            )
        }
        .border(borderStroke, shape)
}

/**
 * Circular Liquid Glass droplet button (>= 48dp accessible touch target wrapping a 38dp glass disc).
 */
@Composable
fun LiquidGlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    borderTint: Color? = null,
    content: @Composable () -> Unit
) {
    val style = CallVaultTheme.liquidGlass
    val interactionSource = remember { MutableInteractionSource() }
    val dropletBorder = borderTint?.let { BorderStroke(1.1.dp, it.copy(alpha = 0.45f)) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = false, radius = 22.dp),
                onClick = onClick
            )
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(38.dp)
                .liquidGlassSurface(
                    shape = CircleShape,
                    isStrong = true,
                    shadowElevation = if (style.isDark) 8.dp else 4.dp,
                    borderWidth = 1.1.dp,
                    customBorder = dropletBorder
                )
        ) {
            CompositionLocalProvider(
                LocalContentColor provides if (enabled) tint else tint.copy(alpha = 0.42f)
            ) {
                content()
            }
        }
    }
}

/**
 * Crystal Vault Liquid Glass pill toggle switch:
 * - Guaranteed >= 48dp minimum touch target when interactive
 * - Glossy Vault Blue gradient track when ON; translucent frosted well + visible border when OFF
 * - Convex white droplet thumb with specular sheen and smooth spring motion
 */
@Composable
fun CvSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val style = CallVaultTheme.liquidGlass
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "cv_switch_thumb"
    )
    val trackAlpha = if (enabled) 1f else 0.50f
    val borderColor by animateColorAsState(
        targetValue = when {
            checked && enabled -> style.switchOnGradStart.copy(alpha = 0.70f)
            checked -> style.switchOnGradStart.copy(alpha = 0.35f)
            enabled -> style.switchOffBorder
            else -> style.switchOffBorder.copy(alpha = 0.45f)
        },
        animationSpec = tween(durationMillis = CallVaultMotion.DURATION_FAST),
        label = "cv_switch_border"
    )

    val rowModifier = if (onCheckedChange != null) {
        modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
    } else {
        modifier.defaultMinSize(minWidth = 48.dp, minHeight = 28.dp)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = rowModifier
    ) {
        val trackShape = CircleShape
        val trackModifier = Modifier
            .size(width = 50.dp, height = 30.dp)
            .clip(trackShape)
            .then(
                if (checked) {
                    Modifier.background(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                style.switchOnGradStart.copy(alpha = trackAlpha),
                                style.switchOnGradEnd.copy(alpha = trackAlpha)
                            )
                        )
                    )
                } else {
                    Modifier.background(style.switchOffTrack.copy(alpha = style.switchOffTrack.alpha * trackAlpha))
                }
            )
            .border(width = 1.dp, color = borderColor, shape = trackShape)
            .padding(3.dp)

        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = trackModifier
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                    .size(24.dp)
                    .shadow(
                        elevation = if (enabled) 3.dp else 1.dp,
                        shape = CircleShape,
                        clip = false
                    )
                    .clip(CircleShape)
                    .background(
                        brush = Brush.verticalGradient(
                            colors = if (enabled) {
                                listOf(Color.White, Color(0xFFEFF3FC))
                            } else {
                                listOf(Color.White.copy(alpha = 0.85f), Color(0xFFE0E6F2).copy(alpha = 0.78f))
                            }
                        )
                    )
                    .border(
                        width = 0.75.dp,
                        color = Color.White.copy(alpha = if (enabled) 0.95f else 0.55f),
                        shape = CircleShape
                    )
            )
        }
    }
}
