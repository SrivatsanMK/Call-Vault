package com.callvault.app.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProviderImpl
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.TestAccessResult
import com.callvault.app.domain.source.TestSampleAudioFile
import com.callvault.app.domain.usecase.EnableBackupUseCase
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.ui.components.ConfirmClientIdChangeDialog
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.navigation.BottomNavItem
import com.callvault.app.ui.navigation.CvBottomBar
import com.callvault.app.ui.navigation.CvNavigationRail
import com.callvault.app.ui.navigation.Screen
import com.callvault.app.ui.screens.dashboard.HeroVaultStatusCard
import com.callvault.app.ui.screens.history.DateRangeFilterDialog
import com.callvault.app.ui.screens.history.HistoryDetailBottomSheet
import com.callvault.app.ui.screens.selectfolder.TestAccessResultCard
import com.callvault.app.ui.screens.settings.AutomaticRetryCard
import com.callvault.app.ui.screens.settings.SettingsBackupCard
import com.callvault.app.ui.screens.settings.SettingsGoogleDriveCard
import com.callvault.app.ui.screens.settings.SettingsScreen
import com.callvault.app.ui.screens.settings.SettingsViewModel
import com.callvault.app.ui.screens.troubleshooting.CheckStatus
import com.callvault.app.ui.screens.troubleshooting.CompatibilityCheckCard
import com.callvault.app.ui.screens.troubleshooting.CompatibilityCheckItem
import com.callvault.app.ui.screens.troubleshooting.FixActionType
import com.callvault.app.ui.theme.CallVaultShapes
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-xxhdpi")
class UiBugFixVerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `extraLarge shape is RoundedCornerShape 28dp and Material dialogs sheets menus render cleanly`() {
        assertThat(CallVaultShapes.extraLarge).isEqualTo(RoundedCornerShape(28.dp))

        var capturedExtraLargeShape: androidx.compose.ui.graphics.Shape? = null
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                capturedExtraLargeShape = MaterialTheme.shapes.extraLarge
                AlertDialog(
                    onDismissRequest = {},
                    title = { Text("Disconnect Google Drive?") },
                    text = { Text("Automatic backup will stop. Local history is preserved.") },
                    confirmButton = {
                        TextButton(onClick = {}) { Text("Disconnect") }
                    },
                    dismissButton = {
                        TextButton(onClick = {}) { Text("Cancel") }
                    }
                )
            }
        }

        assertThat(capturedExtraLargeShape).isEqualTo(RoundedCornerShape(28.dp))
        val titleNode = composeRule.onNodeWithText("Disconnect Google Drive?").assertIsDisplayed()
        val textNode = composeRule.onNodeWithText("Automatic backup will stop. Local history is preserved.").assertIsDisplayed()
        val confirmNode = composeRule.onNodeWithText("Disconnect").assertIsDisplayed()
        val dismissNode = composeRule.onNodeWithText("Cancel").assertIsDisplayed()

        assertTextAvailableWidthAtLeast(titleNode, 150.dp)
        assertTextAvailableWidthAtLeast(textNode, 180.dp)
        assertNonOverlappingVertical(titleNode.getBoundsInRoot(), textNode.getBoundsInRoot())
        assertNonOverlappingVertical(textNode.getBoundsInRoot(), confirmNode.getBoundsInRoot())
        assertNonOverlappingHorizontal(dismissNode.getBoundsInRoot(), confirmNode.getBoundsInRoot())
    }

    @Test
    fun `ConfirmClientIdChangeDialog and DropdownMenu render full text and buttons without clipping`() {
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                Column {
                    ConfirmClientIdChangeDialog(onConfirm = {}, onDismiss = {})
                    Box {
                        DropdownMenu(expanded = true, onDismissRequest = {}) {
                            DropdownMenuItem(text = { Text("Export logs") }, onClick = {})
                            DropdownMenuItem(text = { Text("Filter by date") }, onClick = {})
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Disconnect Google Drive?").assertIsDisplayed()
        composeRule.onNodeWithText("Disconnect & Continue").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Export logs").assertIsDisplayed()
        composeRule.onNodeWithText("Filter by date").assertIsDisplayed()
    }

    @Test
    fun `ModalBottomSheet renders HistoryDetailBottomSheet cleanly`() {
        val item = sampleHistoryItem(UploadStatus.COMPLETED)
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                ModalBottomSheet(
                    onDismissRequest = {},
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ) {
                    HistoryDetailBottomSheet(
                        item = item,
                        maskFilenames = true,
                        onRetry = {},
                        onIgnore = {},
                        onDismiss = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Recording_12.m4a").assertIsDisplayed()
        composeRule.onNodeWithText("Upload Timeline").assertIsDisplayed()
        composeRule.onNodeWithText("Open in Drive").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Ignore").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `buttons inside Row never default to fullWidth and do not squeeze sibling text`() {
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Retry failed uploads",
                                modifier = Modifier.weight(1f)
                            )
                            SecondaryButton(
                                text = "Retry",
                                onClick = {}
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Backup action label",
                                modifier = Modifier.weight(1f)
                            )
                            PrimaryButton(
                                text = "Start",
                                onClick = {}
                            )
                        }
                    }
                }
            }
        }

        val retryLabelNode = composeRule.onNodeWithText("Retry failed uploads").assertIsDisplayed()
        val retryBtnBounds = composeRule.onNodeWithText("Retry").getBoundsInRoot()
        val primaryLabelNode = composeRule.onNodeWithText("Backup action label").assertIsDisplayed()
        val primaryBtnBounds = composeRule.onNodeWithText("Start").getBoundsInRoot()

        assertTextAvailableWidthAtLeast(retryLabelNode, 180.dp)
        assertTextAvailableWidthAtLeast(primaryLabelNode, 180.dp)
        assertNonOverlappingHorizontal(retryLabelNode.getBoundsInRoot(), retryBtnBounds)
        assertNonOverlappingHorizontal(primaryLabelNode.getBoundsInRoot(), primaryBtnBounds)
    }

    @Test
    fun `SettingsBackupCard renders cleanly across light dark and fontScale 1x and 2x at 360dp`() {
        val configs = listOf(
            ThemePreference.LIGHT to 1.0f,
            ThemePreference.LIGHT to 2.0f,
            ThemePreference.DARK to 1.0f,
            ThemePreference.DARK to 2.0f
        )
        var currentConfig by mutableStateOf(configs.first())

        composeRule.setContent {
            val (theme, scale) = currentConfig
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, scale)) {
                CallVaultTheme(themePreference = theme) {
                    Box(modifier = Modifier.requiredWidth(360.dp)) {
                        SettingsBackupCard(
                            isDriveConnected = true,
                            isFolderSelected = true,
                            folderAccessState = AccessState.OK,
                            backupEnabled = true,
                            wifiOnly = false,
                            backupExistingRecordings = false,
                            olderRecordingsCount = 12,
                            failedCount = 2,
                            retryingCount = null,
                            onAutomaticBackupChange = {},
                            onWifiOnlyChange = {},
                            onBackupExistingChange = {},
                            onRetryFailedUploads = {},
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
        }

        configs.forEach { cfg ->
            currentConfig = cfg
            composeRule.waitForIdle()

            val rootBounds = composeRule.onRoot().getBoundsInRoot()
            val uploadOverCaption = composeRule.onNodeWithText("Upload over").assertIsDisplayed()
            val mobileWifiTitle = composeRule.onNodeWithText("Mobile data & Wi-Fi").assertIsDisplayed()
            val wifiOnlyTitle = composeRule.onNodeWithText("Wi-Fi only").assertIsDisplayed()
            val existingTitle = composeRule.onNodeWithText("Back up existing recordings").assertIsDisplayed()
            assertTextNotOverflowing(uploadOverCaption)
            assertTextNotOverflowing(mobileWifiTitle)
            assertTextNotOverflowing(wifiOnlyTitle)
            assertTextNotOverflowing(existingTitle)
            assertThat(existingTitle.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)
        }
    }

    @Test
    fun `AutomaticRetryCard renders cleanly across light dark and fontScale 1x and 2x at 360dp`() {
        val configs = listOf(
            ThemePreference.LIGHT to 1.0f,
            ThemePreference.LIGHT to 2.0f,
            ThemePreference.DARK to 1.0f,
            ThemePreference.DARK to 2.0f
        )
        var currentConfig by mutableStateOf(configs.first())

        composeRule.setContent {
            val (theme, scale) = currentConfig
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, scale)) {
                CallVaultTheme(themePreference = theme) {
                    Column(
                        modifier = Modifier
                            .requiredWidth(360.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        AutomaticRetryCard(
                            retryEnabled = true,
                            retryScheduleMinutes = RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES,
                            onRetryEnabledChange = {},
                            onRetryScheduleChange = {},
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
        }

        for (config in configs) {
            composeRule.runOnIdle { currentConfig = config }
            composeRule.waitForIdle()
            val rootBounds = composeRule.onRoot().getBoundsInRoot()

            val header = composeRule.onNodeWithText("Automatic retry").performScrollTo().assertIsDisplayed()
            val toggle = composeRule.onNodeWithText("Retry failed uploads automatically").performScrollTo().assertIsDisplayed()
            val retry1 = composeRule.onNodeWithText("Retry 1").performScrollTo().assertIsDisplayed()
            assertTextAvailableWidthAtLeast(toggle, 120.dp)
            assertTextNotOverflowing(header)
            assertTextNotOverflowing(toggle)
            assertTextNotOverflowing(retry1)

            val addBtn = composeRule.onNodeWithText("Add retry").performScrollTo().assertIsDisplayed()
            val resetBtn = composeRule.onNodeWithText("Reset to default").performScrollTo().assertIsDisplayed()
            assertThat(addBtn.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)
            assertThat(resetBtn.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)
        }
    }

    @Test
    fun `SettingsGoogleDriveCard renders cleanly across light dark and fontScale 1x and 2x at 360dp`() {
        val configs = listOf(
            Triple(ThemePreference.LIGHT, 1.0f, true),
            Triple(ThemePreference.LIGHT, 2.0f, true),
            Triple(ThemePreference.DARK, 1.0f, true),
            Triple(ThemePreference.DARK, 2.0f, true),
            Triple(ThemePreference.LIGHT, 2.0f, false),
            Triple(ThemePreference.DARK, 2.0f, false)
        )
        var currentConfig by mutableStateOf(configs.first())

        composeRule.setContent {
            val (theme, scale, connected) = currentConfig
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, scale)) {
                CallVaultTheme(themePreference = theme) {
                    Box(modifier = Modifier.requiredWidth(360.dp)) {
                        SettingsGoogleDriveCard(
                            isDriveConnected = connected,
                            googleAccountEmail = if (connected) "alice.recordings.backup@gmail.com" else null,
                            onOpenInDrive = {},
                            onDisconnectClick = {},
                            onConnectClick = {},
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
        }

        configs.forEach { cfg ->
            currentConfig = cfg
            composeRule.waitForIdle()
            val (_, _, connected) = cfg

            val rootBounds = composeRule.onRoot().getBoundsInRoot()
            val accountTitleNode = composeRule.onNodeWithText("Connected Account").assertIsDisplayed()
            val folderLabelNode = composeRule.onNodeWithText("Cloud Folder").assertIsDisplayed()
            val folderPathNode = composeRule.onNodeWithText("Google Drive / Call Vault").assertIsDisplayed()

            assertTextAvailableWidthAtLeast(accountTitleNode, 180.dp)
            assertTextAvailableWidthAtLeast(folderLabelNode, 110.dp)
            assertTextAvailableWidthAtLeast(folderPathNode, 110.dp)
            assertThat(folderPathNode.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)

            if (connected) {
                val emailNode = composeRule.onNodeWithText("alice.recordings.backup@gmail.com").assertIsDisplayed()
                assertTextAvailableWidthAtLeast(emailNode, 180.dp)
                val openInDriveNode = composeRule.onNodeWithText("Open in Drive").assertIsDisplayed()
                val disconnectNode = composeRule.onNodeWithText("Disconnect").assertIsDisplayed()
                val openInDriveBounds = openInDriveNode.getBoundsInRoot()
                val disconnectBounds = disconnectNode.getBoundsInRoot()
                assertNonOverlapping2D(folderLabelNode.getBoundsInRoot(), openInDriveBounds)
                assertNonOverlapping2D(folderPathNode.getBoundsInRoot(), openInDriveBounds)
                assertThat(openInDriveBounds.right.value).isAtMost(rootBounds.right.value + 1f)
                assertThat(disconnectBounds.right.value).isAtMost(rootBounds.right.value + 1f)
                assertTextNotOverflowing(openInDriveNode)
                assertTextNotOverflowing(disconnectNode)
            } else {
                composeRule.onNodeWithText("Not connected").assertIsDisplayed()
                val connectNode = composeRule.onNodeWithText("Connect Google Drive").assertIsDisplayed()
                assertThat(connectNode.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)
                assertTextNotOverflowing(connectNode)
            }
        }
    }

    @Test
    fun `DateRangeFilterDialog renders cleanly across light dark and fontScale 1x and 2x at 360dp`() {
        val configs = listOf(
            ThemePreference.LIGHT to 1.0f,
            ThemePreference.LIGHT to 2.0f,
            ThemePreference.DARK to 1.0f,
            ThemePreference.DARK to 2.0f
        )
        var currentConfig by mutableStateOf(configs.first())

        composeRule.setContent {
            val (theme, scale) = currentConfig
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, scale)) {
                CallVaultTheme(themePreference = theme) {
                    Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                        DateRangeFilterDialog(
                            currentRange = Pair(null, null),
                            onSelectRange = { _, _ -> },
                            onDismiss = {}
                        )
                    }
                }
            }
        }

        configs.forEach { cfg ->
            currentConfig = cfg
            composeRule.waitForIdle()

            val titleNode = composeRule.onNodeWithText("Filter by Date").assertIsDisplayed()
            val closeNode = composeRule.onNodeWithText("Close").assertIsDisplayed()
            val allTimeNode = composeRule.onNodeWithText("All Time").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Today").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Last 7 Days").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Last 30 Days").performScrollTo().assertIsDisplayed()

            assertTextAvailableWidthAtLeast(titleNode, 150.dp)
            assertTextAvailableWidthAtLeast(allTimeNode, 120.dp)
            assertTextNotOverflowing(titleNode)
            assertTextNotOverflowing(closeNode)
            assertThat(titleNode.getBoundsInRoot().bottom.value).isLessThan(closeNode.getBoundsInRoot().top.value)
        }
    }

    @Test
    fun `HistoryDetailBottomSheet renders cleanly across light dark and fontScale 1x and 2x at 360dp`() {
        val configs = listOf(
            Triple(ThemePreference.LIGHT, 1.0f, UploadStatus.COMPLETED),
            Triple(ThemePreference.LIGHT, 2.0f, UploadStatus.COMPLETED),
            Triple(ThemePreference.DARK, 1.0f, UploadStatus.COMPLETED),
            Triple(ThemePreference.DARK, 2.0f, UploadStatus.FAILED)
        )
        var currentConfig by mutableStateOf(configs.first())

        composeRule.setContent {
            val (theme, scale, status) = currentConfig
            val item = sampleHistoryItem(status)
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, scale)) {
                CallVaultTheme(themePreference = theme) {
                    Box(modifier = Modifier.requiredWidth(360.dp)) {
                        HistoryDetailBottomSheet(
                            item = item,
                            maskFilenames = true,
                            onRetry = {},
                            onIgnore = {},
                            onDismiss = {}
                        )
                    }
                }
            }
        }

        configs.forEachIndexed { idx, cfg ->
            currentConfig = cfg
            composeRule.waitForIdle()
            val (_, scale, status) = cfg

            val rootBounds = composeRule.onRoot().getBoundsInRoot()
            val filenameNode = composeRule.onNodeWithText("Recording_12.m4a").performScrollTo().assertIsDisplayed()
            val chipText = if (status == UploadStatus.COMPLETED) "Completed" else "Failed"
            val chipNode = composeRule.onAllNodesWithText(chipText).onFirst().performScrollTo().assertIsDisplayed()

            // Title has generous width (never crushed into vertical 1-char lines even at 2x fontScale)
            assertTextAvailableWidthAtLeast(filenameNode, if (scale >= 1.5f) 280.dp else 140.dp)
            assertTextNotOverflowing(filenameNode)
            assertThat(chipNode.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)

            val primaryBtnText = if (status == UploadStatus.COMPLETED) "Open in Drive" else "Retry now"
            val primaryBtnNode = composeRule.onNodeWithText(primaryBtnText).performScrollTo().assertIsDisplayed()
            val ignoreBtnNode = composeRule.onNodeWithText("Ignore").performScrollTo().assertIsDisplayed()

            assertTextNotOverflowing(primaryBtnNode)
            assertTextNotOverflowing(ignoreBtnNode)
            if (scale >= 1.5f) {
                assertNonOverlappingVertical(primaryBtnNode.getBoundsInRoot(), ignoreBtnNode.getBoundsInRoot())
            } else {
                assertNonOverlappingHorizontal(primaryBtnNode.getBoundsInRoot(), ignoreBtnNode.getBoundsInRoot())
            }
            assertThat(primaryBtnNode.getBoundsInRoot().width.value).isAtLeast(100f)
            assertThat(ignoreBtnNode.getBoundsInRoot().width.value).isAtLeast(100f)
            assertThat(ignoreBtnNode.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)

            // Expand technical details once (state persists across recompositions) and verify DetailRow bounds
            if (idx == 0) {
                composeRule.onNodeWithText("Technical Details").performScrollTo().performClick()
                composeRule.waitForIdle()
            }
            val idLabelNode = composeRule.onNodeWithText("Internal Recording ID").performScrollTo().assertIsDisplayed()
            val idValueNode = composeRule.onNodeWithText("#12").performScrollTo().assertIsDisplayed()
            assertTextAvailableWidthAtLeast(idLabelNode, 110.dp)
            if (scale >= 1.5f) {
                assertNonOverlappingVertical(idLabelNode.getBoundsInRoot(), idValueNode.getBoundsInRoot())
            } else {
                assertNonOverlappingHorizontal(idLabelNode.getBoundsInRoot(), idValueNode.getBoundsInRoot())
            }
            if (status == UploadStatus.FAILED) {
                val errLabelNode = composeRule.onNodeWithText("Last Error").performScrollTo().assertIsDisplayed()
                val errValueNode = composeRule.onAllNodesWithText("Network timeout while uploading audio chunk.").onLast().performScrollTo().assertIsDisplayed()
                assertTextAvailableWidthAtLeast(errLabelNode, 110.dp)
                assertTextAvailableWidthAtLeast(errValueNode, 110.dp)
                if (scale >= 1.5f) {
                    assertNonOverlappingVertical(errLabelNode.getBoundsInRoot(), errValueNode.getBoundsInRoot())
                } else {
                    assertNonOverlappingHorizontal(errLabelNode.getBoundsInRoot(), errValueNode.getBoundsInRoot())
                }
            }
        }
    }

    @Test
    fun `SettingsScreen is scrollable and last card sits above bottom navigation bar`() {
        val viewModel = buildSettingsViewModel()

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                    Scaffold(
                        bottomBar = {
                            CvBottomBar(
                                currentRoute = Screen.Settings::class.qualifiedName,
                                onNavigateToItem = {}
                            )
                        }
                    ) { outerPadding ->
                        SettingsScreen(
                            onNavigateToTroubleshooting = {},
                            onNavigateToConnectDrive = {},
                            onNavigateToFolderSelect = {},
                            onNavigateToCompatibilityReport = {},
                            viewModel = viewModel,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(outerPadding)
                        )
                    }
                }
            }
        }

        // Scroll the LazyColumn all the way down to the last card actions and swipe to bottom padding
        val listNode = composeRule.onNode(hasScrollAction())
        listNode.performScrollToNode(hasText("Open Source Licenses"))
        listNode.performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        val licensesNode = composeRule.onNodeWithText("Open Source Licenses").assertIsDisplayed()
        val exportNode = composeRule.onNodeWithText("Export Log").assertIsDisplayed()

        val bottomBarDashboardBounds = composeRule.onNodeWithText(BottomNavItem.DASHBOARD.title).getBoundsInRoot()
        val licensesBounds = licensesNode.getBoundsInRoot()
        val exportBounds = exportNode.getBoundsInRoot()

        assertNonOverlapping2D(licensesBounds, exportBounds)
        assertTextAvailableWidthAtLeast(licensesNode, 90.dp)
        assertThat(exportBounds.width.value).isAtLeast(48f)
        // Last card actions must sit completely above the bottom navigation bar
        assertThat(licensesBounds.bottom.value).isLessThan(bottomBarDashboardBounds.top.value)
        assertThat(exportBounds.bottom.value).isLessThan(bottomBarDashboardBounds.top.value)
    }

    @Test
    fun `SettingsScreen at fontScale 2x 360dp keeps Folder Appearance and About rows readable without clipping`() {
        val viewModel = buildSettingsViewModel()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, 2.0f)) {
                CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                    Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                        SettingsScreen(
                            onNavigateToTroubleshooting = {},
                            onNavigateToConnectDrive = {},
                            onNavigateToFolderSelect = {},
                            onNavigateToCompatibilityReport = {},
                            viewModel = viewModel
                        )
                    }
                }
            }
        }

        val rootBounds = composeRule.onRoot().getBoundsInRoot()
        val listNode = composeRule.onNode(hasScrollAction())

        // Recording Folder row buttons stack cleanly at 2.0x font scale without overlapping
        listNode.performScrollToNode(hasText("Test Access"))
        val testAccessNode = composeRule.onNodeWithText("Test Access").assertIsDisplayed()
        listNode.performScrollToNode(hasText("Change Folder"))
        val changeFolderNode = composeRule.onNodeWithText("Change Folder").assertIsDisplayed()
        assertNonOverlapping2D(testAccessNode.getBoundsInRoot(), changeFolderNode.getBoundsInRoot())
        assertThat(changeFolderNode.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)
        assertTextNotOverflowing(testAccessNode)
        assertTextNotOverflowing(changeFolderNode)

        // Appearance FilterChips
        listNode.performScrollToNode(hasText("Follow system"))
        val systemNode = composeRule.onNodeWithText("Follow system").assertIsDisplayed()
        val lightNode = composeRule.onNodeWithText("Light").assertIsDisplayed()
        val darkNode = composeRule.onNodeWithText("Dark").assertIsDisplayed()
        assertNonOverlapping2D(systemNode.getBoundsInRoot(), lightNode.getBoundsInRoot())
        assertNonOverlapping2D(lightNode.getBoundsInRoot(), darkNode.getBoundsInRoot())
        assertThat(darkNode.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)
        assertTextNotOverflowing(systemNode)
        assertTextNotOverflowing(lightNode)
        assertTextNotOverflowing(darkNode)

        // About row buttons
        listNode.performScrollToNode(hasText("Open Source Licenses"))
        listNode.performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        val licensesNode = composeRule.onNodeWithText("Open Source Licenses").assertIsDisplayed()
        val exportNode = composeRule.onNodeWithText("Export Log").assertIsDisplayed()
        assertNonOverlapping2D(licensesNode.getBoundsInRoot(), exportNode.getBoundsInRoot())
        assertTextAvailableWidthAtLeast(licensesNode, 90.dp)
        assertThat(exportNode.getBoundsInRoot().right.value).isAtMost(rootBounds.right.value + 1f)
        assertTextNotOverflowing(licensesNode)
        assertTextNotOverflowing(exportNode)
    }

    @Test
    fun `CompatibilityCheckCard stacks long device and worker badges without crushing titles into 1-char lines`() {
        val configs = listOf(
            ThemePreference.LIGHT to 1.0f,
            ThemePreference.DARK to 1.0f,
            ThemePreference.DARK to 2.0f
        )
        var currentConfig by mutableStateOf(configs.first())

        composeRule.setContent {
            val (theme, scale) = currentConfig
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, scale)) {
                CallVaultTheme(themePreference = theme) {
                    Column(
                        modifier = Modifier
                            .requiredWidth(360.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp)
                    ) {
                        CompatibilityCheckCard(
                            item = CompatibilityCheckItem(
                                id = "device_info",
                                title = "Device & Operating System",
                                value = "OnePlus CPH2723 • Android 16 (API 36)",
                                status = CheckStatus.GREEN,
                                description = "Compatible with Scoped Storage and Call Vault background sync."
                            ),
                            onFix = {}
                        )
                        CompatibilityCheckCard(
                            item = CompatibilityCheckItem(
                                id = "force_stop_check",
                                title = "Background Worker Health",
                                value = "Restricted or Force-Stopped",
                                status = CheckStatus.RED,
                                description = "Force-stop detected.",
                                fixActionLabel = "App Settings",
                                fixType = FixActionType.OPEN_APP_SETTINGS
                            ),
                            onFix = {}
                        )
                        CompatibilityCheckCard(
                            item = CompatibilityCheckItem(
                                id = "battery_check",
                                title = "Battery Optimization",
                                value = "OEM Allowed",
                                status = CheckStatus.GREEN,
                                description = "Background activity is allowed."
                            ),
                            onFix = {}
                        )
                    }
                }
            }
        }

        configs.forEach { cfg ->
            composeRule.runOnIdle { currentConfig = cfg }
            composeRule.waitForIdle()

            val deviceTitle = composeRule.onNodeWithText("Device & Operating System").assertIsDisplayed()
            val devicePill = composeRule.onNodeWithText("OnePlus CPH2723 • Android 16 (API 36)").assertIsDisplayed()
            assertTextAvailableWidthAtLeast(deviceTitle, 180.dp)
            assertThat(getTextLayoutResult(deviceTitle).lineCount).isAtMost(2)
            assertNonOverlappingVertical(deviceTitle.getBoundsInRoot(), devicePill.getBoundsInRoot())

            val workerTitle = composeRule.onNodeWithText("Background Worker Health").assertIsDisplayed()
            val workerPill = composeRule.onNodeWithText("Restricted or Force-Stopped").assertIsDisplayed()
            assertTextAvailableWidthAtLeast(workerTitle, 180.dp)
            assertThat(getTextLayoutResult(workerTitle).lineCount).isAtMost(2)
            assertNonOverlappingVertical(workerTitle.getBoundsInRoot(), workerPill.getBoundsInRoot())

            val batteryTitle = composeRule.onNodeWithText("Battery Optimization").assertIsDisplayed()
            val batteryPill = composeRule.onNodeWithText("OEM Allowed").assertIsDisplayed()
            assertTextAvailableWidthAtLeast(batteryTitle, 140.dp)
            assertNonOverlapping2D(batteryTitle.getBoundsInRoot(), batteryPill.getBoundsInRoot())
        }
    }

    @Test
    fun `CvNavigationRail scrolls in compact landscape height without clipping destinations`() {
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                Box(modifier = Modifier.requiredSize(120.dp, 180.dp)) {
                    CvNavigationRail(
                        currentRoute = Screen.Dashboard::class.qualifiedName,
                        onNavigateToItem = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText(BottomNavItem.DASHBOARD.title).assertIsDisplayed()
        composeRule.onNodeWithText(BottomNavItem.SETTINGS.title).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `HeroVaultStatusCard TestAccessResultCard and HistoryDetailBottomSheet render cleanly at 2x fontScale`() {
        val completedItem = sampleHistoryItem(UploadStatus.COMPLETED)
        val testAccess = TestAccessResult(
            isSuccess = true,
            totalFound = 12,
            sampleFiles = listOf(
                TestSampleAudioFile(
                    maskedName = "Recording_1.m4a",
                    extension = "M4A",
                    sizeBytes = 204_800L
                )
            )
        )

        var showBottomSheetStage by mutableStateOf(false)
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, 2.0f)) {
                CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                    if (!showBottomSheetStage) {
                        Column(
                            modifier = Modifier
                                .requiredWidth(360.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            HeroVaultStatusCard(
                                counters = DashboardCounters(
                                    totalRecordings = 10,
                                    uploadedCount = 10,
                                    pendingCount = 0,
                                    failedCount = 0
                                ),
                                lastBackupRelativeTime = "Just now",
                                settings = AppSettings(backupEnabled = true)
                            )
                            TestAccessResultCard(result = testAccess)
                        }
                    } else {
                        Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                            HistoryDetailBottomSheet(
                                item = completedItem,
                                maskFilenames = true,
                                onRetry = {},
                                onIgnore = {},
                                onDismiss = {}
                            )
                        }
                    }
                }
            }
        }

        val protectedText = composeRule.onNodeWithText("Protected").performScrollTo().assertIsDisplayed()
        val pctText = composeRule.onNodeWithText("100%").performScrollTo().assertIsDisplayed()
        assertTextNotOverflowing(protectedText)
        assertTextNotOverflowing(pctText)

        val sampleName = composeRule.onNodeWithText("Recording_1.m4a").performScrollTo().assertIsDisplayed()
        val sampleMeta = composeRule.onNodeWithText("M4A • 200 KB").performScrollTo().assertIsDisplayed()
        assertNonOverlappingVertical(sampleName.getBoundsInRoot(), sampleMeta.getBoundsInRoot())

        showBottomSheetStage = true
        composeRule.waitForIdle()

        val openDriveBtn = composeRule.onNodeWithText("Open in Drive").performScrollTo().assertIsDisplayed()
        val ignoreBtn = composeRule.onNodeWithText("Ignore").performScrollTo().assertIsDisplayed()
        assertNonOverlappingVertical(openDriveBtn.getBoundsInRoot(), ignoreBtn.getBoundsInRoot())
    }

    private fun getTextLayoutResult(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        assertThat(action?.invoke(results)).isTrue()
        assertThat(results).isNotEmpty()
        return results.first()
    }

    private fun assertTextAvailableWidthAtLeast(node: SemanticsNodeInteraction, minDp: Dp) {
        val result = getTextLayoutResult(node)
        val density = composeRule.density.density
        val maxAvailableDp = result.layoutInput.constraints.maxWidth / density
        assertThat(maxAvailableDp).isAtLeast(minDp.value)
    }

    private fun assertTextNotOverflowing(node: SemanticsNodeInteraction) {
        val result = getTextLayoutResult(node)
        // Note: Robolectric stub fonts leave size.width < multiParagraph.width (setting didOverflowWidth=true
        // even when lineCount=1 and maxW is huge), so verify no line-limit overflow or height clipping.
        assertThat(result.lineCount).isAtLeast(1)
        assertThat(result.multiParagraph.didExceedMaxLines).isFalse()
        assertThat(result.didOverflowHeight).isFalse()
    }

    private fun assertNonOverlapping2D(a: DpRect, b: DpRect) {
        val separatedHorizontally = a.right.value <= b.left.value + 0.5f || b.right.value <= a.left.value + 0.5f
        val separatedVertically = a.bottom.value <= b.top.value + 0.5f || b.bottom.value <= a.top.value + 0.5f
        assertThat(separatedHorizontally || separatedVertically).isTrue()
    }

    private fun assertNonOverlappingHorizontal(left: DpRect, right: DpRect) {
        assertThat(left.right.value).isAtMost(right.left.value + 0.5f)
    }

    private fun assertNonOverlappingVertical(top: DpRect, bottom: DpRect) {
        assertThat(top.bottom.value).isAtMost(bottom.top.value + 0.5f)
    }

    private fun sampleHistoryItem(status: UploadStatus): HistoryItemModel {
        val base = 1_700_000_000_000L
        return HistoryItemModel(
            recordingId = 12L,
            uploadId = "upload-uuid-12",
            originalFilename = "Call_Alex_Johnson_+15551234567.m4a",
            maskedFilename = "Recording_12.m4a",
            localUri = "content://media/external/audio/media/12",
            fileSize = 2_450_000L,
            fileFormat = "m4a",
            detectedTimestamp = base,
            uploadStatus = status,
            uploadCompletedAt = if (status == UploadStatus.COMPLETED) base + 83_000L else null,
            googleDriveFileId = if (status == UploadStatus.COMPLETED) "drive-file-id-123" else null,
            retryCount = if (status == UploadStatus.FAILED) 2 else 0,
            errorMessage = if (status == UploadStatus.FAILED) "Network timeout while uploading audio chunk." else null,
            sourceType = SourceType.MEDIASTORE,
            fileModifiedAt = base,
            detectedAt = base + 6_000L,
            readyAt = base + 44_000L,
            uploadEnqueuedAt = base + 45_000L,
            uploadStartedAt = base + 71_000L,
            tokenReadyAt = base + 72_000L,
            folderReadyAt = base + 73_000L
        )
    }

    private fun buildSettingsViewModel(): SettingsViewModel {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val dummyContext = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
            override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply { uid = 1000 }
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                PackageManager.PERMISSION_GRANTED
            override fun getSystemService(name: String): Any? = null
        }
        val settingsRepo = FakeSettingsRepo(
            AppSettings(
                googleAccountEmail = "alice.recordings.backup@gmail.com",
                selectedFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ACallRecordings",
                selectedFolderDisplayName = "CallRecordings",
                driveFolderId = "1DriveFolderSecretId987654",
                backupEnabled = true,
                wifiOnly = true
            )
        )
        val recordingDao = FakeRecordingDao()
        val uploadDao = FakeUploadDao()
        val profileManager = DeviceProfileManager(dummyContext)
        val mediaSource = MediaStoreRecordingSource(dummyContext, profileManager)
        val safSource = SafRecordingSource(dummyContext)
        val notifHelper = object : NotificationHelper(dummyContext, settingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
        }
        val folderAccessManager = FolderAccessManager(mediaSource, safSource, settingsRepo, notifHelper)
        val authManager = FakeGoogleAuthManager()
        val driveRepo = FakeDriveRepo()
        val uploadProcessor = UploadProcessor(
            context = dummyContext,
            uploadDao = uploadDao,
            recordingDao = recordingDao,
            driveRepository = driveRepo,
            googleAuthManager = authManager,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper
        )
        val stabilityChecker = StabilityChecker(
            context = dummyContext,
            recordingDao = recordingDao,
            uploadDao = uploadDao,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = authManager,
            driveRepository = driveRepo,
            uploadProcessor = uploadProcessor
        )
        val scanner = RecordingScanner(folderAccessManager, recordingDao, settingsRepo, stabilityChecker)
        return SettingsViewModel(
            context = dummyContext,
            settingsRepository = settingsRepo,
            uploadRepository = FakeUploadRepo(),
            recordingDao = recordingDao,
            recordingScanner = scanner,
            googleAuthManager = authManager,
            folderAccessManager = folderAccessManager,
            enableBackupUseCase = EnableBackupUseCase(settingsRepo),
            googleClientConfigProvider = GoogleClientConfigProviderImpl(settingsRepo, buildDefaultClientId = ""),
            retryScheduler = com.callvault.app.worker.RetryScheduler(dummyContext, uploadDao, settingsRepo)
        )
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) {}
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) {}
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setDriveFolderId(folderId: String?) {}
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {}
        override suspend fun setNotifyNewRecordings(notify: Boolean) {}
        override suspend fun setNotifyDetected(notify: Boolean) {}
        override suspend fun setNotifyStarted(notify: Boolean) {}
        override suspend fun setNotifyCompleted(notify: Boolean) {}
        override suspend fun setNotifyFailed(notify: Boolean) {}
        override suspend fun setFlagSecureEnabled(enabled: Boolean) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {}
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {}
    }

    private class FakeUploadRepo : UploadRepository {
        override suspend fun saveUpload(upload: UploadEntity) {}
        override suspend fun updateUpload(upload: UploadEntity) {}
        override val dashboardCounters: Flow<DashboardCounters> = flowOf(DashboardCounters())
        override val lastBackupTimestamp: Flow<Long?> = flowOf(null)
        override val skippedCount: Flow<Int> = flowOf(0)
        override fun getPagedHistory(filterStatus: UploadStatus?, startDate: Long?, endDate: Long?): Flow<PagingData<HistoryItemModel>> = emptyFlow()
        override fun getPagedSkippedHistory(startDate: Long?, endDate: Long?): Flow<PagingData<HistoryItemModel>> = emptyFlow()
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailedUploads(): Int = 0
        override suspend fun ignoreUpload(uploadId: String) {}
        override suspend fun ignoreRecording(recordingId: Long) {}
        override suspend fun unignoreUpload(uploadId: String) {}
        override suspend fun backUpSkippedRecording(recordingId: Long) {}
        override suspend fun seedFakeData() {}
        override suspend fun clearAll() {}
    }

    private class FakeGoogleAuthManager : GoogleAuthManager {
        private val _state = MutableStateFlow(AuthState.CONNECTED)
        override val authState: StateFlow<AuthState> = _state.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult = AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = SilentTokenResult.NeedsConsent()
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _state.value = state }
        override suspend fun disconnect(context: Context) {}
    }

    private class FakeRecordingDao : RecordingDao {
        override suspend fun getAllSourceKeys(): List<String> = emptyList()
        override suspend fun getReadyRecordingsWithoutUpload(): List<RecordingEntity> = emptyList()
        override suspend fun insertIgnore(recording: RecordingEntity): Long = 1L
        override suspend fun insert(recording: RecordingEntity): Long = 1L
        override suspend fun insertAll(recordings: List<RecordingEntity>): List<Long> = emptyList()
        override suspend fun update(recording: RecordingEntity) {}
        override suspend fun updateFileStatus(recordingId: Long, status: FileStatus) {}
        override suspend fun updateStatusAndChecksum(recordingId: Long, status: FileStatus, checksum: String) {}
        override suspend fun updateStatusChecksumAndReadyAt(recordingId: Long, status: FileStatus, checksum: String, readyAt: Long) {}
        override fun getRecordingById(recordingId: Long): Flow<RecordingEntity?> = flowOf(null)
        override suspend fun getRecordingByIdDirect(recordingId: Long): RecordingEntity? = null
        override suspend fun getRecordingBySourceKey(sourceKey: String): RecordingEntity? = null
        override fun getRecordingsByStatus(status: FileStatus): Flow<List<RecordingEntity>> = flowOf(emptyList())
        override suspend fun getStuckOrStabilizingRecordings(): List<RecordingEntity> = emptyList()
        override suspend fun countRecordingsOlderThan(timestamp: Long): Int = 0
        override fun observePreSetupSkippedCount(firstEnabledTs: Long): Flow<Int> = flowOf(0)
        override suspend fun getPreSetupSkippedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override suspend fun getUnstartedPreSetupQueuedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override fun getAllRecordings(): Flow<List<RecordingEntity>> = flowOf(emptyList())
        override suspend fun delete(recording: RecordingEntity) {}
        override suspend fun deleteAll() {}
    }

    private class FakeUploadDao : UploadDao {
        override suspend fun insertIgnore(upload: UploadEntity): Long = 1L
        override suspend fun insert(upload: UploadEntity) {}
        override suspend fun insertAll(uploads: List<UploadEntity>) {}
        override suspend fun update(upload: UploadEntity) {}
        override fun getUploadById(uploadId: String): Flow<UploadEntity?> = flowOf(null)
        override suspend fun getUploadByIdSync(uploadId: String): UploadEntity? = null
        override suspend fun updateUploadProgress(uploadId: String, status: UploadStatus, bytesUploaded: Long, startedAt: Long) {}
        override suspend fun markUploadingIfStillPending(uploadId: String, bytesUploaded: Long, startedAt: Long): Int = 0
        override suspend fun updateResumableSession(uploadId: String, sessionUri: String) {}
        override suspend fun updateBytesUploaded(uploadId: String, bytesUploaded: Long) {}
        override suspend fun updateUploadStatus(uploadId: String, status: UploadStatus) {}
        override suspend fun scheduleRetry(uploadId: String, lastFailureAt: Long, nextRetryAt: Long, errorMessage: String) {}
        override suspend fun updateRetryNextAttemptAt(uploadId: String, nextRetryAt: Long) {}
        override suspend fun markCompleted(uploadId: String, googleDriveFileId: String, completedAt: Long) {}
        override suspend fun markUploadEnqueuedIfNull(recordingId: Long, enqueuedAt: Long) {}
        override suspend fun markUploadStartedIfNull(uploadId: String, startedAt: Long) {}
        override suspend fun markTokenReadyIfNull(uploadId: String, tokenReadyAt: Long) {}
        override suspend fun markFolderReadyIfNull(uploadId: String, folderReadyAt: Long) {}
        override suspend fun getNextPendingUpload(now: Long): UploadEntity? = null
        override suspend fun getNextPendingUploadExcluding(now: Long, excludedUploadIds: List<String>): UploadEntity? = null
        override suspend fun getOldestEligiblePendingUpload(now: Long): UploadEntity? = null
        override suspend fun getPendingUploadsCount(): Int = 0
        override suspend fun getDuePendingUploadsCount(now: Long): Int = 0
        override suspend fun getMinNextRetryAt(): Long? = null
        override suspend fun hasDueRetryPending(now: Long): Boolean = false
        override suspend fun getRetryPendingUploads(): List<UploadEntity> = emptyList()
        override suspend fun resetStuckUploads(cutoffTimestamp: Long): Int = 0
        override suspend fun updateStatusAndErrorWithoutIncrementingRetry(uploadId: String, status: UploadStatus, errorMessage: String?) {}
        override suspend fun markFailedWithFinalError(uploadId: String, errorMessage: String) {}
        override suspend fun markFailedWithFailureTimestamp(uploadId: String, errorMessage: String, lastFailureAt: Long) {}
        override suspend fun getUploadByRecordingId(recordingId: Long): UploadEntity? = null
        override fun getUploadsByStatus(status: UploadStatus): Flow<List<UploadEntity>> = flowOf(emptyList())
        override suspend fun countCompletedUploadsWithChecksum(checksum: String): Int = 0
        override fun getTotalRecordingsCount(): Flow<Int> = flowOf(0)
        override fun getUploadedCount(): Flow<Int> = flowOf(0)
        override fun getPendingCount(): Flow<Int> = flowOf(0)
        override fun getFailedCount(): Flow<Int> = flowOf(0)
        override fun getUploadedCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getPendingCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getFailedCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getLastSuccessfulBackupTimestamp(): Flow<Long?> = flowOf(null)
        override fun getLastSuccessfulBackupTimestampSince(minTimestamp: Long): Flow<Long?> = flowOf(null)
        override fun getUploadedTotalBytesSince(minTimestamp: Long): Flow<Long> = flowOf(0L)
        override fun getActiveUploading(): Flow<RecordingWithUpload?> = flowOf(null)
        override fun getRecentCompletedBackups(minTimestamp: Long, limit: Int): Flow<List<RecordingWithUpload>> = flowOf(emptyList())
        override fun getPagedHistory(): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override fun getPagedHistoryFiltered(status: UploadStatus): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override fun getAllHistory(): Flow<List<RecordingWithUpload>> = flowOf(emptyList())
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailed(): Int = 0
        override fun getPagedHistoryWithFilters(status: UploadStatus?, startDate: Long?, endDate: Long?): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override fun getSkippedCount(): Flow<Int> = flowOf(0)
        override fun getPagedSkippedHistory(startDate: Long?, endDate: Long?): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override suspend fun deleteByRecordingId(recordingId: Long) {}
        override suspend fun deleteAll() {}

        private fun emptyPagingSource(): PagingSource<Int, RecordingWithUpload> =
            object : PagingSource<Int, RecordingWithUpload>() {
                override fun getRefreshKey(state: PagingState<Int, RecordingWithUpload>): Int? = null
                override suspend fun load(params: LoadParams<Int>): LoadResult<Int, RecordingWithUpload> =
                    LoadResult.Page(emptyList(), null, null)
            }
    }

    private class FakeDriveRepo : DriveRepository {
        override suspend fun ensureBackupFolder(accessToken: String): Result<String> = Result.success("folder")
        override suspend fun findFileByName(accessToken: String, folderId: String, filename: String): Result<DriveFileMetadata?> =
            Result.success(null)
        override suspend fun uploadFileMultipart(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("id", filename, fileSize))
        override suspend fun uploadFileResumable(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            existingSessionUri: String?,
            onSessionInitiated: suspend (sessionUri: String) -> Unit,
            onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("id", filename, fileSize))
    }
}
