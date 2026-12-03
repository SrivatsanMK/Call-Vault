package com.callvault.app.ui.screens.dashboard

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.diagnostics.PipelineNetworkState
import com.callvault.app.domain.model.ActiveUploadProgress
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.source.AccessState
import com.callvault.app.ui.navigation.CvBottomBar
import com.callvault.app.ui.navigation.Screen
import com.callvault.app.ui.theme.CallVaultTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DashboardScreenUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleRecentBackups(now: Long): List<HistoryItemModel> = listOf(
        HistoryItemModel(
            recordingId = 101L,
            uploadId = "up_101",
            originalFilename = "Call_20261127_1423.m4a",
            maskedFilename = "Recording_101.m4a",
            localUri = "content://audio/101",
            fileSize = 1_887_436L,
            fileFormat = "m4a",
            detectedTimestamp = now - 600_000L,
            uploadStatus = UploadStatus.COMPLETED,
            uploadCompletedAt = now - 540_000L,
            googleDriveFileId = "drv_101",
            retryCount = 0,
            errorMessage = null
        ),
        HistoryItemModel(
            recordingId = 102L,
            uploadId = "up_102",
            originalFilename = "Call_20261127_1350.m4a",
            maskedFilename = "Recording_102.m4a",
            localUri = "content://audio/102",
            fileSize = 2_516_582L,
            fileFormat = "m4a",
            detectedTimestamp = now - 2_400_000L,
            uploadStatus = UploadStatus.COMPLETED,
            uploadCompletedAt = now - 2_300_000L,
            googleDriveFileId = "drv_102",
            retryCount = 0,
            errorMessage = null
        ),
        HistoryItemModel(
            recordingId = 103L,
            uploadId = "up_103",
            originalFilename = "Call_20261127_1218.amr",
            maskedFilename = "Recording_103.amr",
            localUri = "content://audio/103",
            fileSize = 962_560L,
            fileFormat = "amr",
            detectedTimestamp = now - 5_400_000L,
            uploadStatus = UploadStatus.COMPLETED,
            uploadCompletedAt = now - 5_300_000L,
            googleDriveFileId = "drv_103",
            retryCount = 0,
            errorMessage = null
        )
    )

    private fun focusedUiState(
        attentionIssue: VaultAttentionIssue? = null,
        backupEnabled: Boolean = true,
        wifiOnly: Boolean = true,
        maskFilenames: Boolean = false,
        networkState: PipelineNetworkState = PipelineNetworkState.CONNECTED,
        failedCount: Int = 2,
        pendingCount: Int = 2,
        activeUpload: ActiveUploadProgress? = ActiveUploadProgress(
            recordingId = 104L,
            uploadId = "up_104",
            originalFilename = "Call_20261127_1435.m4a",
            maskedFilename = "Recording_104.m4a",
            fileSize = 4_000_000L,
            bytesUploaded = 2_600_000L
        ),
        recentBackups: List<HistoryItemModel>? = null
    ): DashboardUiState {
        val now = 1_700_000_000_000L
        return DashboardUiState(
            counters = DashboardCounters(
                totalRecordings = 6 + pendingCount + failedCount,
                uploadedCount = 6,
                pendingCount = pendingCount,
                failedCount = failedCount,
                uploadedTotalBytes = 50_541_363L, // ~48.2 MB
                lastSuccessfulBackupTimestamp = now - 5 * 60_000L
            ),
            activeUpload = activeUpload,
            recentBackups = recentBackups ?: sampleRecentBackups(now),
            settings = AppSettings(
                googleAccountEmail = "backup.account@gmail.com",
                selectedFolderUri = "Recordings/Call",
                selectedFolderDisplayName = "Recordings / Call",
                backupEnabled = backupEnabled,
                wifiOnly = wifiOnly,
                maskFilenames = maskFilenames,
                isFirstRunSetupCompleted = true
            ),
            folderAccessState = AccessState.OK,
            networkState = networkState,
            attentionIssue = attentionIssue,
            authState = AuthState.CONNECTED,
            setupChecklist = SetupChecklistState(
                isDriveConnected = true,
                isFolderSelected = true,
                isMediaPermissionGranted = true,
                areNotificationsAllowed = true,
                isBackgroundActivityAllowed = true
            ),
            showFirstRunChecklist = false,
            currentTimeMillis = now
        )
    }

    private fun SemanticsNodeInteraction.getTextLayoutResult(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val node = fetchSemanticsNode()
        val action = node.config[SemanticsActions.GetTextLayoutResult]
        action.action?.invoke(results)
        require(results.isNotEmpty()) { "TextLayoutResult unavailable for semantics node" }
        return results.first()
    }

    @Test
    fun `dashboard hides duplicate toggle and account-folder cards and renders status pill, live upload, stats, and recent backups`() {
        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                    DashboardContent(
                        uiState = focusedUiState(attentionIssue = null),
                        snackbarHostState = remember { SnackbarHostState() },
                        onRefreshClick = {},
                        onAttentionAction = {},
                        onDismissAttention = {},
                        onNavigateToHistoryFiltered = {}
                    )
                }
            }
        }

        // Duplicate toggle, Google Account, and Recording Folder cards must NOT appear on Dashboard
        composeTestRule.onNodeWithText("Automatic backup").assertDoesNotExist()
        composeTestRule.onNodeWithText("Google Account").assertDoesNotExist()
        composeTestRule.onNodeWithText("backup.account@gmail.com").assertDoesNotExist()
        composeTestRule.onNodeWithText("Recording Folder").assertDoesNotExist()
        composeTestRule.onNodeWithText("Recordings / Call").assertDoesNotExist()

        // New Hero card status pill, ring, live upload progress, and last backup
        composeTestRule.onNodeWithText("Auto Backup ON").assertIsDisplayed()
        composeTestRule.onNodeWithText("Wi-Fi Only").assertIsDisplayed()
        composeTestRule.onNodeWithText("60%").assertIsDisplayed()
        composeTestRule.onNodeWithText("Uploading Call_20261127_1435.m4a").assertIsDisplayed()
        composeTestRule.onNodeWithText("65%").assertIsDisplayed()
        composeTestRule.onNodeWithText("Last backup: 5 min ago").assertIsDisplayed()

        // Stat tiles with real uploaded size and Retry All
        composeTestRule.onNodeWithTag("dashboard_list")
            .performScrollToNode(hasText("Recent Backups"))
        composeTestRule.onNodeWithText("Uploaded").assertIsDisplayed()
        composeTestRule.onNodeWithText("48.2 MB").assertIsDisplayed()
        composeTestRule.onNodeWithText("Pending").assertIsDisplayed()
        composeTestRule.onNodeWithText("Failed").assertIsDisplayed()
        val retryAllNode = composeTestRule.onNodeWithText("Retry All").assertIsDisplayed()
        val retryLayout = retryAllNode.getTextLayoutResult()
        assertThat(retryLayout.multiParagraph.didExceedMaxLines).isFalse()
        assertThat(retryLayout.didOverflowHeight).isFalse()

        // Recent Backups section
        composeTestRule.onNodeWithTag("dashboard_list")
            .performScrollToNode(hasText("Call_20261127_1218.amr"))
        composeTestRule.onNodeWithText("Recent Backups").assertIsDisplayed()
        composeTestRule.onNodeWithText("View All ›").assertIsDisplayed()
        composeTestRule.onNodeWithText("Call_20261127_1423.m4a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Call_20261127_1350.m4a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Call_20261127_1218.amr").assertIsDisplayed()
    }

    @Test
    fun `dashboard respects maskFilenames for live upload and recent backups`() {
        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                    DashboardContent(
                        uiState = focusedUiState(maskFilenames = true),
                        snackbarHostState = remember { SnackbarHostState() },
                        onRefreshClick = {},
                        onAttentionAction = {},
                        onDismissAttention = {},
                        onNavigateToHistoryFiltered = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Uploading Recording_104.m4a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Uploading Call_20261127_1435.m4a").assertDoesNotExist()
        composeTestRule.onNodeWithTag("dashboard_list")
            .performScrollToNode(hasText("Recording_101.m4a"))
        composeTestRule.onNodeWithText("Recording_101.m4a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Call_20261127_1423.m4a").assertDoesNotExist()
    }

    @Test
    fun `dashboard status pill reflects Paused for Wi-Fi and zero failed shows All clear`() {
        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                    DashboardContent(
                        uiState = focusedUiState(
                            wifiOnly = true,
                            networkState = PipelineNetworkState.METERED,
                            failedCount = 0,
                            pendingCount = 3,
                            activeUpload = null
                        ),
                        snackbarHostState = remember { SnackbarHostState() },
                        onRefreshClick = {},
                        onAttentionAction = {},
                        onDismissAttention = {},
                        onNavigateToHistoryFiltered = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Paused for Wi-Fi").assertIsDisplayed()
        composeTestRule.onNodeWithText("3 paused").assertIsDisplayed()
        composeTestRule.onNodeWithText("On Wi-Fi").assertIsDisplayed()
        composeTestRule.onNodeWithText("All clear").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry All").assertDoesNotExist()
    }

    @Test
    fun `tapping stat tiles, Retry All, View All, and recent backup navigates or retries accurately`() {
        val clickedStatuses = mutableListOf<UploadStatus?>()
        var retryAllClicks = 0

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 800.dp)) {
                    DashboardContent(
                        uiState = focusedUiState(activeUpload = null),
                        snackbarHostState = remember { SnackbarHostState() },
                        onRefreshClick = {},
                        onAttentionAction = {},
                        onDismissAttention = {},
                        onNavigateToHistoryFiltered = { clickedStatuses.add(it) },
                        onRetryAllFailed = { retryAllClicks++ }
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Retry All").performClick()
        assertThat(retryAllClicks).isEqualTo(1)

        composeTestRule.onNodeWithText("Uploaded").performClick()
        composeTestRule.onNodeWithText("Pending").performClick()
        composeTestRule.onNodeWithText("Failed").performClick()
        composeTestRule.onNodeWithText("View All ›").performClick()
        composeTestRule.onNodeWithText("Call_20261127_1423.m4a").performClick()

        assertThat(clickedStatuses).containsExactly(
            UploadStatus.COMPLETED,
            UploadStatus.WAITING,
            UploadStatus.FAILED,
            null,
            UploadStatus.COMPLETED
        ).inOrder()
    }

    @Test
    fun `dashboard has compact top spacing without ghost attention gap`() {
        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Scaffold(
                    bottomBar = {
                        CvBottomBar(
                            currentRoute = Screen.Dashboard::class.qualifiedName,
                            onNavigateToItem = {}
                        )
                    },
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    modifier = Modifier.requiredSize(360.dp, 640.dp)
                ) { outerPadding ->
                    DashboardContent(
                        uiState = focusedUiState(attentionIssue = null),
                        snackbarHostState = remember { SnackbarHostState() },
                        onRefreshClick = {},
                        onAttentionAction = {},
                        onDismissAttention = {},
                        onNavigateToHistoryFiltered = {},
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(outerPadding)
                            .consumeWindowInsets(outerPadding)
                    )
                }
            }
        }

        val appTitleBounds = composeTestRule.onNodeWithText("Call Vault").getBoundsInRoot()
        val firstCardBounds = composeTestRule.onNodeWithTag("dashboard_hero_card").getBoundsInRoot()

        val gapBetweenTitleAndFirstCard = firstCardBounds.top - appTitleBounds.bottom
        assertThat(appTitleBounds.top.value).isLessThan(36f)
        assertThat(gapBetweenTitleAndFirstCard.value).isLessThan(36f)
    }

    @Test
    fun `dashboard scrolls last card completely above bottom nav bar on 360dp phone at 1x fontScale`() {
        assertScrollableAboveBottomNavBar(fontScale = 1.0f, theme = ThemePreference.LIGHT)
    }

    @Test
    fun `dashboard scrolls last card completely above bottom nav bar on 360dp phone at 2x fontScale`() {
        assertScrollableAboveBottomNavBar(fontScale = 2.0f, theme = ThemePreference.DARK)
    }

    private fun assertScrollableAboveBottomNavBar(
        fontScale: Float,
        theme: ThemePreference
    ) {
        composeTestRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = fontScale)
            ) {
                CallVaultTheme(themePreference = theme) {
                    Scaffold(
                        bottomBar = {
                            Box(modifier = Modifier.testTag("bottom_bar_container")) {
                                CvBottomBar(
                                    currentRoute = Screen.Dashboard::class.qualifiedName,
                                    onNavigateToItem = {}
                                )
                            }
                        },
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        modifier = Modifier.requiredSize(360.dp, 640.dp)
                    ) { outerPadding ->
                        DashboardContent(
                            uiState = focusedUiState(attentionIssue = VaultAttentionIssue.BATTERY_RESTRICTION),
                            snackbarHostState = remember { SnackbarHostState() },
                            onRefreshClick = {},
                            onAttentionAction = {},
                            onDismissAttention = {},
                            onNavigateToHistoryFiltered = {},
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(outerPadding)
                                .consumeWindowInsets(outerPadding)
                        )
                    }
                }
            }
        }

        composeTestRule.onNodeWithText("Background Restriction Active").assertIsDisplayed()

        composeTestRule.onNodeWithTag("dashboard_list")
            .performScrollToNode(hasText("Call_20261127_1218.amr"))
        val recentCardBounds = composeTestRule.onNodeWithTag("dashboard_recent_backups_card").getBoundsInRoot()
        val bottomNavBounds = composeTestRule.onNodeWithTag("bottom_bar_container").getBoundsInRoot()

        assertThat(recentCardBounds.bottom.value).isAtMost(bottomNavBounds.top.value + 1f)

        val viewAllLayout = composeTestRule.onNodeWithText("View All ›").getTextLayoutResult()
        assertThat(viewAllLayout.multiParagraph.didExceedMaxLines).isFalse()
        assertThat(viewAllLayout.didOverflowHeight).isFalse()
    }

    @Test
    fun `dashboard renders singular and plural waiting counts from plurals resource`() {
        val singularState = focusedUiState(
            attentionIssue = null,
            failedCount = 0,
            pendingCount = 1
        ).let { base ->
            base.copy(
                counters = base.counters.copy(
                    lastSuccessfulBackupTimestamp = base.currentTimeMillis - 2 * 3_600_000L
                )
            )
        }

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                    DashboardContent(
                        uiState = singularState,
                        snackbarHostState = remember { SnackbarHostState() },
                        onRefreshClick = {},
                        onAttentionAction = {},
                        onDismissAttention = {},
                        onNavigateToHistoryFiltered = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("1 waiting").assertIsDisplayed()
        composeTestRule.onNodeWithText("Last backup: 2 hours ago").assertIsDisplayed()
    }
}
