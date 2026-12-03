package com.callvault.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.callvault.app.ui.theme.CallVaultMotion
import com.callvault.app.ui.theme.CallVaultTheme

/**
 * Lottie-free, high-performance animated success checkmark rendered via Compose Canvas.
 * Animates a circle pop followed by a smooth checkmark stroke reveal.
 */
@Composable
fun AnimatedCheckmark(
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    color: Color = CallVaultTheme.statusColors.completed.color,
    circleColor: Color = CallVaultTheme.statusColors.completed.containerColor,
    strokeWidth: Dp = 3.5.dp,
    durationMillis: Int = CallVaultMotion.DURATION_STANDARD
) {
    val progress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = durationMillis,
                easing = FastOutSlowInEasing
            )
        )
    }

    Canvas(modifier = modifier.size(size)) {
        val strokePx = strokeWidth.toPx()
        val radius = (this.size.minDimension - strokePx) / 2
        val center = Offset(this.size.width / 2, this.size.height / 2)

        // Draw background container circle
        drawCircle(
            color = circleColor,
            radius = radius,
            center = center
        )

        // Draw outer accent border circle
        drawCircle(
            color = color,
            radius = radius,
            center = center,
            style = Stroke(width = strokePx * 0.75f)
        )

        // Checkmark path: starts near mid-left, dips to lower-center, shoots to top-right
        val path = Path().apply {
            val startX = center.x - radius * 0.45f
            val startY = center.y + radius * 0.05f
            val midX = center.x - radius * 0.1f
            val midY = center.y + radius * 0.45f
            val endX = center.x + radius * 0.5f
            val endY = center.y - radius * 0.35f

            moveTo(startX, startY)
            lineTo(midX, midY)
            lineTo(endX, endY)
        }

        val pathMeasure = PathMeasure()
        pathMeasure.setPath(path, forceClosed = false)
        val length = pathMeasure.length

        val animatedSegment = Path()
        // Checkmark starts drawing after circle completes half its progress
        val checkProgress = ((progress.value - 0.2f) / 0.8f).coerceIn(0f, 1f)
        pathMeasure.getSegment(0f, length * checkProgress, animatedSegment, true)

        drawPath(
            path = animatedSegment,
            color = color,
            style = Stroke(
                width = strokePx,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}
