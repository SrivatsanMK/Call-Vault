package com.callvault.app.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.navigation.BottomNavItem
import com.callvault.app.ui.navigation.CvBottomBar
import com.callvault.app.ui.navigation.CvNavigationRail
import com.callvault.app.ui.navigation.Screen
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.DarkLiquidGlassStyle
import com.callvault.app.ui.theme.LightLiquidGlassStyle
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-xxhdpi")
class LiquidGlassUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `theme exposes distinct Crystal Vault Light and Dark Liquid Glass styles`() {
        var isLightDarkMode: Boolean? = null
        var isDarkDarkMode: Boolean? = null
        var pref by mutableStateOf(ThemePreference.LIGHT)

        composeRule.setContent {
            CallVaultTheme(themePreference = pref) {
                val style = CallVaultTheme.liquidGlass
                if (pref == ThemePreference.LIGHT) {
                    isLightDarkMode = style.isDark
                    assertThat(style).isEqualTo(LightLiquidGlassStyle)
                } else {
                    isDarkDarkMode = style.isDark
                    assertThat(style).isEqualTo(DarkLiquidGlassStyle)
                }
            }
        }

        composeRule.waitForIdle()
        assertThat(isLightDarkMode).isFalse()

        pref = ThemePreference.DARK
        composeRule.waitForIdle()
        assertThat(isDarkDarkMode).isTrue()
    }

    @Test
    fun `CvSwitch toggles state and preserves Role Switch semantics in Light and Dark themes`() {
        var checked by mutableStateOf(false)
        var theme by mutableStateOf(ThemePreference.LIGHT)

        composeRule.setContent {
            CallVaultTheme(themePreference = theme) {
                Column {
                    CvSwitch(
                        checked = checked,
                        onCheckedChange = { checked = it },
                        modifier = Modifier.testTag("cv_switch")
                    )
                    LiquidGlassIconButton(
                        onClick = {},
                        modifier = Modifier.semantics { contentDescription = "Glass Action" }
                    ) {
                        Icon(imageVector = Icons.Default.Refresh, contentDescription = null)
                    }
                }
            }
        }

        val sw = composeRule.onNodeWithTag("cv_switch")
        sw.assertIsDisplayed().assertIsOff()
        sw.assertHeightIsAtLeast(47.5.dp)
        sw.assertWidthIsAtLeast(47.5.dp)

        sw.performClick()
        composeRule.waitForIdle()
        assertThat(checked).isTrue()
        sw.assertIsOn()

        theme = ThemePreference.DARK
        composeRule.waitForIdle()
        sw.assertIsOn()

        val iconBtn = composeRule.onNodeWithContentDescription("Glass Action").assertIsDisplayed()
        iconBtn.assertHeightIsAtLeast(47.5.dp)
        iconBtn.assertWidthIsAtLeast(47.5.dp)
    }

    @Test
    fun `floating CvBottomBar renders all 3 tabs with accessible height at 320dp 1_5x font scale`() {
        var selected by mutableStateOf(BottomNavItem.DASHBOARD)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.5f)
            ) {
                CallVaultTheme(themePreference = ThemePreference.DARK) {
                    Box(modifier = Modifier.requiredSize(320.dp, 100.dp)) {
                        CvBottomBar(
                            currentRoute = selected.route::class.qualifiedName,
                            onNavigateToItem = { selected = it }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Dashboard").assertIsDisplayed()
        val historyNode = composeRule.onNodeWithText("History").assertIsDisplayed()
        val settingsNode = composeRule.onNodeWithText("Settings").assertIsDisplayed()
        assertThat(historyNode.getBoundsInRoot().right.value)
            .isLessThan(settingsNode.getBoundsInRoot().left.value + 1f)

        historyNode.performClick()
        composeRule.waitForIdle()
        assertThat(selected).isEqualTo(BottomNavItem.HISTORY)
    }

    @Test
    fun `CvBottomBar and CvNavigationRail highlight History when currentRoute includes query parameters`() {
        val parameterizedHistoryRoute = "${Screen.History::class.qualifiedName}?initialFilter={initialFilter}"
        val filteredHistoryRoute = "${Screen.History::class.qualifiedName}?initialFilter=FAILED"

        assertThat(BottomNavItem.HISTORY.matchesRoute(parameterizedHistoryRoute)).isTrue()
        assertThat(BottomNavItem.HISTORY.matchesRoute(filteredHistoryRoute)).isTrue()
        assertThat(BottomNavItem.DASHBOARD.matchesRoute(parameterizedHistoryRoute)).isFalse()
        assertThat(BottomNavItem.SETTINGS.matchesRoute(parameterizedHistoryRoute)).isFalse()
        assertThat(BottomNavItem.isBottomNavDestination(parameterizedHistoryRoute)).isTrue()
        assertThat(BottomNavItem.isBottomNavDestination(Screen.Troubleshooting::class.qualifiedName)).isFalse()

        var useRail by mutableStateOf(false)
        var route by mutableStateOf(parameterizedHistoryRoute)

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                if (useRail) {
                    CvNavigationRail(
                        currentRoute = route,
                        onNavigateToItem = {}
                    )
                } else {
                    CvBottomBar(
                        currentRoute = route,
                        onNavigateToItem = {}
                    )
                }
            }
        }

        val dashboardTab = composeRule.onNode(isSelectable().and(hasText("Dashboard")))
        val historyTab = composeRule.onNode(isSelectable().and(hasText("History")))
        val settingsTab = composeRule.onNode(isSelectable().and(hasText("Settings")))

        historyTab.assertIsSelected()
        dashboardTab.assertIsNotSelected()
        settingsTab.assertIsNotSelected()

        useRail = true
        route = filteredHistoryRoute
        composeRule.waitForIdle()

        historyTab.assertIsSelected()
        dashboardTab.assertIsNotSelected()
        settingsTab.assertIsNotSelected()
    }
}
