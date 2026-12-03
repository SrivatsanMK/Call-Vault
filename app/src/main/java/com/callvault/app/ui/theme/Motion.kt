package com.callvault.app.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * CallVault Motion System:
 * - 200-300ms durations
 * - Emphasized easing curves for vault-like, solid, responsive feel
 * - Shared-axis transitions between screens
 */
object CallVaultMotion {
    const val DURATION_FAST = 200
    const val DURATION_STANDARD = 300

    // Material 3 Emphasized easing curve
    val EmphasizedEasing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)

    val listItemFadeInSpec: FiniteAnimationSpec<Float> = tween(
        durationMillis = DURATION_FAST,
        easing = EmphasizedDecelerate
    )

    val listItemFadeOutSpec: FiniteAnimationSpec<Float> = tween(
        durationMillis = DURATION_FAST,
        easing = EmphasizedAccelerate
    )

    val emptyStateFadeInSpec: FiniteAnimationSpec<Float> = tween(
        durationMillis = DURATION_STANDARD,
        delayMillis = 90,
        easing = EmphasizedDecelerate
    )

    val listItemPlacementSpec: FiniteAnimationSpec<IntOffset> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    val listItemSizeSpec: FiniteAnimationSpec<IntSize> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    /**
     * Shared axis X transition (Forward navigation)
     */
    fun sharedAxisXIn(isForward: Boolean = true): EnterTransition {
        return slideInHorizontally(
            initialOffsetX = { fullWidth -> if (isForward) fullWidth / 4 else -fullWidth / 4 },
            animationSpec = tween(durationMillis = DURATION_STANDARD, easing = EmphasizedDecelerate)
        ) + fadeIn(
            animationSpec = tween(durationMillis = DURATION_FAST, easing = FastOutSlowInEasing)
        )
    }

    /**
     * Shared axis X transition (Exit navigation)
     */
    fun sharedAxisXOut(isForward: Boolean = true): ExitTransition {
        return slideOutHorizontally(
            targetOffsetX = { fullWidth -> if (isForward) -fullWidth / 4 else fullWidth / 4 },
            animationSpec = tween(durationMillis = DURATION_STANDARD, easing = EmphasizedAccelerate)
        ) + fadeOut(
            animationSpec = tween(durationMillis = DURATION_FAST, easing = FastOutSlowInEasing)
        )
    }
}
