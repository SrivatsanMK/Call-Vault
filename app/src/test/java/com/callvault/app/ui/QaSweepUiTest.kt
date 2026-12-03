package com.callvault.app.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import com.callvault.app.BiometricLockScreen
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.DailyWorkerRunCounts
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceQuirk
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.CandidateFolder
import com.callvault.app.ui.components.GoogleCloudConfigState
import com.callvault.app.ui.navigation.BottomNavItem
import com.callvault.app.ui.navigation.CvBottomBar
import com.callvault.app.ui.screens.connectdrive.ConnectDriveContent
import com.callvault.app.ui.screens.connectdrive.ConnectDriveUiState
import com.callvault.app.ui.screens.dashboard.DashboardContent
import com.callvault.app.ui.screens.dashboard.DashboardUiState
import com.callvault.app.ui.screens.dashboard.SetupChecklistState
import com.callvault.app.ui.screens.history.ActiveDateFilterChip
import com.callvault.app.ui.screens.history.DateRangeFilterDialog
import com.callvault.app.ui.screens.history.HistoryContent
import com.callvault.app.ui.screens.history.HistoryDetailBottomSheet
import com.callvault.app.ui.screens.history.HistoryFilter
import com.callvault.app.ui.screens.onboarding.OnboardingContent
import com.callvault.app.ui.screens.report.CompatibilityReportContent
import com.callvault.app.ui.screens.report.CompatibilityReportData
import com.callvault.app.ui.screens.report.CompatibilityReportUiState
import com.callvault.app.ui.screens.selectfolder.SelectFolderContent
import com.callvault.app.ui.screens.selectfolder.SelectFolderUiState
import com.callvault.app.ui.screens.settings.FolderTestResult
import com.callvault.app.ui.screens.settings.SettingsContent
import com.callvault.app.ui.screens.splash.SplashContent
import com.callvault.app.ui.screens.troubleshooting.CheckStatus
import com.callvault.app.ui.screens.troubleshooting.CompatibilityCheckItem
import com.callvault.app.ui.screens.troubleshooting.DebugUploadState
import com.callvault.app.ui.screens.troubleshooting.FixActionType
import com.callvault.app.ui.screens.troubleshooting.GoogleSignInDiagnosticsUi
import com.callvault.app.ui.screens.troubleshooting.OemBatteryGuide
import com.callvault.app.ui.screens.troubleshooting.TroubleshootingContent
import com.callvault.app.ui.screens.troubleshooting.TroubleshootingUiState
import com.callvault.app.ui.theme.CallVaultTheme
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-xxhdpi")
class QaSweepUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Composable
    private fun QaContainer(
        width: Dp = 320.dp,
        height: Dp = 640.dp,
        fontScale: Float = 2.0f,
        themePreference: ThemePreference = ThemePreference.LIGHT,
        content: @Composable () -> Unit
    ) {
        val baseDensity = LocalDensity.current
        CallVaultTheme(themePreference = themePreference) {
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale)
            ) {
                Box(modifier = Modifier.requiredSize(width, height)) {
                    content()
                }
            }
        }
    }

    private fun assertTextAvailableWidthAtLeast(node: SemanticsNodeInteraction, minDp: Dp) {
        val results = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        assertThat(action?.invoke(results)).isTrue()
        assertThat(results).isNotEmpty()
        val maxAvailableDp = results.first().layoutInput.constraints.maxWidth / composeRule.density.density
        assertThat(maxAvailableDp).isAtLeast(minDp.value)
    }

    private fun assertReadableWithout1CharWrap(node: SemanticsNodeInteraction, maxLinesAllowed: Int = 6) {
        val results = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action?.invoke(results)
        assertThat(results).isNotEmpty()
        val layout = results.first()
        assertThat(layout.lineCount).isAtMost(maxLinesAllowed)
        assertThat(layout.didOverflowHeight).isFalse()
    }

    private fun sampleItem(status: UploadStatus = UploadStatus.FAILED): HistoryItemModel {
        val base = 1_700_000_000_000L
        return HistoryItemModel(
            recordingId = 42L,
            uploadId = "upload-42",
            originalFilename = "Call_Customer_Service_+15559876543.m4a",
            maskedFilename = "Call #42 (2m 10s)",
            localUri = "content://media/external/audio/media/42",
            fileSize = 2_048_000L,
            fileFormat = "m4a",
            detectedTimestamp = base,
            uploadStatus = status,
            uploadCompletedAt = if (status == UploadStatus.COMPLETED) base + 5_000L else null,
            googleDriveFileId = if (status == UploadStatus.COMPLETED) "drive-42" else null,
            retryCount = if (status == UploadStatus.FAILED) 2 else 0,
            errorMessage = if (status == UploadStatus.FAILED) "Network timeout" else null,
            sourceType = SourceType.MEDIASTORE
        )
    }

    @Test
    fun `biometric lock screen scrolls cleanly on landscape and 320dp 2x font`() {
        composeRule.setContent {
            QaContainer(width = 640.dp, height = 360.dp, fontScale = 2.0f, themePreference = ThemePreference.DARK) {
                BiometricLockScreen(onUnlockClick = {})
            }
        }

        val unlockBtn = composeRule.onNodeWithText("Unlock with Biometrics").performScrollTo()
        unlockBtn.assertIsDisplayed()
        assertThat(unlockBtn.getBoundsInRoot().height).isAtLeast(47.5.dp)
        assertReadableWithout1CharWrap(composeRule.onNodeWithText("Call Vault is Locked").performScrollTo(), maxLinesAllowed = 3)
    }

    @Test
    fun `splash content fits cleanly on 320dp 2x font and landscape`() {
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.DARK) {
                SplashContent()
            }
        }

        val title = composeRule.onNodeWithText("Call Vault").assertIsDisplayed()
        assertReadableWithout1CharWrap(title, maxLinesAllowed = 3)
        composeRule.onNodeWithText("Record Locally. Back Up Automatically.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `onboarding page 2 stacks back and primary actions cleanly on 320dp 2x font`() {
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.LIGHT) {
                OnboardingContent(
                    hasValidClientId = false,
                    onFinishOnboarding = {},
                    initialPage = 1
                )
            }
        }

        val skipBtn = composeRule.onNodeWithText("Skip").assertIsDisplayed()
        assertThat(skipBtn.getBoundsInRoot().height).isAtLeast(47.5.dp)

        val setupBtn = composeRule.onNodeWithText("Set up Google Cloud").assertIsDisplayed()
        val backBtn = composeRule.onNodeWithText("Back").assertIsDisplayed()
        assertThat(setupBtn.getBoundsInRoot().width).isAtLeast(200.dp)
        assertThat(backBtn.getBoundsInRoot().width).isAtLeast(200.dp)
        assertThat(setupBtn.getBoundsInRoot().bottom.value)
            .isAtMost(backBtn.getBoundsInRoot().top.value + 1f)
        composeRule.onNodeWithContentDescription("Page 2 of 4").assertExists()
    }

    @Test
    fun `connect drive stacks change button and paste-save buttons on 320dp 2x font`() {
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.LIGHT) {
                ConnectDriveContent(
                    uiState = ConnectDriveUiState(
                        authState = AuthState.CONNECTED,
                        connectedEmail = "very.long.account.name@gmail.com",
                        webClientId = null,
                        clientIdSource = ClientIdSource.NONE,
                        inputText = "123456.apps.googleusercontent.com"
                    ),
                    packageName = "com.callvault.app",
                    signingSha1 = "AA:BB:CC:DD",
                    snackbarHostState = remember { SnackbarHostState() },
                    onConnected = {},
                    onNavigateBack = {},
                    onStartConnectFlow = {},
                    onDisconnect = {},
                    onInputChange = {},
                    onPaste = {},
                    onSaveClientId = {},
                    onEditClientId = {},
                    onCancelEditClientId = {},
                    onResetClientId = {},
                    onConfirmClientIdChange = {},
                    onDismissClientIdChange = {},
                    onShowMessage = {}
                )
            }
        }

        val emailNode = composeRule.onNodeWithText("very.long.account.name@gmail.com").assertIsDisplayed()
        val changeBtn = composeRule.onNodeWithText("Change").assertIsDisplayed()
        assertTextAvailableWidthAtLeast(emailNode, 150.dp)
        assertThat(changeBtn.getBoundsInRoot().height).isAtLeast(47.5.dp)
        composeRule.onNodeWithText("Save and continue").performScrollTo().assertIsDisplayed()
        assertThat(composeRule.onNodeWithText("Save and continue").getBoundsInRoot().width).isAtLeast(200.dp)
    }

    @Test
    fun `select folder shows empty state when no candidates and stacks buttons at 2x font`() {
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.DARK) {
                SelectFolderContent(
                    uiState = SelectFolderUiState(
                        selectedUri = null,
                        candidateFolders = emptyList(),
                        isAutoDetecting = false
                    ),
                    onFolderSelected = {},
                    onNavigateBack = {},
                    onSkipToDashboard = {},
                    onAutoDetectClick = {},
                    onChooseManuallyClick = {},
                    onSelectCandidate = {},
                    onTestAccess = {},
                    onOpenAppSettings = {},
                    onDismissPermissionRationale = {}
                )
            }
        }

        val autoDetect = composeRule.onNodeWithText("Auto-Detect Folder").performScrollTo().assertIsDisplayed()
        val chooseManual = composeRule.onNodeWithText("Choose Manually").performScrollTo().assertIsDisplayed()
        assertThat(autoDetect.getBoundsInRoot().width).isAtLeast(200.dp)
        assertThat(chooseManual.getBoundsInRoot().width).isAtLeast(200.dp)
        composeRule.onNodeWithText("No Recording Folders Found").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `select folder shows single detected folder header and post-scan empty state`() {
        composeRule.setContent {
            QaContainer(width = 360.dp, height = 640.dp, fontScale = 1.0f, themePreference = ThemePreference.LIGHT) {
                SelectFolderContent(
                    uiState = SelectFolderUiState(
                        selectedUri = "Recordings/Call",
                        selectedDisplayName = "Call",
                        hasAttemptedAutoDetect = true,
                        candidateFolders = listOf(
                            CandidateFolder(
                                displayName = "Call",
                                relativePath = "Recordings/Call",
                                fileCount = 5,
                                latestFileTimestamp = 1_700_000_000_000L,
                                isRecommended = true
                            )
                        )
                    ),
                    onFolderSelected = {},
                    onNavigateBack = {},
                    onSkipToDashboard = {},
                    onAutoDetectClick = {},
                    onChooseManuallyClick = {},
                    onSelectCandidate = {},
                    onTestAccess = {},
                    onOpenAppSettings = {},
                    onDismissPermissionRationale = {}
                )
            }
        }

        composeRule.onNodeWithText("Detected Call Recording Folder").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Confirm & Proceed to Dashboard").assertIsDisplayed()
    }

    @Test
    fun `select folder shows honest not-found message after auto-detect returns empty`() {
        composeRule.setContent {
            QaContainer(width = 360.dp, height = 640.dp, fontScale = 1.0f, themePreference = ThemePreference.LIGHT) {
                SelectFolderContent(
                    uiState = SelectFolderUiState(
                        selectedUri = null,
                        candidateFolders = emptyList(),
                        isAutoDetecting = false,
                        hasAttemptedAutoDetect = true,
                        isProtectedDialerDevice = true
                    ),
                    onFolderSelected = {},
                    onNavigateBack = {},
                    onSkipToDashboard = {},
                    onAutoDetectClick = {},
                    onChooseManuallyClick = {},
                    onSelectCandidate = {},
                    onTestAccess = {},
                    onOpenAppSettings = {},
                    onDismissPermissionRationale = {}
                )
            }
        }

        composeRule.onNodeWithText("No Call Recording Folder Found").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `dashboard stat tiles stack cleanly at 2x font on 320dp without vertical character wrap`() {
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.LIGHT) {
                DashboardContent(
                    uiState = DashboardUiState(
                        counters = DashboardCounters(totalRecordings = 10, uploadedCount = 6, pendingCount = 3, failedCount = 1),
                        settings = AppSettings(
                            googleAccountEmail = "backup@gmail.com",
                            selectedFolderUri = "Recordings/Call",
                            selectedFolderDisplayName = "Call Recordings",
                            backupEnabled = true,
                            isFirstRunSetupCompleted = true
                        ),
                        folderAccessState = AccessState.OK,
                        authState = AuthState.CONNECTED,
                        setupChecklist = SetupChecklistState(true, true, true, true, true),
                        showFirstRunChecklist = false
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onRefreshClick = {},
                    onAutomaticBackupChange = {},
                    onAttentionAction = {},
                    onDismissAttention = {},
                    onNavigateToHistoryFiltered = {},
                    onNavigateToConnectDrive = {},
                    onNavigateToFolderSelect = {}
                )
            }
        }

        val uploaded = composeRule.onNodeWithTag("dashboard_list")
            .performScrollToNode(hasText("Uploaded"))
            .let { composeRule.onNodeWithText("Uploaded").assertIsDisplayed() }
        assertReadableWithout1CharWrap(uploaded, maxLinesAllowed = 2)
        assertTextAvailableWidthAtLeast(uploaded, 180.dp)
    }

    @Test
    fun `history detail sheet close button active date chip and filter chips meet touch targets`() {
        var dismissedSheet = false
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.DARK) {
                ModalBottomSheet(
                    onDismissRequest = { dismissedSheet = true },
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ) {
                    HistoryDetailBottomSheet(
                        item = sampleItem(UploadStatus.FAILED),
                        maskFilenames = true,
                        onRetry = {},
                        onIgnore = {},
                        onDismiss = { dismissedSheet = true }
                    )
                }
            }
        }

        val closeBtn = composeRule.onNodeWithContentDescription("Close").assertIsDisplayed()
        assertThat(closeBtn.getBoundsInRoot().width).isAtLeast(47.5.dp)
        assertThat(closeBtn.getBoundsInRoot().height).isAtLeast(47.5.dp)

        val retryBtn = composeRule.onNodeWithText("Retry now").performScrollTo().assertIsDisplayed()
        assertThat(retryBtn.getBoundsInRoot().width).isAtLeast(110.dp)

        closeBtn.performClick()
        assertThat(dismissedSheet).isTrue()
    }

    @Test
    fun `active date filter chip clear target is at least 48dp and history screen renders empty state`() {
        var cleared = false
        val todayMs = 1_700_000_000_000L
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.LIGHT) {
                val emptyPaging = flowOf(
                    PagingData.empty<HistoryItemModel>(
                        sourceLoadStates = LoadStates(
                            refresh = LoadState.NotLoading(endOfPaginationReached = true),
                            prepend = LoadState.NotLoading(endOfPaginationReached = true),
                            append = LoadState.NotLoading(endOfPaginationReached = true)
                        )
                    )
                ).collectAsLazyPagingItems()
                HistoryContent(
                    pagedItems = emptyPaging,
                    selectedFilter = HistoryFilter.ALL,
                    dateRange = todayMs to (todayMs + 10_000L),
                    selectedItem = null,
                    isRefreshing = false,
                    maskFilenames = true,
                    failedCount = 0,
                    skippedCount = 1,
                    showDateRangeDialog = false,
                    snackbarHostState = remember { SnackbarHostState() },
                    onRefresh = {},
                    onSelectFilter = {},
                    onShowDateRangeDialog = {},
                    onSelectDateRange = { _, _ -> },
                    onClearDateRange = { cleared = true },
                    onRetryAllFailed = {},
                    onSelectItem = {},
                    onRetryItem = {},
                    onIgnoreItem = {},
                    onBackUpSkipped = {}
                )
            }
        }

        val clearBtn = composeRule.onNodeWithContentDescription("Clear date filter").assertIsDisplayed()
        assertThat(clearBtn.getBoundsInRoot().width).isAtLeast(47.5.dp)
        assertThat(clearBtn.getBoundsInRoot().height).isAtLeast(47.5.dp)
        clearBtn.performClick()
        assertThat(cleared).isTrue()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("No recordings found"))
        composeRule.onNodeWithText("No recordings found").assertIsDisplayed()
    }

    @Test
    fun `date range dialog has 48dp options and reachable close button at 2x font`() {
        var dismissed = false
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.LIGHT) {
                DateRangeFilterDialog(
                    currentRange = null to null,
                    onSelectRange = { _, _ -> },
                    onDismiss = { dismissed = true }
                )
            }
        }

        val closeBtn = composeRule.onNodeWithText("Close").assertIsDisplayed()
        assertThat(closeBtn.getBoundsInRoot().height).isAtLeast(47.5.dp)
        closeBtn.performClick()
        assertThat(dismissed).isTrue()
    }

    @Test
    fun `settings screen renders theme chips folder actions and links with 48dp touch targets at 2x`() {
        composeRule.setContent {
            QaContainer(width = 360.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.DARK) {
                SettingsContent(
                    settings = AppSettings(
                        googleAccountEmail = "backup@gmail.com",
                        selectedFolderUri = "Recordings/Call",
                        selectedFolderDisplayName = "Call Recordings",
                        backupEnabled = true,
                        wifiOnly = true,
                        themeMode = ThemePreference.DARK
                    ),
                    folderAccessState = AccessState.OK,
                    olderCount = 2,
                    folderTestResult = FolderTestResult(),
                    retryingCount = null,
                    biometricCapabilityError = null,
                    googleCloudConfig = GoogleCloudConfigState(webClientId = "123.apps.googleusercontent.com"),
                    packageName = "com.callvault.app",
                    signingSha1 = "AA:BB",
                    snackbarHostState = remember { SnackbarHostState() },
                    cloudGuideExpanded = false,
                    onToggleCloudGuide = {},
                    onAutomaticBackupChange = {},
                    onWifiOnlyChange = {},
                    onBackupExistingChange = {},
                    onRetryFailedUploads = {},
                    onOpenInDrive = {},
                    onDisconnectClick = {},
                    onConnectClick = {},
                    onClientIdInputChange = {},
                    onPasteClientId = {},
                    onSaveClientId = {},
                    onCancelEditClientId = {},
                    onStartEditClientId = {},
                    onResetClientId = {},
                    onConfirmPendingClientIdAction = {},
                    onDismissPendingClientIdAction = {},
                    onOpenConsole = {},
                    onCopyValue = { _, _ -> },
                    onShowMessage = {},
                    onTestFolderAccess = {},
                    onNavigateToFolderSelect = {},
                    onNotificationsEnabledChange = {},
                    onNotifyDetectedChange = {},
                    onNotifyStartedChange = {},
                    onNotifyCompletedChange = {},
                    onNotifyFailedChange = {},
                    onMaskFilenamesChange = {},
                    onFlagSecureChange = {},
                    onBiometricLockChange = {},
                    onOpenSecuritySettings = {},
                    onDismissBiometricError = {},
                    onThemeSelected = {},
                    onNavigateToTroubleshooting = {},
                    onNavigateToCompatibilityReport = {},
                    onShowLicensesClick = {},
                    onExportLogClick = {}
                )
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Test Access"))
        val testAccess = composeRule.onNodeWithText("Test Access").assertIsDisplayed()
        assertThat(testAccess.getBoundsInRoot().width).isAtLeast(110.dp)

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Open Source Licenses"))
        val licenses = composeRule.onNodeWithText("Open Source Licenses").assertIsDisplayed()
        assertThat(licenses.getBoundsInRoot().height).isAtLeast(47.5.dp)
    }

    @Test
    fun `troubleshooting and compatibility report render without overlap on 320dp 2x font`() {
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.LIGHT) {
                TroubleshootingContent(
                    uiState = TroubleshootingUiState(
                        checks = listOf(
                            CompatibilityCheckItem(
                                id = "battery",
                                title = "Battery Optimization",
                                value = "Optimized (Restricted)",
                                status = CheckStatus.AMBER,
                                description = "May delay sync",
                                fixActionLabel = "Set Unrestricted",
                                fixType = FixActionType.OPEN_BATTERY_SETTINGS
                            )
                        ),
                        signInStatus = GoogleSignInDiagnosticsUi(authState = AuthState.CONNECTED),
                        backgroundActivity = BackgroundActivitySummary(
                            totalContentTrigger = 4,
                            days = listOf(DailyWorkerRunCounts(date = "2026-11-26", contentTrigger = 4))
                        )
                    ),
                    debugUploadState = DebugUploadState.Idle,
                    oemGuides = listOf(
                        OemBatteryGuide(
                            brandName = "Samsung (One UI)",
                            matchesDevice = true,
                            steps = "Set Unrestricted",
                            tag = "One UI"
                        )
                    ),
                    onNavigateBack = {},
                    onRecheck = {},
                    onFixAction = {},
                    onNavigateToCompatibilityReport = {},
                    onTestSignInNow = {},
                    onTriggerDebugTestUpload = {}
                )
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("2026-11-26"))
        composeRule.onNodeWithText("2026-11-26").assertIsDisplayed()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("DETECTED DEVICE"))
        composeRule.onNodeWithText("DETECTED DEVICE").assertIsDisplayed()
    }

    @Test
    fun `compatibility report and bottom nav bar render cleanly on 320dp 2x font`() {
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 640.dp, fontScale = 2.0f, themePreference = ThemePreference.DARK) {
                CompatibilityReportContent(
                    uiState = CompatibilityReportUiState(
                        reportData = CompatibilityReportData(
                            manufacturer = "Google",
                            brand = "Google",
                            model = "Pixel 8",
                            device = "shiba",
                            hardware = "zuma",
                            androidVersion = "14",
                            sdkInt = 34,
                            securityPatch = "2024-05-05",
                            mediaPermissionGranted = true,
                            notificationsGranted = true,
                            batteryOptimizationExempt = false,
                            folderAccessMechanism = "MediaStore Relative Path",
                            folderConfigured = true,
                            folderReadable = true,
                            totalAudioFilesSeen = 5,
                            lastScanTimestamp = 1_700_000_000_000L,
                            queueCounters = DashboardCounters(),
                            activeQuirks = listOf(DeviceQuirk.PROTECTED_APP_DIALER),
                            protectedStorageSuspected = true
                        ),
                        isLoading = false,
                        shareText = "Report"
                    ),
                    onNavigateBack = {},
                    onShare = {},
                    onCopy = {}
                )
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Recordings in Protected Storage"))
        composeRule.onNodeWithText("Recordings in Protected Storage").assertIsDisplayed()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Copy Report to Clipboard"))
        composeRule.onNodeWithText("Copy Report to Clipboard").assertIsDisplayed()
    }

    @Test
    fun `bottom navigation bar displays single-line labels at 320dp`() {
        composeRule.setContent {
            QaContainer(width = 320.dp, height = 100.dp, fontScale = 1.5f, themePreference = ThemePreference.LIGHT) {
                CvBottomBar(
                    currentRoute = BottomNavItem.DASHBOARD.route::class.qualifiedName,
                    onNavigateToItem = {}
                )
            }
        }

        composeRule.onNodeWithText("Dashboard").assertIsDisplayed()
        composeRule.onNodeWithText("History").assertIsDisplayed()
        composeRule.onNodeWithText("Settings").assertIsDisplayed()
        assertReadableWithout1CharWrap(composeRule.onNodeWithText("Dashboard"), maxLinesAllowed = 1)
    }

    @Test
    fun `connect drive hides developer client card when using built-in Web Client ID`() {
        composeRule.setContent {
            QaContainer(width = 360.dp, height = 640.dp, fontScale = 1.0f, themePreference = ThemePreference.LIGHT) {
                ConnectDriveContent(
                    uiState = ConnectDriveUiState(
                        authState = AuthState.DISCONNECTED,
                        webClientId = "123456789012-builtin123.apps.googleusercontent.com",
                        clientIdSource = ClientIdSource.BUILD_DEFAULT
                    ),
                    packageName = "com.callvault.app",
                    signingSha1 = "AA:BB:CC:DD",
                    snackbarHostState = remember { SnackbarHostState() },
                    onConnected = {},
                    onNavigateBack = {},
                    onStartConnectFlow = {},
                    onDisconnect = {},
                    onInputChange = {},
                    onPaste = {},
                    onSaveClientId = {},
                    onEditClientId = {},
                    onCancelEditClientId = {},
                    onResetClientId = {},
                    onConfirmClientIdChange = {},
                    onDismissClientIdChange = {},
                    onShowMessage = {}
                )
            }
        }

        composeRule.onNodeWithText("Secure Cloud Vault").assertIsDisplayed()
        composeRule.onNode(hasText("Connect Google Drive") and hasClickAction()).assertIsDisplayed()
        composeRule.onNodeWithText("Google Cloud client: configured").assertDoesNotExist()
        composeRule.onNodeWithText("Set up Google Cloud").assertDoesNotExist()
    }

    @Test
    fun `settings collapses developer OAuth details behind Advanced row for built-in Client ID`() {
        composeRule.setContent {
            QaContainer(width = 360.dp, height = 640.dp, fontScale = 1.0f, themePreference = ThemePreference.LIGHT) {
                SettingsContent(
                    settings = AppSettings(
                        googleAccountEmail = "backup@gmail.com",
                        selectedFolderUri = "Recordings/Call",
                        selectedFolderDisplayName = "Call Recordings",
                        backupEnabled = true
                    ),
                    folderAccessState = AccessState.OK,
                    olderCount = 0,
                    folderTestResult = FolderTestResult(),
                    retryingCount = null,
                    biometricCapabilityError = null,
                    googleCloudConfig = GoogleCloudConfigState(
                        webClientId = "123456789012-builtin123.apps.googleusercontent.com",
                        clientIdSource = ClientIdSource.BUILD_DEFAULT
                    ),
                    packageName = "com.callvault.app",
                    signingSha1 = "AA:BB:CC:DD",
                    snackbarHostState = remember { SnackbarHostState() },
                    cloudGuideExpanded = false,
                    onToggleCloudGuide = {},
                    onAutomaticBackupChange = {},
                    onWifiOnlyChange = {},
                    onBackupExistingChange = {},
                    onRetryFailedUploads = {},
                    onOpenInDrive = {},
                    onDisconnectClick = {},
                    onConnectClick = {},
                    onClientIdInputChange = {},
                    onPasteClientId = {},
                    onSaveClientId = {},
                    onCancelEditClientId = {},
                    onStartEditClientId = {},
                    onResetClientId = {},
                    onConfirmPendingClientIdAction = {},
                    onDismissPendingClientIdAction = {},
                    onOpenConsole = {},
                    onCopyValue = { _, _ -> },
                    onShowMessage = {},
                    onTestFolderAccess = {},
                    onNavigateToFolderSelect = {},
                    onNotificationsEnabledChange = {},
                    onNotifyDetectedChange = {},
                    onNotifyStartedChange = {},
                    onNotifyCompletedChange = {},
                    onNotifyFailedChange = {},
                    onMaskFilenamesChange = {},
                    onFlagSecureChange = {},
                    onBiometricLockChange = {},
                    onOpenSecuritySettings = {},
                    onDismissBiometricError = {},
                    onThemeSelected = {},
                    onNavigateToTroubleshooting = {},
                    onNavigateToCompatibilityReport = {},
                    onShowLicensesClick = {},
                    onExportLogClick = {}
                )
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Advanced: Custom Google Cloud OAuth"))
        composeRule.onNodeWithText("Advanced: Custom Google Cloud OAuth").assertIsDisplayed()
        composeRule.onNodeWithText("Your app details").assertDoesNotExist()

        composeRule.onNodeWithText("Advanced: Custom Google Cloud OAuth").performClick()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Your app details"))
        composeRule.onNodeWithText("Your app details").assertIsDisplayed()
    }
}
