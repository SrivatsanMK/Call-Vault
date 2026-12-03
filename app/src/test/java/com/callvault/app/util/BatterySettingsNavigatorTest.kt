package com.callvault.app.util

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BatterySettingsNavigatorTest {

    private class RecordingContext(
        base: Context,
        private val failingActions: Set<String> = emptySet()
    ) : ContextWrapper(base) {
        val launchedIntents = mutableListOf<Intent>()

        override fun startActivity(intent: Intent) {
            if (intent.action in failingActions) {
                throw ActivityNotFoundException("Blocked for test: ${intent.action}")
            }
            launchedIntents.add(intent)
        }
    }

    @Test
    fun `openBatteryOptimizationSettings launches standard battery optimization settings and never restricted prompt`() {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val recordingContext = RecordingContext(activity)

        BatterySettingsNavigator.openBatteryOptimizationSettings(recordingContext)

        assertThat(recordingContext.launchedIntents).hasSize(1)
        val launched = recordingContext.launchedIntents.single()
        assertThat(launched.action).isEqualTo(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        assertThat(launched.action).isNotEqualTo(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
    }

    @Test
    fun `openBatteryOptimizationSettings adds NEW_TASK flag when called with non-Activity context`() {
        val appContext = ApplicationProvider.getApplicationContext<Application>()
        val recordingContext = RecordingContext(appContext)

        BatterySettingsNavigator.openBatteryOptimizationSettings(recordingContext)

        assertThat(recordingContext.launchedIntents).hasSize(1)
        val launched = recordingContext.launchedIntents.single()
        assertThat(launched.action).isEqualTo(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        assertThat(launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK).isEqualTo(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test
    fun `openBatteryOptimizationSettings falls back to App Info and then System Settings when unavailable`() {
        val appContext = ApplicationProvider.getApplicationContext<Application>()

        val fallbackToAppInfo = RecordingContext(
            base = appContext,
            failingActions = setOf(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        )
        BatterySettingsNavigator.openBatteryOptimizationSettings(fallbackToAppInfo)

        assertThat(fallbackToAppInfo.launchedIntents).hasSize(1)
        val appInfoIntent = fallbackToAppInfo.launchedIntents.single()
        assertThat(appInfoIntent.action).isEqualTo(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        assertThat(appInfoIntent.data.toString()).isEqualTo("package:${appContext.packageName}")

        val fallbackToSettings = RecordingContext(
            base = appContext,
            failingActions = setOf(
                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            )
        )
        BatterySettingsNavigator.openBatteryOptimizationSettings(fallbackToSettings)

        assertThat(fallbackToSettings.launchedIntents).hasSize(1)
        assertThat(fallbackToSettings.launchedIntents.single().action).isEqualTo(Settings.ACTION_SETTINGS)
    }
}
