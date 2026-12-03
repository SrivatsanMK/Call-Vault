package com.callvault.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState

/**
 * Crystal Vault (Suggestion 1) Liquid Glass design tokens supporting Light and Dark variants.
 * Translucent glass layers are decoupled from MaterialTheme.colorScheme.surface so existing
 * AA contrast invariants on semantic controls remain unaffected.
 */
@Immutable
data class CallVaultLiquidGlassStyle(
    val isDark: Boolean,
    val backdropTop: Color,
    val backdropMid: Color,
    val backdropBottom: Color,
    val orbPrimary: Color,
    val orbSecondary: Color,
    val orbAccent: Color,
    val waveTint: Color,
    val cardFillTop: Color,
    val cardFillMid: Color,
    val cardFillBottom: Color,
    val cardStrongTop: Color,
    val cardStrongBottom: Color,
    val glassWell: Color,
    val specularTopLeft: Color,
    val specularMid: Color,
    val specularAccent: Color,
    val specularBottomRight: Color,
    val innerTopHighlight: Color,
    val innerBottomShadow: Color,
    val cardShadowColor: Color,
    val topBarTop: Color,
    val topBarBottom: Color,
    val dividerColor: Color,
    val dockTop: Color,
    val dockBottom: Color,
    val dockActiveLensTop: Color,
    val dockActiveLensBottom: Color,
    val dockActiveLensShadow: Color,
    val dockFadeBottom: Color,
    val primaryGradStart: Color,
    val primaryGradEnd: Color,
    val primaryButtonText: Color,
    val secondaryBtnTop: Color,
    val secondaryBtnBottom: Color,
    val ringTrack: Color,
    val ringGradStart: Color,
    val ringGradEnd: Color,
    val switchOffTrack: Color,
    val switchOffBorder: Color,
    val switchOnGradStart: Color,
    val switchOnGradEnd: Color,
    val hazeTintColor: Color,
    val hazeStrongTintColor: Color,
    val cardBlurRadius: Dp = 24.dp,
    val dockBlurRadius: Dp = 28.dp
) {
    val backdropBrush: Brush
        get() = Brush.linearGradient(
            colors = listOf(backdropTop, backdropMid, backdropBottom)
        )

    val cardBrush: Brush
        get() = Brush.linearGradient(
            colors = listOf(cardFillTop, cardFillMid, cardFillBottom)
        )

    val cardStrongBrush: Brush
        get() = Brush.linearGradient(
            colors = listOf(cardStrongTop, cardStrongBottom)
        )

    val specularBorderBrush: Brush
        get() = Brush.linearGradient(
            colors = listOf(
                specularTopLeft,
                specularMid,
                specularAccent,
                specularBottomRight
            )
        )

    val dockBrush: Brush
        get() = Brush.verticalGradient(
            colors = listOf(dockTop, dockBottom)
        )

    val dockActiveLensBrush: Brush
        get() = Brush.verticalGradient(
            colors = listOf(dockActiveLensTop, dockActiveLensBottom)
        )

    val topBarBrush: Brush
        get() = Brush.verticalGradient(
            colors = listOf(topBarTop, topBarBottom)
        )

    val primaryButtonBrush: Brush
        get() = Brush.linearGradient(
            colors = listOf(primaryGradStart, primaryGradEnd)
        )

    val secondaryButtonBrush: Brush
        get() = Brush.linearGradient(
            colors = listOf(secondaryBtnTop, secondaryBtnBottom)
        )

    val switchOnBrush: Brush
        get() = Brush.linearGradient(
            colors = listOf(switchOnGradStart, switchOnGradEnd)
        )
}

val LightLiquidGlassStyle = CallVaultLiquidGlassStyle(
    isDark = false,
    backdropTop = Color(0xFFE8EFFF),
    backdropMid = Color(0xFFF4F7FF),
    backdropBottom = Color(0xFFE0F7F3),
    orbPrimary = Color(0x6B3D5AFE),
    orbSecondary = Color(0x5C00BFA5),
    orbAccent = Color(0x70729EFF),
    waveTint = Color(0xFF3D5AFE),
    cardFillTop = Color(0xB8FFFFFF),
    cardFillMid = Color(0x75FFFFFF),
    cardFillBottom = Color(0x9EF2F7FF),
    cardStrongTop = Color(0xDBFFFFFF),
    cardStrongBottom = Color(0xAEF5F9FF),
    glassWell = Color(0x88EBF2FF),
    specularTopLeft = Color(0xFCFFFFFF),
    specularMid = Color(0x70FFFFFF),
    specularAccent = Color(0x243D5AFE),
    specularBottomRight = Color(0xD4FFFFFF),
    innerTopHighlight = Color(0xF0FFFFFF),
    innerBottomShadow = Color(0x123D5AFE),
    cardShadowColor = Color(0x2818274B),
    topBarTop = Color(0xCCF0F5FF),
    topBarBottom = Color(0x80F0F5FF),
    dividerColor = Color(0x1E3D5AFE),
    dockTop = Color(0xCCFFFFFF),
    dockBottom = Color(0x96ECF4FF),
    dockActiveLensTop = Color(0xFAFFFFFF),
    dockActiveLensBottom = Color(0xCFE0EAFF),
    dockActiveLensShadow = Color(0x383D5AFE),
    dockFadeBottom = Color(0xBCE8F0FF),
    primaryGradStart = Color(0xFF3D5AFE),
    primaryGradEnd = Color(0xFF5670FF),
    primaryButtonText = Color.White,
    secondaryBtnTop = Color(0xD1FFFFFF),
    secondaryBtnBottom = Color(0x9CEBF2FF),
    ringTrack = Color(0x223D5AFE),
    ringGradStart = Color(0xFF3D5AFE),
    ringGradEnd = Color(0xFF00BFA5),
    switchOffTrack = Color(0xFF7A87A5).copy(alpha = 0.42f),
    switchOffBorder = Color(0xFF6B7794).copy(alpha = 0.55f),
    switchOnGradStart = Color(0xFF3D5AFE),
    switchOnGradEnd = Color(0xFF5B76FF),
    hazeTintColor = Color(0x78FFFFFF),
    hazeStrongTintColor = Color(0x9CF4F7FF)
)

val DarkLiquidGlassStyle = CallVaultLiquidGlassStyle(
    isDark = true,
    backdropTop = Color(0xFF0E1424),
    backdropMid = Color(0xFF131B2E),
    backdropBottom = Color(0xFF0D2024),
    orbPrimary = Color(0x7A3D5AFE),
    orbSecondary = Color(0x5C00BFA5),
    orbAccent = Color(0x57729EFF),
    waveTint = Color(0xFF8C9EFF),
    cardFillTop = Color(0x942C3852),
    cardFillMid = Color(0x78182032),
    cardFillBottom = Color(0x8A223046),
    cardStrongTop = Color(0xC232405E),
    cardStrongBottom = Color(0xB31C263A),
    glassWell = Color(0x8A111828),
    specularTopLeft = Color(0x85FFFFFF),
    specularMid = Color(0x2BFFFFFF),
    specularAccent = Color(0x178C9EFF),
    specularBottomRight = Color(0x57FFFFFF),
    innerTopHighlight = Color(0x52FFFFFF),
    innerBottomShadow = Color(0x4A000000),
    cardShadowColor = Color(0xAD040814),
    topBarTop = Color(0xCC101728),
    topBarBottom = Color(0x78101728),
    dividerColor = Color(0x24FFFFFF),
    dockTop = Color(0xA62C3854),
    dockBottom = Color(0x94161E30),
    dockActiveLensTop = Color(0x40FFFFFF),
    dockActiveLensBottom = Color(0x308C9EFF),
    dockActiveLensShadow = Color(0x573D5AFE),
    dockFadeBottom = Color(0xC40B101D),
    primaryGradStart = Color(0xFF4B68FF),
    primaryGradEnd = Color(0xFF6E88FF),
    primaryButtonText = Color.White,
    secondaryBtnTop = Color(0xA8364462),
    secondaryBtnBottom = Color(0x8E1E283E),
    ringTrack = Color(0x2E8C9EFF),
    ringGradStart = Color(0xFF7C92FF),
    ringGradEnd = Color(0xFF4AE8CC),
    switchOffTrack = Color(0xFF657188).copy(alpha = 0.55f),
    switchOffBorder = Color(0xFF8C98B0).copy(alpha = 0.45f),
    switchOnGradStart = Color(0xFF4B68FF),
    switchOnGradEnd = Color(0xFF758EFF),
    hazeTintColor = Color(0x73141C2E),
    hazeStrongTintColor = Color(0x9E162034)
)

val LocalLiquidGlassStyle = staticCompositionLocalOf { LightLiquidGlassStyle }

/**
 * HazeState capturing the ambient aura backdrop for glass cards and top bars.
 * Nullable so isolated previews and Robolectric tests render safely without a root backdrop.
 */
val LocalBackdropHazeState = compositionLocalOf<HazeState?> { null }

/**
 * HazeState capturing the backdrop + scrollable screen content for floating bottom dock / rail.
 */
val LocalContentHazeState = compositionLocalOf<HazeState?> { null }

/**
 * Extra bottom clearance provided by the floating navigation capsule so list content can scroll
 * visibly behind the translucent dock while allowing final items to clear it completely.
 */
val LocalLiquidGlassBottomPadding = compositionLocalOf { 0.dp }
