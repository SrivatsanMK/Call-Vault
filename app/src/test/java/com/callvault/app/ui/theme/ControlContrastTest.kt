package com.callvault.app.ui.theme

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.SettingToggleRow
import com.callvault.app.ui.components.secondaryButtonContentColor
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ControlContrastTest {

    @get:Rule
    val composeRule = createComposeRule()

    /**
     * WCAG 2.1 contrast ratio helper; composites translucent foreground colors onto [background].
     */
    private fun contrastRatio(foreground: Color, background: Color): Double {
        val opaqueBg = if (background.alpha < 1f) background.copy(alpha = 1f) else background
        val effectiveFg = if (foreground.alpha < 1f) foreground.compositeOver(opaqueBg) else foreground
        val l1 = relativeLuminance(effectiveFg)
        val l2 = relativeLuminance(opaqueBg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val c = channel.toDouble()
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }

    private fun assertSchemeContrasts(scheme: ColorScheme) {
        val tokens = cvSwitchColorTokens(scheme)
        val sliderTokens = cvSliderColorTokens(scheme)
        val cardBackgrounds = listOf(scheme.surface, scheme.surfaceVariant)

        for (cardColor in cardBackgrounds) {
            // Checked switch: thumb vs track >= 3:1, track vs card >= 3:1
            val checkedThumbVsTrack = contrastRatio(tokens.checkedThumbColor, tokens.checkedTrackColor)
            val checkedTrackVsCard = contrastRatio(tokens.checkedTrackColor, cardColor)
            assertThat(checkedThumbVsTrack).isAtLeast(3.0)
            assertThat(checkedTrackVsCard).isAtLeast(3.0)

            // Unchecked switch: thumb vs track >= 3:1, track vs card >= 3:1, border vs card >= 3:1
            val uncheckedThumbVsTrack = contrastRatio(tokens.uncheckedThumbColor, tokens.uncheckedTrackColor)
            val uncheckedTrackVsCard = contrastRatio(tokens.uncheckedTrackColor, cardColor)
            val uncheckedBorderVsCard = contrastRatio(tokens.uncheckedBorderColor, cardColor)
            assertThat(uncheckedThumbVsTrack).isAtLeast(3.0)
            assertThat(uncheckedTrackVsCard).isAtLeast(3.0)
            assertThat(uncheckedBorderVsCard).isAtLeast(3.0)

            // Disabled checked & unchecked: dimmed compared to enabled, yet clearly visible (never blend into card)
            val disabledCheckedTrackOnCard = tokens.disabledCheckedTrackColor.compositeOver(cardColor)
            val disabledCheckedThumbVsTrack = contrastRatio(tokens.disabledCheckedThumbColor, disabledCheckedTrackOnCard)
            val disabledCheckedTrackVsCard = contrastRatio(tokens.disabledCheckedTrackColor, cardColor)
            assertThat(disabledCheckedTrackVsCard).isAtLeast(2.0)
            assertThat(disabledCheckedThumbVsTrack).isAtLeast(2.0)
            assertThat(disabledCheckedTrackVsCard).isLessThan(checkedTrackVsCard)

            val disabledUncheckedTrackOnCard = tokens.disabledUncheckedTrackColor.compositeOver(cardColor)
            val disabledUncheckedThumbVsTrack = contrastRatio(tokens.disabledUncheckedThumbColor, disabledUncheckedTrackOnCard)
            val disabledUncheckedTrackVsCard = contrastRatio(tokens.disabledUncheckedTrackColor, cardColor)
            val disabledUncheckedBorderVsCard = contrastRatio(tokens.disabledUncheckedBorderColor, cardColor)
            assertThat(disabledUncheckedTrackVsCard).isAtLeast(2.0)
            assertThat(disabledUncheckedThumbVsTrack).isAtLeast(2.0)
            assertThat(disabledUncheckedBorderVsCard).isAtLeast(2.0)
            assertThat(disabledUncheckedTrackVsCard).isLessThan(uncheckedTrackVsCard)

            // Control outline >= 3:1 (OutlinedTextField, FilterChip, AssistChip, SegmentedButton, SecondaryButton)
            val outlineVsCard = contrastRatio(scheme.outline, cardColor)
            assertThat(outlineVsCard).isAtLeast(3.0)

            // onSurfaceVariant >= 4.5:1 (Checkbox unchecked border, RadioButton unselected ring, descriptions)
            val onSurfaceVariantVsCard = contrastRatio(scheme.onSurfaceVariant, cardColor)
            assertThat(onSurfaceVariantVsCard).isAtLeast(4.5)

            // Decorative outlineVariant must remain lighter than interactive control outline
            val outlineVariantVsCard = contrastRatio(scheme.outlineVariant, cardColor)
            assertThat(outlineVariantVsCard).isLessThan(outlineVsCard)

            // Slider track & thumb >= 3:1
            assertThat(contrastRatio(sliderTokens.activeTrackColor, cardColor)).isAtLeast(3.0)
            assertThat(contrastRatio(sliderTokens.inactiveTrackColor, cardColor)).isAtLeast(3.0)
            assertThat(contrastRatio(sliderTokens.thumbColor, cardColor)).isAtLeast(3.0)

            // SecondaryButton enabled & disabled text remain AA-legible (>= 4.5:1) against glass button fill
            val isDark = scheme.surface.luminance() < 0.5f
            val glassStyle = if (isDark) DarkLiquidGlassStyle else LightLiquidGlassStyle
            val enabledFill = glassStyle.secondaryBtnTop.compositeOver(cardColor)
            val disabledFill = glassStyle.secondaryBtnTop
                .copy(alpha = glassStyle.secondaryBtnTop.alpha * 0.72f)
                .compositeOver(cardColor)
            val enabledTextContrast = contrastRatio(
                secondaryButtonContentColor(scheme, enabled = true, isDark = isDark),
                enabledFill
            )
            val disabledTextContrast = contrastRatio(
                secondaryButtonContentColor(scheme, enabled = false, isDark = isDark),
                disabledFill
            )
            assertThat(enabledTextContrast).isAtLeast(4.5)
            assertThat(disabledTextContrast).isAtLeast(4.5)
            assertThat(disabledTextContrast).isLessThan(enabledTextContrast)
        }
    }

    @Test
    fun `light and dark switches and controls satisfy contrast ratios on surface and surfaceVariant cards`() {
        assertSchemeContrasts(CallVaultLightColorScheme)
        assertSchemeContrasts(CallVaultDarkColorScheme)
    }

    @Test
    fun `all switch states and audited controls render cleanly in light and dark themes`() {
        var currentTheme by mutableStateOf(ThemePreference.LIGHT)

        composeRule.setContent {
            val theme = currentTheme
            CallVaultTheme(themePreference = theme) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Switch(
                        checked = true,
                        enabled = true,
                        onCheckedChange = {},
                        colors = cvSwitchColors(),
                        modifier = Modifier.testTag("sw_on_$theme")
                    )
                    Switch(
                        checked = false,
                        enabled = true,
                        onCheckedChange = {},
                        colors = cvSwitchColors(),
                        modifier = Modifier.testTag("sw_off_$theme")
                    )
                    Switch(
                        checked = true,
                        enabled = false,
                        onCheckedChange = {},
                        colors = cvSwitchColors(),
                        modifier = Modifier.testTag("sw_dis_on_$theme")
                    )
                    Switch(
                        checked = false,
                        enabled = false,
                        onCheckedChange = {},
                        colors = cvSwitchColors(),
                        modifier = Modifier.testTag("sw_dis_off_$theme")
                    )
                    SettingToggleRow(
                        title = "Row $theme",
                        description = "Description",
                        checked = false,
                        enabled = true,
                        onCheckedChange = {}
                    )
                    Checkbox(checked = false, onCheckedChange = {}, colors = cvCheckboxColors())
                    RadioButton(selected = false, onClick = {}, colors = cvRadioButtonColors())
                    OutlinedTextField(
                        value = "",
                        onValueChange = {},
                        colors = cvOutlinedTextFieldColors(),
                        label = { Text("Input") }
                    )
                    FilterChip(
                        selected = false,
                        onClick = {},
                        border = cvFilterChipBorder(enabled = true, selected = false),
                        label = { Text("Filter") }
                    )
                    AssistChip(
                        onClick = {},
                        border = cvAssistChipBorder(enabled = true),
                        label = { Text("Assist") }
                    )
                    SingleChoiceSegmentedButtonRow {
                        SegmentedButton(
                            selected = false,
                            onClick = {},
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            colors = cvSegmentedButtonColors(),
                            label = { Text("Opt 1") }
                        )
                        SegmentedButton(
                            selected = true,
                            onClick = {},
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            colors = cvSegmentedButtonColors(),
                            label = { Text("Opt 2") }
                        )
                    }
                    Slider(value = 0.5f, onValueChange = {}, colors = cvSliderColors())
                    SecondaryButton(text = "Secondary", onClick = {})
                    SecondaryButton(text = "Retry", enabled = false, onClick = {})
                }
            }
        }

        for (theme in listOf(ThemePreference.LIGHT, ThemePreference.DARK)) {
            currentTheme = theme
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("sw_on_$theme").assertIsDisplayed().assertIsOn()
            composeRule.onNodeWithTag("sw_off_$theme").assertIsDisplayed().assertIsOff()
            composeRule.onNodeWithTag("sw_dis_on_$theme").assertIsDisplayed().assertIsOn()
            composeRule.onNodeWithTag("sw_dis_off_$theme").assertIsDisplayed().assertIsOff()
        }
    }
}
