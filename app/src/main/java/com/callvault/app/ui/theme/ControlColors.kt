package com.callvault.app.ui.theme

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.components.CvCard

@Immutable
data class CvSwitchColorTokens(
    val checkedThumbColor: Color,
    val checkedTrackColor: Color,
    val checkedBorderColor: Color,
    val uncheckedThumbColor: Color,
    val uncheckedTrackColor: Color,
    val uncheckedBorderColor: Color,
    val disabledCheckedThumbColor: Color,
    val disabledCheckedTrackColor: Color,
    val disabledCheckedBorderColor: Color,
    val disabledUncheckedThumbColor: Color,
    val disabledUncheckedTrackColor: Color,
    val disabledUncheckedBorderColor: Color
)

@Immutable
data class CvSliderColorTokens(
    val thumbColor: Color,
    val activeTrackColor: Color,
    val inactiveTrackColor: Color,
    val disabledThumbColor: Color,
    val disabledActiveTrackColor: Color,
    val disabledInactiveTrackColor: Color
)

/**
 * Computes high-contrast switch colors for [colorScheme] so ON, OFF, and disabled states remain
 * clearly visible against both [ColorScheme.surface] and [ColorScheme.surfaceVariant] cards.
 */
fun cvSwitchColorTokens(colorScheme: ColorScheme): CvSwitchColorTokens {
    val isDark = colorScheme.surface.luminance() < 0.5f
    val uncheckedTrack = if (isDark) SwitchUncheckedTrackDark else SwitchUncheckedTrackLight
    val uncheckedThumb = colorScheme.onSurfaceVariant
    val uncheckedBorder = colorScheme.onSurfaceVariant.copy(alpha = 0.70f)

    return CvSwitchColorTokens(
        checkedThumbColor = colorScheme.onPrimary,
        checkedTrackColor = colorScheme.primary,
        checkedBorderColor = colorScheme.primary,
        uncheckedThumbColor = uncheckedThumb,
        uncheckedTrackColor = uncheckedTrack,
        uncheckedBorderColor = uncheckedBorder,
        disabledCheckedThumbColor = colorScheme.onPrimary.copy(alpha = 0.90f),
        disabledCheckedTrackColor = colorScheme.primary.copy(alpha = 0.55f),
        disabledCheckedBorderColor = colorScheme.primary.copy(alpha = 0.55f),
        disabledUncheckedThumbColor = uncheckedThumb.copy(alpha = 0.65f),
        disabledUncheckedTrackColor = uncheckedTrack.copy(alpha = 0.65f),
        disabledUncheckedBorderColor = uncheckedThumb.copy(alpha = 0.45f)
    )
}

/**
 * Shared Switch colors used by every Switch across Call Vault.
 */
@Composable
fun cvSwitchColors(colorScheme: ColorScheme = MaterialTheme.colorScheme): SwitchColors {
    val tokens = cvSwitchColorTokens(colorScheme)
    return SwitchDefaults.colors(
        checkedThumbColor = tokens.checkedThumbColor,
        checkedTrackColor = tokens.checkedTrackColor,
        checkedBorderColor = tokens.checkedBorderColor,
        uncheckedThumbColor = tokens.uncheckedThumbColor,
        uncheckedTrackColor = tokens.uncheckedTrackColor,
        uncheckedBorderColor = tokens.uncheckedBorderColor,
        disabledCheckedThumbColor = tokens.disabledCheckedThumbColor,
        disabledCheckedTrackColor = tokens.disabledCheckedTrackColor,
        disabledCheckedBorderColor = tokens.disabledCheckedBorderColor,
        disabledUncheckedThumbColor = tokens.disabledUncheckedThumbColor,
        disabledUncheckedTrackColor = tokens.disabledUncheckedTrackColor,
        disabledUncheckedBorderColor = tokens.disabledUncheckedBorderColor
    )
}

@Composable
fun cvCheckboxColors(colorScheme: ColorScheme = MaterialTheme.colorScheme): CheckboxColors =
    CheckboxDefaults.colors(
        checkedColor = colorScheme.primary,
        uncheckedColor = colorScheme.onSurfaceVariant,
        checkmarkColor = colorScheme.onPrimary,
        disabledCheckedColor = colorScheme.primary.copy(alpha = 0.55f),
        disabledUncheckedColor = colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
        disabledIndeterminateColor = colorScheme.primary.copy(alpha = 0.55f)
    )

@Composable
fun cvRadioButtonColors(colorScheme: ColorScheme = MaterialTheme.colorScheme): RadioButtonColors =
    RadioButtonDefaults.colors(
        selectedColor = colorScheme.primary,
        unselectedColor = colorScheme.onSurfaceVariant,
        disabledSelectedColor = colorScheme.primary.copy(alpha = 0.55f),
        disabledUnselectedColor = colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    )

@Composable
fun cvOutlinedTextFieldColors(colorScheme: ColorScheme = MaterialTheme.colorScheme): TextFieldColors =
    OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colorScheme.primary,
        unfocusedBorderColor = colorScheme.outline,
        disabledBorderColor = colorScheme.outline.copy(alpha = 0.55f),
        errorBorderColor = colorScheme.error
    )

@Composable
fun cvFilterChipBorder(
    enabled: Boolean,
    selected: Boolean,
    colorScheme: ColorScheme = MaterialTheme.colorScheme
): BorderStroke = FilterChipDefaults.filterChipBorder(
    enabled = enabled,
    selected = selected,
    borderColor = colorScheme.outline,
    disabledBorderColor = colorScheme.outline.copy(alpha = 0.55f)
)

@Composable
fun cvAssistChipBorder(
    enabled: Boolean,
    colorScheme: ColorScheme = MaterialTheme.colorScheme
): BorderStroke = BorderStroke(
    width = 1.dp,
    color = if (enabled) colorScheme.outline else colorScheme.outline.copy(alpha = 0.55f)
)

fun cvSliderColorTokens(colorScheme: ColorScheme): CvSliderColorTokens =
    CvSliderColorTokens(
        thumbColor = colorScheme.primary,
        activeTrackColor = colorScheme.primary,
        inactiveTrackColor = colorScheme.outline,
        disabledThumbColor = colorScheme.primary.copy(alpha = 0.55f),
        disabledActiveTrackColor = colorScheme.primary.copy(alpha = 0.55f),
        disabledInactiveTrackColor = colorScheme.outline.copy(alpha = 0.50f)
    )

@Composable
fun cvSliderColors(colorScheme: ColorScheme = MaterialTheme.colorScheme): SliderColors {
    val tokens = cvSliderColorTokens(colorScheme)
    return SliderDefaults.colors(
        thumbColor = tokens.thumbColor,
        activeTrackColor = tokens.activeTrackColor,
        inactiveTrackColor = tokens.inactiveTrackColor,
        disabledThumbColor = tokens.disabledThumbColor,
        disabledActiveTrackColor = tokens.disabledActiveTrackColor,
        disabledInactiveTrackColor = tokens.disabledInactiveTrackColor
    )
}

@Composable
fun cvSegmentedButtonColors(colorScheme: ColorScheme = MaterialTheme.colorScheme): SegmentedButtonColors =
    SegmentedButtonDefaults.colors(
        activeContainerColor = colorScheme.primaryContainer,
        activeContentColor = colorScheme.onPrimaryContainer,
        activeBorderColor = colorScheme.outline,
        inactiveContainerColor = colorScheme.surface,
        inactiveContentColor = colorScheme.onSurfaceVariant,
        inactiveBorderColor = colorScheme.outline,
        disabledActiveContainerColor = colorScheme.primaryContainer.copy(alpha = 0.55f),
        disabledActiveContentColor = colorScheme.onPrimaryContainer.copy(alpha = 0.65f),
        disabledActiveBorderColor = colorScheme.outline.copy(alpha = 0.55f),
        disabledInactiveContainerColor = colorScheme.surface,
        disabledInactiveContentColor = colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
        disabledInactiveBorderColor = colorScheme.outline.copy(alpha = 0.55f)
    )

@Composable
private fun SwitchStatesPreviewContent() {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp)
    ) {
        CvCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SwitchStatePreviewRow(label = "On", checked = true, enabled = true)
                SwitchStatePreviewRow(label = "Off", checked = false, enabled = true)
                SwitchStatePreviewRow(label = "Disabled On", checked = true, enabled = false)
                SwitchStatePreviewRow(label = "Disabled Off", checked = false, enabled = false)
            }
        }
    }
}

@Composable
private fun SwitchStatePreviewRow(label: String, checked: Boolean, enabled: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.50f)
        )
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null,
            colors = cvSwitchColors()
        )
    }
}

@Preview(
    name = "Switch States - Light",
    widthDp = 320,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SwitchStatesLightPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        SwitchStatesPreviewContent()
    }
}

@Preview(
    name = "Switch States - Dark",
    widthDp = 320,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SwitchStatesDarkPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        SwitchStatesPreviewContent()
    }
}
