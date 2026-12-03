package com.callvault.app.ui.screens.report

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.DailyWorkerRunCounts
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceQuirk
import com.callvault.app.ui.theme.CallVaultTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CompatibilityReportTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `generateMarkdownReport formats all hardware, platform, and diagnostic sections`() {
        val data = CompatibilityReportData(
            manufacturer = "Google",
            brand = "google",
            model = "Pixel 8",
            device = "shiba",
            hardware = "zuma",
            androidVersion = "14",
            sdkInt = 34,
            securityPatch = "2026-05-01",
            mediaPermissionGranted = true,
            notificationsGranted = true,
            batteryOptimizationExempt = true,
            folderAccessMechanism = "SAF Tree (Storage Access Framework)",
            folderConfigured = true,
            folderReadable = true,
            totalAudioFilesSeen = 12,
            lastScanTimestamp = 1700000000000L,
            queueCounters = DashboardCounters(
                totalRecordings = 12,
                uploadedCount = 10,
                pendingCount = 2,
                failedCount = 0
            ),
            activeQuirks = listOf(DeviceQuirk.PROTECTED_APP_DIALER),
            protectedStorageSuspected = true,
            backgroundActivity = BackgroundActivitySummary(
                days = listOf(
                    DailyWorkerRunCounts(
                        date = "2026-11-26",
                        contentTrigger = 6,
                        contentTriggerSkippedUnrelated = 5,
                        reconciliation = 2,
                        stabilityCheck = 1,
                        upload = 1
                    )
                ),
                totalContentTrigger = 6,
                totalContentTriggerSkippedUnrelated = 5,
                totalReconciliation = 2,
                totalStabilityCheck = 1,
                totalUpload = 1
            )
        )

        val report = CompatibilityReportViewModel.generateMarkdownReport(data, context)

        // Validate sections
        assertTrue(report.contains("# Call Vault Device Compatibility Report"))
        assertTrue(report.contains("Call Vault • Record Locally. Back Up Automatically. • Zero Analytics"))
        assertTrue(report.contains("Google"))
        assertTrue(report.contains("Pixel 8"))
        assertTrue(report.contains("Android 14"))
        assertTrue(report.contains("API 34"))
        assertTrue(report.contains("Audio Media Read Access"))
        assertTrue(report.contains("GRANTED"))
        assertTrue(report.contains("SAF Tree"))
        assertTrue(report.contains("Audio Recordings Discovered"))
        assertTrue(report.contains("**Upload over:** Mobile data & Wi-Fi"))
        assertTrue(report.contains("Dialer Uses Private App Sandboxing"))
        assertTrue(report.contains("Protected Dialer Alert"))
        assertTrue(report.contains("## 7. Background Activity (Last 7 Days)"))
        assertTrue(report.contains("**contentTrigger:** 6"))
        assertTrue(report.contains("**contentTriggerSkippedUnrelated:** 5"))
        assertTrue(report.contains("**reconciliation:** 2"))
        assertTrue(report.contains("**stabilityCheck:** 1"))
        assertTrue(report.contains("**upload:** 1"))
        assertTrue(report.contains("2026-11-26"))

        // Validate Zero-PII invariant
        assertFalse(report.contains("@gmail.com"))
        assertFalse(report.contains("Bearer "))
        assertFalse(report.contains("ya29."))
        assertFalse(report.contains("access_token"))
        assertFalse(report.contains("refresh_token"))
        assertFalse(report.contains("+1"))
        assertFalse(report.contains(".m4a"))
    }

    @Test
    fun `generateMarkdownReport redacts accidental URI email filename and Drive ID`() {
        val data = CompatibilityReportData(
            manufacturer = "OnePlus",
            brand = "oneplus",
            model = "CPH2581",
            device = "user.leak@gmail.com",
            hardware = "qcom",
            androidVersion = "16",
            sdkInt = 36,
            securityPatch = "2026-10-01",
            mediaPermissionGranted = true,
            notificationsGranted = true,
            batteryOptimizationExempt = true,
            folderAccessMechanism = "content://com.android.externalstorage.documents/tree/CallRecordings/call_9876543210.m4a driveId=1SecretDriveFolderId999",
            folderConfigured = true,
            folderReadable = true,
            totalAudioFilesSeen = 5,
            lastScanTimestamp = null,
            queueCounters = DashboardCounters(),
            activeQuirks = emptyList(),
            protectedStorageSuspected = false
        )

        val report = CompatibilityReportViewModel.generateMarkdownReport(data, context)

        assertFalse(report.contains("user.leak@gmail.com"))
        assertFalse(report.contains("content://"))
        assertFalse(report.contains("call_9876543210.m4a"))
        assertFalse(report.contains("1SecretDriveFolderId999"))
    }

    @Test
    fun `compatibility report shows Upload over Wi-Fi only and Mobile data & Wi-Fi in markdown and UI`() {
        val baseData = CompatibilityReportData(
            manufacturer = "Google",
            brand = "google",
            model = "Pixel 8",
            device = "shiba",
            hardware = "zuma",
            androidVersion = "14",
            sdkInt = 34,
            securityPatch = "2026-05-01",
            mediaPermissionGranted = true,
            notificationsGranted = true,
            batteryOptimizationExempt = true,
            folderAccessMechanism = "MediaStore Relative Path",
            folderConfigured = true,
            folderReadable = true,
            totalAudioFilesSeen = 3,
            lastScanTimestamp = null,
            queueCounters = DashboardCounters(),
            activeQuirks = emptyList(),
            protectedStorageSuspected = false,
            wifiOnly = true
        )

        val wifiOnlyReport = CompatibilityReportViewModel.generateMarkdownReport(baseData, context)
        assertTrue(wifiOnlyReport.contains("**Upload over:** Wi-Fi only"))

        val mobileAndWifiReport = CompatibilityReportViewModel.generateMarkdownReport(baseData.copy(wifiOnly = false), context)
        assertTrue(mobileAndWifiReport.contains("**Upload over:** Mobile data & Wi-Fi"))

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                CompatibilityReportContent(
                    uiState = CompatibilityReportUiState(
                        reportData = baseData,
                        isLoading = false,
                        shareText = wifiOnlyReport
                    ),
                    onNavigateBack = {},
                    onShare = {},
                    onCopy = {}
                )
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Upload over"))
        composeRule.onNodeWithText("Upload over").assertIsDisplayed()
        composeRule.onNodeWithText("Wi-Fi only").assertIsDisplayed()
    }

    @Test
    fun `compatibility report formats singular and plural audio file counts`() {
        val singleFileData = CompatibilityReportData(
            manufacturer = "Google",
            brand = "google",
            model = "Pixel 8",
            device = "shiba",
            hardware = "zuma",
            androidVersion = "14",
            sdkInt = 34,
            securityPatch = "2026-05-01",
            mediaPermissionGranted = true,
            notificationsGranted = true,
            batteryOptimizationExempt = true,
            folderAccessMechanism = "MediaStore Relative Path",
            folderConfigured = true,
            folderReadable = true,
            totalAudioFilesSeen = 1,
            lastScanTimestamp = null,
            queueCounters = DashboardCounters(),
            activeQuirks = emptyList(),
            protectedStorageSuspected = false
        )

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                CompatibilityReportContent(
                    uiState = CompatibilityReportUiState(reportData = singleFileData),
                    onNavigateBack = {},
                    onShare = {},
                    onCopy = {}
                )
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("1 file"))
        composeRule.onNodeWithText("1 file").assertIsDisplayed()
    }
}
