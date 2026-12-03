package com.callvault.app.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Brand Colors - CallVault Primary Vault Blue
val VaultBlueLight = Color(0xFF3D5AFE)
val VaultBlueDark = Color(0xFF8C9EFF)

// Secondary - Success / Vault Teal
val VaultTealLight = Color(0xFF00BFA5)
val VaultTealDark = Color(0xFF64FFDA)

// Tertiary - Amber Accent (Pending / In-Progress)
val AmberAccentLight = Color(0xFFFFB300)
val AmberAccentDark = Color(0xFFFFD54F)

// Error Red
val ErrorRedLight = Color(0xFFD32F2F)
val ErrorRedDark = Color(0xFFFF8A80)

// Surfaces & Backgrounds
val BackgroundLight = Color(0xFFF7F8FC)
val BackgroundDark = Color(0xFF0E1117)

val SurfaceLight = Color(0xFFFFFFFF)
val SurfaceDark = Color(0xFF161B22)

val SurfaceVariantLight = Color(0xFFEEF0F7)
val SurfaceVariantDark = Color(0xFF1F2630)

val OnSurfaceLight = Color(0xFF11141A)
val OnSurfaceDark = Color(0xFFE6EAF2)

val OnSurfaceVariantLight = Color(0xFF323844)
val OnSurfaceVariantDark = Color(0xFFD0D5E0)

// Interactive control borders (>= 3:1 against both surface and surfaceVariant)
val OutlineLight = Color(0xFF7A8294)
val OutlineDark = Color(0xFF6B7588)

// Subtle decorative borders & dividers (cards, horizontal dividers)
val OutlineVariantLight = Color(0xFFE2E5EE)
val OutlineVariantDark = Color(0xFF28313E)

// Unchecked Switch track tones (>= 3:1 vs both card colors and >= 3:1 vs onSurfaceVariant thumb)
val SwitchUncheckedTrackLight = Color(0xFF7E879B)
val SwitchUncheckedTrackDark = Color(0xFF657188)

// Material 3 Color Schemes
val CallVaultLightColorScheme = lightColorScheme(
    primary = VaultBlueLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E5FF),
    onPrimaryContainer = Color(0xFF00108A),

    secondary = VaultTealLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCF7F0),
    onSecondaryContainer = Color(0xFF003830),

    tertiary = AmberAccentLight,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFF0C2),
    onTertiaryContainer = Color(0xFF4E3600),

    error = ErrorRedLight,
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),

    background = BackgroundLight,
    onBackground = OnSurfaceLight,

    surface = SurfaceLight,
    onSurface = OnSurfaceLight,

    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,

    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F8FC),
    surfaceContainer = Color(0xFFF1F3F9),
    surfaceContainerHigh = Color(0xFFEAECEF),
    surfaceContainerHighest = OutlineVariantLight,

    outline = OutlineLight,
    outlineVariant = OutlineVariantLight
)

val CallVaultDarkColorScheme = darkColorScheme(
    primary = VaultBlueDark,
    onPrimary = Color(0xFF001894),
    primaryContainer = Color(0xFF233EB8),
    onPrimaryContainer = Color(0xFFDEE1FF),

    secondary = VaultTealDark,
    onSecondary = Color(0xFF00382F),
    secondaryContainer = Color(0xFF005144),
    onSecondaryContainer = Color(0xFF82FFE5),

    tertiary = AmberAccentDark,
    onTertiary = Color(0xFF453000),
    tertiaryContainer = Color(0xFF624600),
    onTertiaryContainer = Color(0xFFFFE088),

    error = ErrorRedDark,
    onError = Color(0xFF680005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),

    background = BackgroundDark,
    onBackground = OnSurfaceDark,

    surface = SurfaceDark,
    onSurface = OnSurfaceDark,

    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,

    surfaceContainerLowest = BackgroundDark,
    surfaceContainerLow = SurfaceDark,
    surfaceContainer = Color(0xFF1A2029),
    surfaceContainerHigh = SurfaceVariantDark,
    surfaceContainerHighest = OutlineVariantDark,

    outline = OutlineDark,
    outlineVariant = OutlineVariantDark
)
