package com.callvault.app.ui.screens.dashboard

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.callvault.app.R
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.diagnostics.BackgroundPowerAssessment
import com.callvault.app.domain.diagnostics.BackgroundPowerStatus
import com.callvault.app.domain.diagnostics.DiagnosticNextAction
import com.callvault.app.domain.diagnostics.ForceStopAssessment
import com.callvault.app.domain.diagnostics.ForceStopStatus
import com.callvault.app.domain.diagnostics.PipelineHealthSummary
import com.callvault.app.domain.diagnostics.PipelineNetworkState
import com.callvault.app.domain.diagnostics.RecordingDiagnosticItem
import com.callvault.app.domain.diagnostics.RecordingDiagnosticReason
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.source.AccessState
import com.callvault.app.ui.theme.CallVaultTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DashboardBannerPriorityTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val baseSettings = AppSettings(
        googleAccountEmail = "user@gmail.com",
        backupEnabled = true,
        selectedFolderUri = "Recordings/Call",
        selectedFolderDisplayName = "Call",
        wifiOnly = true,
        notificationsEnabled = true,
        isFirstRunSetupCompleted = true
    )

    @Test
    fun `pending over 15 minutes resolves highest priority blocker strictly`() {
        val pendingSummary = PipelineHealthSummary(
            backupEnabled = true,
            driveConnected = true,
            authState = AuthState.CONNECTED,
            folderAccessState = AccessState.OK,
            folderSelected = true,
            mediaPermissionGranted = true,
            notificationsGranted = false,
            batteryOptimizationExempt = false,
            wifiOnly = true,
            pendingCount = 2,
            oldestPendingAgeMillis = 20L * 60_000L
        )

        // 1. Auth expired ("Sign-in needed") beats Folder, Drive full, Waiting for Wi-Fi, Battery, Notifications
        val authRes = DashboardAttentionResolver.resolve(
            settings = baseSettings,
            authState = AuthState.EXPIRED,
            accessState = AccessState.PERMISSION_REVOKED,
            isBatteryExempt = false,
            isAppBackgroundRestricted = true,
            areNotificationsAllowed = false,
            mediaPermissionGranted = false,
            networkState = PipelineNetworkState.METERED,
            healthSummary = pendingSummary,
            diagnosticItems = listOf(diagItem("Google Drive storage is full"), diagItem("Waiting for Wi-Fi")),
            simulatedIssue = VaultAttentionIssue.DRIVE_FULL
        )
        assertThat(authRes.attentionIssue).isEqualTo(VaultAttentionIssue.AUTH_EXPIRED)
        assertThat(authRes.banner?.reasonKey).isEqualTo("Sign-in needed")
        assertThat(authRes.banner?.action).isEqualTo(DashboardBannerAction.REAUTH_DRIVE)

        // 2. Folder permission beats Drive full, Waiting for Wi-Fi, Battery, Notifications
        val folderRes = DashboardAttentionResolver.resolve(
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            accessState = AccessState.PERMISSION_REVOKED,
            isBatteryExempt = false,
            isAppBackgroundRestricted = false,
            areNotificationsAllowed = false,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.METERED,
            healthSummary = pendingSummary,
            diagnosticItems = listOf(diagItem("Google Drive storage is full"), diagItem("Waiting for Wi-Fi")),
            simulatedIssue = null
        )
        assertThat(folderRes.attentionIssue).isEqualTo(VaultAttentionIssue.FOLDER_PERMISSION_LOST)
        assertThat(folderRes.banner?.action).isEqualTo(DashboardBannerAction.FIX_FOLDER)

        // 3. Drive storage full beats Waiting for Wi-Fi, Battery, Notifications
        val driveFullRes = DashboardAttentionResolver.resolve(
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            accessState = AccessState.OK,
            isBatteryExempt = false,
            isAppBackgroundRestricted = false,
            areNotificationsAllowed = false,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.METERED,
            healthSummary = pendingSummary,
            diagnosticItems = listOf(diagItem("Google Drive storage is full"), diagItem("Waiting for Wi-Fi")),
            simulatedIssue = null
        )
        assertThat(driveFullRes.attentionIssue).isEqualTo(VaultAttentionIssue.DRIVE_FULL)
        assertThat(driveFullRes.banner?.reasonKey).isEqualTo("Drive storage full")
        assertThat(driveFullRes.banner?.action).isEqualTo(DashboardBannerAction.MANAGE_DRIVE_STORAGE)

        // 4. Waiting for Wi-Fi beats Battery restrictions & Notifications disabled when >15m
        val wifiRes = DashboardAttentionResolver.resolve(
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            accessState = AccessState.OK,
            isBatteryExempt = false,
            isAppBackgroundRestricted = false,
            areNotificationsAllowed = false,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.METERED,
            healthSummary = pendingSummary,
            diagnosticItems = listOf(diagItem("Waiting for Wi-Fi")),
            simulatedIssue = null
        )
        assertThat(wifiRes.banner?.reasonKey).isEqualTo("Waiting for Wi-Fi")
        assertThat(wifiRes.banner?.titleRes).isEqualTo(R.string.banner_waiting_wifi_title)
        assertThat(wifiRes.banner?.action).isEqualTo(DashboardBannerAction.OPEN_SETTINGS)

        // 5. Battery restrictions / force-stop shows "Battery restrictions may delay uploads" and beats Notifications disabled
        val batteryRes = DashboardAttentionResolver.resolve(
            settings = baseSettings.copy(wifiOnly = false),
            authState = AuthState.CONNECTED,
            accessState = AccessState.OK,
            isBatteryExempt = false,
            isAppBackgroundRestricted = true,
            areNotificationsAllowed = false,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            healthSummary = pendingSummary.copy(
                wifiOnly = false,
                forceStopAssessment = ForceStopAssessment(ForceStopStatus.SUSPECTED_STALLED, "No worker run > 2h", isRecent = true)
            ),
            diagnosticItems = listOf(diagItem("Queued for upload")),
            simulatedIssue = null
        )
        assertThat(batteryRes.attentionIssue).isEqualTo(VaultAttentionIssue.BATTERY_RESTRICTION)
        assertThat(batteryRes.banner?.reasonKey).isEqualTo("Battery restrictions may delay uploads")
        assertThat(batteryRes.banner?.titleRes).isEqualTo(R.string.banner_battery_delay_title)
        assertThat(batteryRes.banner?.action).isEqualTo(DashboardBannerAction.OPEN_TROUBLESHOOTING)
    }

    @Test
    fun `pending under or equal to 15 minutes does not show Waiting for Wi-Fi banner`() {
        val recentSummary = PipelineHealthSummary(
            backupEnabled = true,
            driveConnected = true,
            authState = AuthState.CONNECTED,
            folderAccessState = AccessState.OK,
            folderSelected = true,
            mediaPermissionGranted = true,
            notificationsGranted = true,
            batteryOptimizationExempt = true,
            wifiOnly = true,
            pendingCount = 1,
            oldestPendingAgeMillis = 15L * 60_000L
        )

        val res = DashboardAttentionResolver.resolve(
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            accessState = AccessState.OK,
            isBatteryExempt = true,
            isAppBackgroundRestricted = false,
            areNotificationsAllowed = true,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.METERED,
            healthSummary = recentSummary,
            diagnosticItems = listOf(diagItem("Waiting for Wi-Fi")),
            simulatedIssue = null
        )
        assertThat(res.banner).isNull()
        assertThat(res.attentionIssue).isNull()
    }

    @Test
    fun `dashboard renders single Waiting for Wi-Fi banner and single action button`() {
        val resolution = DashboardAttentionResolver.resolve(
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            accessState = AccessState.OK,
            isBatteryExempt = false,
            isAppBackgroundRestricted = false,
            areNotificationsAllowed = false,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.METERED,
            healthSummary = PipelineHealthSummary(
                backupEnabled = true,
                driveConnected = true,
                authState = AuthState.CONNECTED,
                folderAccessState = AccessState.OK,
                folderSelected = true,
                mediaPermissionGranted = true,
                wifiOnly = true,
                pendingCount = 1,
                oldestPendingAgeMillis = 25L * 60_000L
            ),
            diagnosticItems = listOf(diagItem("Waiting for Wi-Fi")),
            simulatedIssue = null
        )

        var clickedAction: DashboardBannerAction? = null
        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                    DashboardContent(
                        uiState = DashboardUiState(
                            settings = baseSettings,
                            attentionIssue = resolution.attentionIssue,
                            attentionBanner = resolution.banner,
                            showFirstRunChecklist = false
                        ),
                        snackbarHostState = remember { SnackbarHostState() },
                        onRefreshClick = {},
                        onAutomaticBackupChange = {},
                        onAttentionAction = {},
                        onDismissAttention = {},
                        onNavigateToHistoryFiltered = {},
                        onNavigateToConnectDrive = {},
                        onNavigateToFolderSelect = {},
                        onBannerAction = { clickedAction = it.action }
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Waiting for Wi-Fi").assertIsDisplayed()
        composeTestRule.onNodeWithText("Battery restrictions may delay uploads").assertDoesNotExist()
        composeTestRule.onNodeWithText("Upload Settings").assertIsDisplayed().performClick()
        assertThat(clickedAction).isEqualTo(DashboardBannerAction.OPEN_SETTINGS)
    }

    @Test
    fun `healthy OnePlus OEM allowed mode with 0 pending hides Background Restriction Active and force-stop uses WORKER_STOPPED`() {
        val healthyOemPower = BackgroundPowerAssessment.assess(
            isBatteryOptimizationExempt = false,
            isAppBackgroundRestricted = false,
            isAggressiveOem = true,
            oemGuidanceConfirmed = false,
            lastWorkerRunTimestamp = 1_699_999_900_000L,
            nowMillis = 1_700_000_000_000L
        )
        assertThat(healthyOemPower.status).isEqualTo(BackgroundPowerStatus.OEM_ALLOWED)

        val healthyRes = DashboardAttentionResolver.resolve(
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            accessState = AccessState.OK,
            isBatteryExempt = false,
            isAppBackgroundRestricted = false,
            areNotificationsAllowed = true,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            healthSummary = PipelineHealthSummary(
                backupEnabled = true,
                driveConnected = true,
                authState = AuthState.CONNECTED,
                folderAccessState = AccessState.OK,
                folderSelected = true,
                mediaPermissionGranted = true,
                notificationsGranted = true,
                batteryOptimizationExempt = false,
                pendingCount = 0,
                backgroundPowerStatus = BackgroundPowerStatus.OEM_ALLOWED
            ),
            diagnosticItems = emptyList(),
            simulatedIssue = null,
            powerAssessment = healthyOemPower
        )
        assertThat(healthyRes.banner).isNull()
        assertThat(healthyRes.attentionIssue).isNull()

        // Force-stop without >15m pending uses WORKER_STOPPED ("Background Work Interrupted"), not "Exempt Battery"
        val stoppedRes = DashboardAttentionResolver.resolve(
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            accessState = AccessState.OK,
            isBatteryExempt = true,
            isAppBackgroundRestricted = false,
            areNotificationsAllowed = true,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            healthSummary = PipelineHealthSummary(
                backupEnabled = true,
                driveConnected = true,
                authState = AuthState.CONNECTED,
                folderAccessState = AccessState.OK,
                folderSelected = true,
                mediaPermissionGranted = true,
                notificationsGranted = true,
                batteryOptimizationExempt = true,
                pendingCount = 0,
                forceStopAssessment = ForceStopAssessment(
                    status = ForceStopStatus.DETECTED_FORCE_STOP,
                    summary = "Force-stop detected",
                    exitTimestamp = 1_699_999_000_000L,
                    isRecent = true
                )
            ),
            diagnosticItems = emptyList(),
            simulatedIssue = null
        )
        assertThat(stoppedRes.attentionIssue).isEqualTo(VaultAttentionIssue.WORKER_STOPPED)
        assertThat(stoppedRes.banner?.titleRes).isEqualTo(R.string.attention_worker_stopped_title)
        assertThat(stoppedRes.banner?.action).isEqualTo(DashboardBannerAction.OPEN_TROUBLESHOOTING)
        assertThat(stoppedRes.banner?.actionLabelRes).isEqualTo(R.string.attention_worker_stopped_action)

        // Hard OS restriction opens App Settings
        val osRestrictedPower = BackgroundPowerAssessment.assess(
            isBatteryOptimizationExempt = false,
            isAppBackgroundRestricted = true,
            isAggressiveOem = true,
            oemGuidanceConfirmed = true
        )
        val osRestrictedRes = DashboardAttentionResolver.resolve(
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            accessState = AccessState.OK,
            isBatteryExempt = false,
            isAppBackgroundRestricted = true,
            areNotificationsAllowed = true,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            healthSummary = PipelineHealthSummary(
                backupEnabled = true,
                driveConnected = true,
                authState = AuthState.CONNECTED,
                folderAccessState = AccessState.OK,
                folderSelected = true,
                mediaPermissionGranted = true,
                notificationsGranted = true,
                isAppBackgroundRestricted = true,
                pendingCount = 0
            ),
            diagnosticItems = emptyList(),
            simulatedIssue = null,
            powerAssessment = osRestrictedPower
        )
        assertThat(osRestrictedRes.attentionIssue).isEqualTo(VaultAttentionIssue.BATTERY_RESTRICTION)
        assertThat(osRestrictedRes.banner?.action).isEqualTo(DashboardBannerAction.OPEN_APP_SETTINGS)
    }

    @Test
    fun `healthy backlog over 15 minutes does not show generic waiting banner`() {
        val healthyBacklogRes = DashboardAttentionResolver.resolve(
            settings = baseSettings.copy(wifiOnly = false),
            authState = AuthState.CONNECTED,
            accessState = AccessState.OK,
            isBatteryExempt = true,
            isAppBackgroundRestricted = false,
            areNotificationsAllowed = true,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            healthSummary = PipelineHealthSummary(
                backupEnabled = true,
                driveConnected = true,
                authState = AuthState.CONNECTED,
                folderAccessState = AccessState.OK,
                folderSelected = true,
                mediaPermissionGranted = true,
                notificationsGranted = true,
                batteryOptimizationExempt = true,
                wifiOnly = false,
                pendingCount = 1118,
                oldestPendingAgeMillis = 60L * 60_000L
            ),
            diagnosticItems = listOf(diagItem("Queued for upload")),
            simulatedIssue = null
        )

        assertThat(healthyBacklogRes.banner).isNull()
        assertThat(healthyBacklogRes.attentionIssue).isNull()
    }

    private fun diagItem(reason: String) = RecordingDiagnosticItem(
        recordingId = 1L,
        uploadId = "u-1",
        originalFilename = "call.m4a",
        maskedFilename = "Recording_1.m4a",
        fileSize = 24_576L,
        fileFormat = "m4a",
        detectedTimestamp = 1_700_000_000_000L,
        fileStatus = FileStatus.READY,
        uploadStatus = UploadStatus.WAITING,
        hasUploadRow = true,
        retryCount = 0,
        maxRetries = 6,
        nextRetryAt = null,
        errorMessage = null,
        diagnostic = RecordingDiagnosticReason(reason, null, DiagnosticNextAction.NONE)
    )
}
