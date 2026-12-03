package com.callvault.app.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.callvault.app.domain.model.ThemePreference

/**
 * CallVault theme wrapper supporting:
 * - Brand vault colors with high-contrast AA rating
 * - Dynamic color (optional, with fixed brand fallback)
 * - Light, Dark, or System mode matching user preference in DataStore
 * - Edge-to-edge system bar coordination
 * - Custom design system tokens (Spacing, StatusColors)
 */
@Composable
fun CallVaultTheme(
    themePreference: ThemePreference = ThemePreference.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themePreference) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }

    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> CallVaultDarkColorScheme
        else -> CallVaultLightColorScheme
    }

    val statusColors = if (darkTheme) DarkStatusColors else LightStatusColors
    val liquidGlass = if (darkTheme) DarkLiquidGlassStyle else LightLiquidGlassStyle
    val spacing = CallVaultSpacing()

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            // WindowInsetsController manages light/dark status & navigation bar icons
            val windowInsetsController = WindowCompat.getInsetsController(window, view)
            // If darkTheme is false (light mode), status bar icons should be dark (appearanceLight = true)
            windowInsetsController.isAppearanceLightStatusBars = !darkTheme
            windowInsetsController.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(
        LocalSpacing provides spacing,
        LocalStatusColors provides statusColors,
        LocalLiquidGlassStyle provides liquidGlass
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CallVaultTypography,
            shapes = CallVaultShapes,
            content = content
        )
    }
}

/**
 * Accessor object for CallVault specific design tokens
 */
object CallVaultTheme {
    val spacing: CallVaultSpacing
        @Composable
        get() = LocalSpacing.current

    val statusColors: CallVaultStatusColors
        @Composable
        get() = LocalStatusColors.current

    val liquidGlass: CallVaultLiquidGlassStyle
        @Composable
        get() = LocalLiquidGlassStyle.current
}
