package com.callvault.app.ui.screens.troubleshooting

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.diagnostics.DiagnosticNextAction
import com.callvault.app.domain.diagnostics.ForceStopAssessment
import com.callvault.app.domain.diagnostics.ForceStopStatus
import com.callvault.app.domain.diagnostics.PipelineHealthSummary
import com.callvault.app.domain.diagnostics.RecordingDiagnosticItem
import com.callvault.app.domain.diagnostics.RecordingDiagnosticReason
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
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h900dp-xxhdpi")
class PipelineDiagnosticsScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `renders health summary, recording reasons, timeline sheet on tap, and copies redacted report`() {
        val now = 1_700_000_000_000L
        val context = ApplicationProvider.getApplicationContext<Context>()
        val recWifi = RecordingDiagnosticItem(
            recordingId = 41L,
            uploadId = "u-41",
            originalFilename = "Call_Secret_+15551234567.m4a",
            maskedFilename = "Recording_41.m4a",
            fileSize = 1_024_000L,
            fileFormat = "m4a",
            detectedTimestamp = now - 300_000L,
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.WAITING,
            hasUploadRow = true,
            retryCount = 0,
            maxRetries = 6,
            nextRetryAt = null,
            errorMessage = null,
            diagnostic = RecordingDiagnosticReason(
                reason = "Waiting for Wi-Fi",
                nextActionLabel = "Connect to Wi-Fi or allow mobile data",
                nextAction = DiagnosticNextAction.OPEN_BACKUP_SETTINGS
            )
        )
        val eventsFor41 = listOf(
            PipelineEventEntity(
                id = 1L,
                recordingId = 41L,
                timestamp = now - 250_000L,
                stage = "UPLOAD",
                result = "SKIPPED",
                reasonCode = "UPLOAD_SKIPPED_WIFI_ONLY",
                details = "wifiOnly=true"
            )
        )
        val reportSample = "Call Vault Diagnostic Report (Redacted)\nPending items: 1"
        var selected by mutableStateOf<RecordingDiagnosticItem?>(null)
        var copiedText = ""

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, 1.0f)) {
                CallVaultTheme(themePreference = ThemePreference.DARK) {
                    PipelineDiagnosticsContent(
                        uiState = PipelineDiagnosticsUiState(
                            healthSummary = PipelineHealthSummary(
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
                                oldestPendingDetectedAt = now - 300_000L,
                                oldestPendingAgeMillis = 300_000L,
                                lastTriggerTimeMillis = now - 400_000L,
                                lastSuccessfulUploadTimeMillis = now - 3_600_000L,
                                forceStopAssessment = ForceStopAssessment(ForceStopStatus.NONE, "No recent force-stop detected"),
                                processStartTimeMillis = now - 5_000_000L
                            ),
                            recordings = listOf(recWifi),
                            filteredRecordings = listOf(recWifi),
                            selectedRecording = selected,
                            selectedRecordingEvents = if (selected != null) eventsFor41 else emptyList(),
                            maskFilenames = true,
                            reportText = reportSample
                        ),
                        snackbarHostState = remember { SnackbarHostState() },
                        onNavigateBack = {},
                        onRefresh = {},
                        onFilterChange = {},
                        onSelectRecording = { selected = it },
                        onExecuteAction = {},
                        onCopyReport = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("Report", reportSample))
                            copiedText = reportSample
                        }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Pipeline Health Summary").assertIsDisplayed()
        composeRule.onNodeWithText("Wi-Fi only").assertIsDisplayed()
        composeRule.onNodeWithText("Copy diagnostic report").performScrollTo().performClick()
        assertThat(copiedText).contains("Call Vault Diagnostic Report (Redacted)")

        composeRule.onNodeWithText("Recording_41.m4a").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Waiting for Wi-Fi").performScrollTo().assertIsDisplayed().performClick()

        composeRule.onNodeWithText("Recording #41 Timeline").assertIsDisplayed()
        composeRule.onNodeWithText("UPLOAD_SKIPPED_WIFI_ONLY").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.onNodeWithText("Recording #41 Timeline").assertDoesNotExist()
    }
}
