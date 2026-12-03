package com.callvault.app.ui.screens.history

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.theme.CallVaultTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HistoryDetailBottomSheetTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `bottom sheet renders Timeline plain words and Copy timing report writes redacted text to clipboard`() {
        val base = 1_700_000_000_000L
        val item = HistoryItemModel(
            recordingId = 12L,
            uploadId = "upload-uuid-12",
            originalFilename = "Call_PrivatePerson_+15551234567.m4a",
            maskedFilename = "Recording_12.m4a",
            localUri = "content://media/external/audio/media/12",
            fileSize = 2_450_000L,
            fileFormat = "m4a",
            detectedTimestamp = base,
            uploadStatus = UploadStatus.COMPLETED,
            uploadCompletedAt = base + 83_000L,
            googleDriveFileId = "drive-secret-id-12",
            retryCount = 0,
            errorMessage = null,
            sourceType = SourceType.MEDIASTORE,
            fileModifiedAt = base,
            detectedAt = base + 6_000L,
            readyAt = base + 44_000L,
            uploadEnqueuedAt = base + 45_000L,
            uploadStartedAt = base + 71_000L,
            tokenReadyAt = base + 72_000L,
            folderReadyAt = base + 73_000L
        )

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                HistoryDetailBottomSheet(
                    item = item,
                    maskFilenames = true,
                    onRetry = {},
                    onIgnore = {},
                    onDismiss = {}
                )
            }
        }

        val expectedTimeline =
            "Detected after 6s, Verified after 44s, Upload started after 71s, Finished after 83s"

        composeRule.onNodeWithText("Timeline").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(expectedTimeline).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Copy timing report").performScrollTo().assertIsDisplayed().performClick()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copiedText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()

        assertThat(copiedText).isNotNull()
        assertThat(copiedText).contains("Call Vault Timing Report (Redacted)")
        assertThat(copiedText).contains("Recording: #12")
        assertThat(copiedText).contains(expectedTimeline)
        assertThat(copiedText).doesNotContain("PrivatePerson")
        assertThat(copiedText).doesNotContain("5551234567")
        assertThat(copiedText).doesNotContain("content://")
        assertThat(copiedText).doesNotContain("drive-secret-id-12")
    }

    @Test
    fun `bottom sheet timeline renders ordered attempts and scheduled retry time for RETRY_PENDING`() {
        val base = 1_700_000_000_000L
        val item = HistoryItemModel(
            recordingId = 25L,
            uploadId = "upload-uuid-25",
            originalFilename = "Call_Test.m4a",
            maskedFilename = "Recording_25.m4a",
            localUri = "content://media/external/audio/media/25",
            fileSize = 1_024_000L,
            fileFormat = "m4a",
            detectedTimestamp = base,
            uploadStatus = UploadStatus.RETRY_PENDING,
            uploadCompletedAt = null,
            googleDriveFileId = null,
            retryCount = 2,
            errorMessage = "Network error. Please check your internet connection.",
            sourceType = SourceType.MEDIASTORE,
            lastFailureAt = base + 120_000L,
            nextRetryAt = base + 180_000L
        )

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                HistoryDetailBottomSheet(
                    item = item,
                    maskFilenames = true,
                    onRetry = {},
                    onIgnore = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("Upload Attempt #1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Upload Attempt #2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Retry #2 Scheduled").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `bottom sheet updates retry countdown every minute only while visible`() {
        val base = 1_700_000_000_000L
        var simulatedNow = base
        var providerCalls = 0
        val showSheet = androidx.compose.runtime.mutableStateOf(true)
        val item = HistoryItemModel(
            recordingId = 26L,
            uploadId = "upload-uuid-26",
            originalFilename = "Call_Countdown.m4a",
            maskedFilename = "Recording_26.m4a",
            localUri = "content://media/external/audio/media/26",
            fileSize = 1_024_000L,
            fileFormat = "m4a",
            detectedTimestamp = base,
            uploadStatus = UploadStatus.RETRY_PENDING,
            uploadCompletedAt = null,
            googleDriveFileId = null,
            retryCount = 2,
            errorMessage = "Request timed out while uploading.",
            sourceType = SourceType.MEDIASTORE,
            lastFailureAt = base - 120_000L,
            nextRetryAt = base + 80 * 60_000L
        )

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                if (showSheet.value) {
                    HistoryDetailBottomSheet(
                        item = item,
                        maskFilenames = true,
                        onRetry = {},
                        onIgnore = {},
                        onDismiss = {},
                        maxRetries = 6,
                        currentTimeMillisProvider = {
                            providerCalls++
                            simulatedNow
                        }
                    )
                }
            }
        }

        composeRule.waitForIdle()
        val initialCalls = providerCalls
        com.google.common.truth.Truth.assertThat(initialCalls).isGreaterThan(0)
        composeRule.onAllNodes(
            androidx.compose.ui.test.hasText("Retry 2 of 6 - next try in 1 h 20 min", substring = true)
        )[0].assertIsDisplayed()

        // Advance clock 1 minute -> countdown updates to 1 h 19 min
        simulatedNow += 60_000L
        composeRule.mainClock.advanceTimeBy(60_000L)
        composeRule.waitForIdle()
        val callsAfterMinute = providerCalls
        com.google.common.truth.Truth.assertThat(callsAfterMinute).isGreaterThan(initialCalls)
        composeRule.onAllNodes(
            androidx.compose.ui.test.hasText("Retry 2 of 6 - next try in 1 h 19 min", substring = true)
        )[0].assertIsDisplayed()

        // Dismiss sheet and advance clock 2 more minutes -> coroutine stops polling
        composeRule.runOnIdle { showSheet.value = false }
        composeRule.waitForIdle()
        val callsWhenDismissed = providerCalls
        simulatedNow += 120_000L
        composeRule.mainClock.advanceTimeBy(120_000L)
        composeRule.waitForIdle()
        com.google.common.truth.Truth.assertThat(providerCalls).isEqualTo(callsWhenDismissed)
    }

    @Test
    fun `bottom sheet renders Gave up after retries reason and Retry now button for FAILED`() {
        val base = 1_700_000_000_000L
        var retried = false
        val failedItem = HistoryItemModel(
            recordingId = 27L,
            uploadId = "upload-uuid-27",
            originalFilename = "Call_Failed.m4a",
            maskedFilename = "Recording_27.m4a",
            localUri = "content://media/external/audio/media/27",
            fileSize = 1_024_000L,
            fileFormat = "m4a",
            detectedTimestamp = base,
            uploadStatus = UploadStatus.FAILED,
            uploadCompletedAt = null,
            googleDriveFileId = null,
            retryCount = 6,
            errorMessage = "Gave up after 6 retries: Server temporarily unavailable.",
            sourceType = SourceType.MEDIASTORE
        )

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                HistoryDetailBottomSheet(
                    item = failedItem,
                    maskFilenames = true,
                    onRetry = { retried = true },
                    onIgnore = {},
                    onDismiss = {},
                    maxRetries = 6
                )
            }
        }

        composeRule.onNodeWithText("Gave up after 6 retries").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodes(
            androidx.compose.ui.test.hasText("Server temporarily unavailable.", substring = true)
        )[0].performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Retry now").performScrollTo().assertIsDisplayed().performClick()
        com.google.common.truth.Truth.assertThat(retried).isTrue()
    }

    @Test
    fun `bottom sheet shows Waiting for Wi-Fi, Queued for upload, or Waiting for internet based on network`() {
        val base = 1_700_000_000_000L
        val waitingItem = HistoryItemModel(
            recordingId = 28L,
            uploadId = "upload-uuid-28",
            originalFilename = "Call_Waiting.m4a",
            maskedFilename = "Recording_28.m4a",
            localUri = "content://media/external/audio/media/28",
            fileSize = 1_024_000L,
            fileFormat = "m4a",
            detectedTimestamp = base,
            uploadStatus = UploadStatus.WAITING,
            uploadCompletedAt = null,
            googleDriveFileId = null,
            retryCount = 0,
            errorMessage = null,
            sourceType = SourceType.MEDIASTORE
        )
        val wifiOnlyState = androidx.compose.runtime.mutableStateOf(true)
        val networkState = androidx.compose.runtime.mutableStateOf(HistoryNetworkState.METERED)

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                HistoryDetailBottomSheet(
                    item = waitingItem,
                    maskFilenames = true,
                    onRetry = {},
                    onIgnore = {},
                    onDismiss = {},
                    wifiOnly = wifiOnlyState.value,
                    networkState = networkState.value
                )
            }
        }

        composeRule.onNodeWithText("Waiting for Wi-Fi").assertIsDisplayed()

        // METERED with Mobile data & Wi-Fi -> Queued for upload (NOT Waiting for internet)
        composeRule.runOnIdle { wifiOnlyState.value = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Queued for upload").assertIsDisplayed()
        composeRule.onNodeWithText("Waiting for internet").assertDoesNotExist()

        // OFFLINE with Mobile data & Wi-Fi -> Waiting for internet
        composeRule.runOnIdle { networkState.value = HistoryNetworkState.OFFLINE }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Waiting for internet").assertIsDisplayed()
    }

    @Test
    fun `bottom sheet shows unified one-line diagnostic reason for skipped, stabilizing, and blocked items`() {
        val base = 1_700_000_000_000L
        val skippedOld = HistoryItemModel(
            recordingId = 29L,
            uploadId = null,
            originalFilename = "Call_Old.m4a",
            maskedFilename = "Recording_29.m4a",
            localUri = "content://media/external/audio/media/29",
            fileSize = 1_024_000L,
            fileFormat = "m4a",
            detectedTimestamp = base - 100_000L,
            uploadStatus = UploadStatus.DETECTED,
            uploadCompletedAt = null,
            googleDriveFileId = null,
            retryCount = 0,
            errorMessage = null,
            sourceType = SourceType.MEDIASTORE,
            fileStatus = com.callvault.app.data.local.entity.FileStatus.IGNORED,
            hasUploadRow = false
        )
        val diagContextState = androidx.compose.runtime.mutableStateOf(
            HistoryDiagnosticContext(
                settings = com.callvault.app.domain.model.AppSettings(
                    googleAccountEmail = "u@gmail.com",
                    selectedFolderUri = "content://tree/calls",
                    backupExistingRecordings = false,
                    backupFirstEnabledTimestamp = base
                )
            )
        )
        val itemState = androidx.compose.runtime.mutableStateOf(skippedOld)

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                HistoryDetailBottomSheet(
                    item = itemState.value,
                    maskFilenames = true,
                    onRetry = {},
                    onIgnore = {},
                    onDismiss = {},
                    diagnosticContext = diagContextState.value
                )
            }
        }

        composeRule.onNodeWithText("Skipped: recorded before backup was turned on").assertIsDisplayed()

        // Switch to a WAITING recording blocked behind an active upload #99
        composeRule.runOnIdle {
            diagContextState.value = diagContextState.value.copy(activeUploadingRecordingId = 99L)
            itemState.value = skippedOld.copy(
                recordingId = 30L,
                uploadId = "upload-30",
                uploadStatus = UploadStatus.WAITING,
                fileStatus = com.callvault.app.data.local.entity.FileStatus.READY,
                hasUploadRow = true,
                detectedTimestamp = base + 5_000L
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Blocked behind another recording").assertIsDisplayed()
    }
}
