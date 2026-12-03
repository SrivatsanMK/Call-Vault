package com.callvault.app.ui.screens.settings

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.theme.CallVaultTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h900dp-xxhdpi")
class AutomaticRetryCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `renders default balanced schedule summary, switch, and captions`() {
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                var enabled by remember { mutableStateOf(true) }
                var schedule by remember { mutableStateOf(RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES) }
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    AutomaticRetryCard(
                        retryEnabled = enabled,
                        retryScheduleMinutes = schedule,
                        onRetryEnabledChange = { enabled = it },
                        onRetryScheduleChange = { schedule = it },
                        saveDebounceMs = 200L
                    )
                }
            }
        }

        composeRule.onNodeWithText("Automatic retry").assertIsDisplayed()
        composeRule.onNodeWithText("Retry failed uploads automatically").assertIsOn()
        composeRule.onNodeWithText("Up to 3 retries over about 1 hour").assertIsDisplayed()
        composeRule.onNodeWithText("Wait 2 minutes after the first failed attempt").assertIsDisplayed()
        composeRule.onNodeWithText("Wait 15 minutes after the second failed attempt").assertIsDisplayed()
        composeRule.onNodeWithText("Add retry").assertIsNotEnabled()

        // Switch off collapses schedule list
        composeRule.onNodeWithText("Retry failed uploads automatically").performClick()
        composeRule.onNodeWithText("Retry failed uploads automatically").assertIsOff()
        composeRule.onNodeWithText("Add retry").assertDoesNotExist()
    }

    @Test
    fun `add and remove rows respect min 1 and max 6 limits with 48dp targets`() {
        var latestSaved: List<Int>? = null
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                var schedule by remember { mutableStateOf(listOf(2, 10)) }
                Column(
                    modifier = Modifier
                        .requiredWidth(360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    AutomaticRetryCard(
                        retryEnabled = true,
                        retryScheduleMinutes = schedule,
                        onRetryEnabledChange = {},
                        onRetryScheduleChange = {
                            schedule = it
                            latestSaved = it
                        },
                        saveDebounceMs = 200L
                    )
                }
            }
        }

        // Remove second row -> drops to 1 row, remove button becomes disabled
        val remove2 = composeRule.onNodeWithContentDescription("Remove Retry 2").performScrollTo()
        assertThat(remove2.getBoundsInRoot().width).isAtLeast(47.5.dp)
        assertThat(remove2.getBoundsInRoot().height).isAtLeast(47.5.dp)
        remove2.performClick()

        composeRule.onNodeWithText("Retry 2").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Remove Retry 1").assertIsNotEnabled()

        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        assertThat(latestSaved).containsExactly(2).inOrder()
        composeRule.onNodeWithText("Saved").performScrollTo().assertIsDisplayed()

        // Add rows up to 3 -> Add retry disables at 3
        val addBtn = composeRule.onNodeWithText("Add retry").performScrollTo()
        assertThat(addBtn.getBoundsInRoot().height).isAtLeast(47.5.dp)
        repeat(2) {
            composeRule.onNodeWithText("Add retry").performScrollTo().assertIsEnabled().performClick()
        }
        composeRule.onNodeWithText("Retry 3").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Add retry").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `unit conversion converts Hours and Days to minutes and updates explanation`() {
        var latestSaved: List<Int>? = null
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                var schedule by remember { mutableStateOf(listOf(2)) }
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    AutomaticRetryCard(
                        retryEnabled = true,
                        retryScheduleMinutes = schedule,
                        onRetryEnabledChange = {},
                        onRetryScheduleChange = {
                            schedule = it
                            latestSaved = it
                        },
                        saveDebounceMs = 200L
                    )
                }
            }
        }

        // 2 Minutes -> switch unit to Hours -> saves 120 minutes
        composeRule.onNodeWithContentDescription("Retry 1 unit").performClick()
        composeRule.onNodeWithText("Hours").performClick()

        composeRule.onNodeWithText("Wait 2 hours after the first failed attempt").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        assertThat(latestSaved).containsExactly(120).inOrder()

        // Switch unit to Days -> saves 2880 minutes (2 days)
        composeRule.onNodeWithContentDescription("Retry 1 unit").performClick()
        composeRule.onNodeWithText("Days").performClick()

        composeRule.onNodeWithText("Wait 2 days after the first failed attempt").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        assertThat(latestSaved).containsExactly(2880).inOrder()
    }

    @Test
    fun `validation rejects invalid numbers and over-30-days without saving`() {
        var saveCalls = 0
        var latestSaved: List<Int>? = null
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                var schedule by remember { mutableStateOf(listOf(10)) }
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    AutomaticRetryCard(
                        retryEnabled = true,
                        retryScheduleMinutes = schedule,
                        onRetryEnabledChange = {},
                        onRetryScheduleChange = {
                            saveCalls++
                            schedule = it
                            latestSaved = it
                        },
                        saveDebounceMs = 200L
                    )
                }
            }
        }

        val numberField = composeRule.onNodeWithContentDescription("Retry 1 Wait")

        // 0 minutes -> invalid, never saved
        numberField.performTextReplacement("0")
        composeRule.onNodeWithText("Wait time must be at least 1 minute").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertThat(saveCalls).isEqualTo(0)

        // Decimal / non-whole -> invalid
        numberField.performTextReplacement("1.5")
        composeRule.onNodeWithText("Use whole numbers only").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertThat(saveCalls).isEqualTo(0)

        // > 30 days (43201 minutes) -> invalid
        numberField.performTextReplacement("43201")
        composeRule.onNodeWithText("Wait time cannot exceed 30 days (43,200 min)").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertThat(saveCalls).isEqualTo(0)

        // Valid 15 -> saves cleanly after debounce
        numberField.performTextReplacement("15")
        composeRule.onNodeWithText("Wait 15 minutes after the first failed attempt").assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        assertThat(saveCalls).isEqualTo(1)
        assertThat(latestSaved).containsExactly(15).inOrder()
        composeRule.onNodeWithText("Saved").assertIsDisplayed()
    }

    @Test
    fun `presets Quick, Balanced, Patient and Reset to default update schedule and summary`() {
        var latestSaved: List<Int>? = null
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                var schedule by remember { mutableStateOf(RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES) }
                Column(
                    modifier = Modifier
                        .requiredWidth(360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    AutomaticRetryCard(
                        retryEnabled = true,
                        retryScheduleMinutes = schedule,
                        onRetryEnabledChange = {},
                        onRetryScheduleChange = {
                            schedule = it
                            latestSaved = it
                        },
                        saveDebounceMs = 150L
                    )
                }
            }
        }

        composeRule.onNodeWithText("Quick").performScrollTo().performClick()
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        assertThat(latestSaved).containsExactlyElementsIn(RetryScheduleConfig.QUICK_PRESET_MINUTES).inOrder()
        composeRule.onNodeWithText("Up to 3 retries over about 21 minutes").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Patient").performScrollTo().performClick()
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        assertThat(latestSaved).containsExactlyElementsIn(RetryScheduleConfig.PATIENT_PRESET_MINUTES).inOrder()
        composeRule.onNodeWithText("Up to 3 retries over about 1 day").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Reset to default").performScrollTo().performClick()
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        assertThat(latestSaved).containsExactlyElementsIn(RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES).inOrder()
        composeRule.onNodeWithText("Up to 3 retries over about 1 hour").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `removing first row preserves second row unit dropdown state via stable keyId`() {
        var latestSaved: List<Int>? = null
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                var schedule by remember { mutableStateOf(listOf(2, 120)) }
                Column(
                    modifier = Modifier
                        .requiredWidth(360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    AutomaticRetryCard(
                        retryEnabled = true,
                        retryScheduleMinutes = schedule,
                        onRetryEnabledChange = {},
                        onRetryScheduleChange = {
                            schedule = it
                            latestSaved = it
                        },
                        saveDebounceMs = 150L
                    )
                }
            }
        }

        // Remove Retry 1 (Minutes); surviving row must keep Hours (2 hours = 120 min), not inherit Minutes
        composeRule.onNodeWithContentDescription("Remove Retry 1").performScrollTo().performClick()
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()
        assertThat(latestSaved).containsExactly(120).inOrder()
        composeRule.onNodeWithText("Wait 2 hours after the first failed attempt").assertIsDisplayed()
    }
}
