package com.callvault.app.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Brightness4
import androidx.compose.material.icons.filled.CellWifi
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.callvault.app.BuildConfig
import com.callvault.app.R
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.ui.components.AppSigningDetailsSection
import com.callvault.app.ui.components.ConfirmClientIdChangeDialog
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.CvTopBar
import com.callvault.app.ui.components.ErrorBanner
import com.callvault.app.ui.components.ExpandableGoogleCloudGuide
import com.callvault.app.ui.components.GoogleCloudConfigState
import com.callvault.app.ui.components.GoogleCloudConfiguredRow
import com.callvault.app.ui.components.GoogleCloudSetupCard
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.SectionHeader
import com.callvault.app.ui.components.SettingToggleRow
import com.callvault.app.ui.components.copyToClipboard
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import com.callvault.app.ui.theme.LocalLiquidGlassBottomPadding
import com.callvault.app.ui.theme.cvFilterChipBorder
import com.callvault.app.util.SigningInfo
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    onNavigateToTroubleshooting: () -> Unit,
    onNavigateToConnectDrive: () -> Unit,
    onNavigateToFolderSelect: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToCompatibilityReport: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val folderAccessState by viewModel.folderAccessState.collectAsStateWithLifecycle()
    val olderCount by viewModel.olderRecordingsCount.collectAsStateWithLifecycle()
    val isBackfillInProgress by viewModel.isBackfillInProgress.collectAsStateWithLifecycle()
    val folderTestResult by viewModel.folderTestResult.collectAsStateWithLifecycle()
    val retryingCount by viewModel.retryingCount.collectAsStateWithLifecycle()
    val failedCount by viewModel.failedCount.collectAsStateWithLifecycle()
    val biometricCapabilityError by viewModel.biometricCapabilityError.collectAsStateWithLifecycle()
    val googleCloudConfig by viewModel.googleCloudConfig.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val packageName = remember(context) { SigningInfo.getPackageName(context) }
    val signingSha1 = remember(context) { SigningInfo.getSigningSha1(context) }
    val copiedText = stringResource(R.string.google_cloud_copied_snackbar)
    val openConsoleErrorText = stringResource(R.string.google_cloud_open_console_error)
    val openDriveErrorText = stringResource(R.string.settings_open_drive_error)
    val shareLogTitle = stringResource(R.string.settings_share_log_title)
    val privacyPolicyUrl = stringResource(R.string.settings_privacy_policy_url)
    val supportEmail = stringResource(R.string.settings_support_email)
    val supportEmailError = stringResource(R.string.settings_support_email_error)
    val appName = stringResource(R.string.app_name)

    var showLicensesDialog by remember { mutableStateOf(false) }
    var showPrivacyDialog by remember { mutableStateOf(false) }
    var showDisconnectDialog by remember { mutableStateOf(false) }
    var cloudGuideExpanded by rememberSaveable { mutableStateOf(false) }

    val showMessage: (String) -> Unit = { msg ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    SettingsContent(
        settings = settings,
        folderAccessState = folderAccessState,
        olderCount = olderCount,
        isBackfillInProgress = isBackfillInProgress,
        folderTestResult = folderTestResult,
        retryingCount = retryingCount,
        failedCount = failedCount,
        biometricCapabilityError = biometricCapabilityError,
        googleCloudConfig = googleCloudConfig,
        packageName = packageName,
        signingSha1 = signingSha1,
        snackbarHostState = snackbarHostState,
        cloudGuideExpanded = cloudGuideExpanded,
        onToggleCloudGuide = { cloudGuideExpanded = !cloudGuideExpanded },
        onAutomaticBackupChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setAutomaticBackup(it)
        },
        onMobileAndWifiChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setMobileAndWifi(it)
        },
        onWifiOnlyChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setWifiOnly(it)
        },
        onBackupExistingChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setBackupExistingRecordings(it)
        },
        onRetryFailedUploads = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.retryFailedUploads()
        },
        onRetryEnabledChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setRetryEnabled(it)
        },
        onRetryScheduleChange = { minutes ->
            viewModel.setRetryScheduleMinutes(minutes)
        },
        onOpenInDrive = {
            try {
                val folderUrl = DriveRepository.folderBrowseUrl(settings.driveFolderId)
                val intent = Intent(Intent.ACTION_VIEW, folderUrl.toUri())
                context.startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(context, openDriveErrorText, Toast.LENGTH_SHORT).show()
            }
        },
        onDisconnectClick = { showDisconnectDialog = true },
        onConnectClick = onNavigateToConnectDrive,
        onClientIdInputChange = viewModel::onClientIdInputChange,
        onPasteClientId = viewModel::pasteClientId,
        onSaveClientId = viewModel::saveGoogleWebClientId,
        onCancelEditClientId = viewModel::cancelEditingClientId,
        onStartEditClientId = viewModel::startEditingClientId,
        onResetClientId = viewModel::resetGoogleWebClientId,
        onConfirmPendingClientIdAction = { viewModel.confirmPendingClientIdAction() },
        onDismissPendingClientIdAction = { viewModel.dismissPendingClientIdAction() },
        onOpenConsole = {
            try {
                val intent = Intent(
                    Intent.ACTION_VIEW,
                    "https://console.cloud.google.com/apis/credentials".toUri()
                )
                context.startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(context, openConsoleErrorText, Toast.LENGTH_SHORT).show()
            }
        },
        onCopyValue = { label, value ->
            copyToClipboard(context, label, value)
            showMessage(copiedText)
        },
        onShowMessage = showMessage,
        onTestFolderAccess = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.testFolderAccess()
        },
        onNavigateToFolderSelect = onNavigateToFolderSelect,
        onNotificationsEnabledChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setNotificationsEnabled(it)
        },
        onNotifyDetectedChange = { viewModel.setNotifyDetected(it) },
        onNotifyStartedChange = { viewModel.setNotifyStarted(it) },
        onNotifyCompletedChange = { viewModel.setNotifyCompleted(it) },
        onNotifyFailedChange = { viewModel.setNotifyFailed(it) },
        onMaskFilenamesChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setMaskFilenames(it)
        },
        onFlagSecureChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setFlagSecureEnabled(it)
        },
        onBiometricLockChange = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setBiometricLockEnabled(it)
        },
        onOpenSecuritySettings = {
            viewModel.clearBiometricCapabilityError()
            try {
                context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            } catch (_: Exception) {
                context.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        },
        onDismissBiometricError = { viewModel.clearBiometricCapabilityError() },
        onThemeSelected = { theme ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setThemeMode(theme)
        },
        onNavigateToTroubleshooting = onNavigateToTroubleshooting,
        onNavigateToCompatibilityReport = onNavigateToCompatibilityReport,
        onPrivacyPolicyClick = {
            if (privacyPolicyUrl.isNotBlank()) {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, privacyPolicyUrl.toUri()))
                } catch (_: Exception) {
                    showPrivacyDialog = true
                }
            } else {
                showPrivacyDialog = true
            }
        },
        onContactSupportClick = {
            val subject = "$appName Support (${BuildConfig.VERSION_NAME})"
            val mailtoUri = "mailto:$supportEmail?subject=${Uri.encode(subject)}".toUri()
            try {
                context.startActivity(Intent(Intent.ACTION_SENDTO, mailtoUri))
            } catch (_: Exception) {
                Toast.makeText(context, supportEmailError, Toast.LENGTH_SHORT).show()
            }
        },
        onShowLicensesClick = { showLicensesDialog = true },
        onExportLogClick = {
            scope.launch {
                val logContent = viewModel.generateRedactedDiagnosticLog()
                val sendIntent = Intent().apply {
                    action = Intent.ACTION_SEND
                    putExtra(Intent.EXTRA_TEXT, logContent)
                    type = "text/plain"
                }
                val shareIntent = Intent.createChooser(sendIntent, shareLogTitle)
                context.startActivity(shareIntent)
            }
        },
        modifier = modifier
    )

    // Disconnect Confirmation Dialog
    if (showDisconnectDialog) {
        AlertDialog(
            onDismissRequest = { showDisconnectDialog = false },
            title = { Text(stringResource(R.string.settings_disconnect_dialog_title)) },
            text = {
                Text(
                    text = stringResource(R.string.settings_disconnect_dialog_msg),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.disconnectGoogleAccount()
                        showDisconnectDialog = false
                    },
                    modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                ) {
                    Text(stringResource(R.string.settings_disconnect), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDisconnectDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Confirm Web Client ID Change / Reset while Drive is connected
    if (googleCloudConfig.pendingAction != null) {
        ConfirmClientIdChangeDialog(
            onConfirm = { viewModel.confirmPendingClientIdAction() },
            onDismiss = { viewModel.dismissPendingClientIdAction() }
        )
    }

    // Privacy Policy Summary Dialog (fallback when no external URL is configured)
    if (showPrivacyDialog) {
        AlertDialog(
            onDismissRequest = { showPrivacyDialog = false },
            title = { Text(stringResource(R.string.settings_privacy_policy_title)) },
            text = {
                Text(
                    text = stringResource(R.string.settings_privacy_dialog_summary, appName),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { showPrivacyDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                ) {
                    Text(stringResource(R.string.action_ok))
                }
            }
        )
    }

    // Open Source Licenses Dialog
    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            title = { Text(stringResource(R.string.settings_licenses_title)) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_licenses_intro, stringResource(R.string.app_name)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("• Kotlin Standard Library & Coroutines (Apache 2.0)", style = MaterialTheme.typography.bodySmall)
                    Text("• Android Jetpack: Compose, Room, WorkManager, DataStore, Navigation, Paging 3, Biometrics (Apache 2.0)", style = MaterialTheme.typography.bodySmall)
                    Text("• Google Dagger & Hilt (Apache 2.0)", style = MaterialTheme.typography.bodySmall)
                    Text("• Square OkHttp (Apache 2.0)", style = MaterialTheme.typography.bodySmall)
                    Text("• Google Truth & JUnit 4 (Apache 2.0 / EPL 1.0)", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showLicensesDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                ) {
                    Text(stringResource(R.string.action_ok))
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsContent(
    settings: AppSettings,
    folderAccessState: AccessState,
    olderCount: Int,
    folderTestResult: FolderTestResult,
    retryingCount: Int?,
    biometricCapabilityError: String?,
    googleCloudConfig: GoogleCloudConfigState,
    packageName: String,
    signingSha1: String?,
    snackbarHostState: SnackbarHostState,
    cloudGuideExpanded: Boolean,
    onToggleCloudGuide: () -> Unit,
    onAutomaticBackupChange: (Boolean) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onBackupExistingChange: (Boolean) -> Unit,
    onRetryFailedUploads: () -> Unit,
    onOpenInDrive: () -> Unit,
    onDisconnectClick: () -> Unit,
    onConnectClick: () -> Unit,
    onClientIdInputChange: (String) -> Unit,
    onPasteClientId: (String) -> Unit,
    onSaveClientId: () -> Unit,
    onCancelEditClientId: () -> Unit,
    onStartEditClientId: () -> Unit,
    onResetClientId: () -> Unit,
    onConfirmPendingClientIdAction: () -> Unit,
    onDismissPendingClientIdAction: () -> Unit,
    onOpenConsole: () -> Unit,
    onCopyValue: (String, String) -> Unit,
    onShowMessage: (String) -> Unit,
    onTestFolderAccess: () -> Unit,
    onNavigateToFolderSelect: () -> Unit,
    onNotificationsEnabledChange: (Boolean) -> Unit,
    onNotifyDetectedChange: (Boolean) -> Unit,
    onNotifyStartedChange: (Boolean) -> Unit,
    onNotifyCompletedChange: (Boolean) -> Unit,
    onNotifyFailedChange: (Boolean) -> Unit,
    onMaskFilenamesChange: (Boolean) -> Unit,
    onFlagSecureChange: (Boolean) -> Unit,
    onBiometricLockChange: (Boolean) -> Unit,
    onOpenSecuritySettings: () -> Unit,
    onDismissBiometricError: () -> Unit,
    onThemeSelected: (ThemePreference) -> Unit,
    onNavigateToTroubleshooting: () -> Unit,
    onNavigateToCompatibilityReport: () -> Unit,
    onShowLicensesClick: () -> Unit,
    onExportLogClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPrivacyPolicyClick: () -> Unit = {},
    onContactSupportClick: () -> Unit = {},
    onMobileAndWifiChange: (Boolean) -> Unit = { onWifiOnlyChange(!it) },
    failedCount: Int = 0,
    onRetryEnabledChange: (Boolean) -> Unit = {},
    onRetryScheduleChange: (List<Int>) -> Unit = {},
    isBackfillInProgress: Boolean = false
) {
    val glass = CallVaultTheme.liquidGlass
    val backdropHaze = LocalBackdropHazeState.current
    val bottomDockPadding = LocalLiquidGlassBottomPadding.current

    Box(modifier = modifier.fillMaxSize()) {
        if (backdropHaze == null) {
            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        }
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                CvTopBar(title = stringResource(R.string.settings_title))
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            modifier = Modifier.fillMaxSize()
        ) { innerPadding ->
            val layoutDirection = LocalLayoutDirection.current
            val stackFolderButtons = LocalDensity.current.fontScale >= 1.5f
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding())
                    .consumeWindowInsets(innerPadding),
                contentPadding = PaddingValues(
                    start = innerPadding.calculateStartPadding(layoutDirection) + CallVaultTheme.spacing.default,
                    end = innerPadding.calculateEndPadding(layoutDirection) + CallVaultTheme.spacing.default,
                    bottom = innerPadding.calculateBottomPadding() + bottomDockPadding + CallVaultTheme.spacing.xxl
                ),
                verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)
            ) {
            // =========================================================================
            // 1. BACKUP SECTION
            // =========================================================================
            item {
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                SectionHeader(title = stringResource(R.string.settings_section_backup), modifier = Modifier.semantics { heading() })
            }

            item {
                SettingsBackupCard(
                    isDriveConnected = settings.isDriveConnected,
                    isFolderSelected = settings.isFolderSelected,
                    folderAccessState = folderAccessState,
                    backupEnabled = settings.backupEnabled,
                    wifiOnly = settings.wifiOnly,
                    backupExistingRecordings = settings.backupExistingRecordings,
                    olderRecordingsCount = olderCount,
                    isBackfillInProgress = isBackfillInProgress,
                    retryingCount = retryingCount,
                    failedCount = failedCount,
                    onAutomaticBackupChange = onAutomaticBackupChange,
                    onMobileAndWifiChange = onMobileAndWifiChange,
                    onWifiOnlyChange = onWifiOnlyChange,
                    onBackupExistingChange = onBackupExistingChange,
                    onRetryFailedUploads = onRetryFailedUploads
                )
            }

            item {
                SectionHeader(title = stringResource(R.string.settings_section_retry), modifier = Modifier.semantics { heading() })
            }

            item {
                AutomaticRetryCard(
                    retryEnabled = settings.retryEnabled,
                    retryScheduleMinutes = settings.retryScheduleMinutes,
                    onRetryEnabledChange = onRetryEnabledChange,
                    onRetryScheduleChange = onRetryScheduleChange
                )
            }

            // =========================================================================
            // 2. GOOGLE DRIVE SECTION
            // =========================================================================
            item {
                SectionHeader(title = stringResource(R.string.settings_section_drive), modifier = Modifier.semantics { heading() })
            }

            item {
                SettingsGoogleDriveCard(
                    isDriveConnected = settings.isDriveConnected,
                    googleAccountEmail = settings.googleAccountEmail,
                    onOpenInDrive = onOpenInDrive,
                    onDisconnectClick = onDisconnectClick,
                    onConnectClick = onConnectClick
                )
            }

            if (BuildConfig.DEBUG) {
                item {
                    if (googleCloudConfig.showSetupForm) {
                    GoogleCloudSetupCard(
                        inputText = googleCloudConfig.inputText,
                        inputError = googleCloudConfig.inputError,
                        isSaved = googleCloudConfig.isSaved,
                        isEditingExisting = googleCloudConfig.isEditing && googleCloudConfig.hasValidClientId,
                        packageName = packageName,
                        signingSha1 = signingSha1,
                        onInputChange = onClientIdInputChange,
                        onPaste = onPasteClientId,
                        onSaveAndContinue = onSaveClientId,
                        onCancelEdit = onCancelEditClientId,
                        onShowMessage = onShowMessage
                    )
                } else if (googleCloudConfig.hasValidClientId && !googleCloudConfig.webClientId.isNullOrBlank()) {
                    if (googleCloudConfig.clientIdSource == ClientIdSource.BUILD_DEFAULT) {
                        var advancedExpanded by rememberSaveable { mutableStateOf(false) }
                        val stateText = stringResource(
                            if (advancedExpanded) R.string.state_expanded else R.string.state_collapsed
                        )
                        CvCard {
                            Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                                        .clickable(role = Role.Button) { advancedExpanded = !advancedExpanded }
                                        .semantics { stateDescription = stateText }
                                        .padding(vertical = CallVaultTheme.spacing.xs)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.settings_google_cloud_advanced_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = stringResource(R.string.settings_google_cloud_advanced_desc),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(
                                        imageVector = if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                AnimatedVisibility(
                                    visible = advancedExpanded,
                                    enter = expandVertically() + fadeIn(),
                                    exit = shrinkVertically() + fadeOut()
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                        SettingsGoogleCloudDetailsBody(
                                            googleCloudConfig = googleCloudConfig,
                                            packageName = packageName,
                                            signingSha1 = signingSha1,
                                            cloudGuideExpanded = cloudGuideExpanded,
                                            onToggleCloudGuide = onToggleCloudGuide,
                                            onStartEditClientId = onStartEditClientId,
                                            onResetClientId = onResetClientId,
                                            onOpenConsole = onOpenConsole,
                                            onCopyValue = onCopyValue
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        CvCard {
                            SettingsGoogleCloudDetailsBody(
                                googleCloudConfig = googleCloudConfig,
                                packageName = packageName,
                                signingSha1 = signingSha1,
                                cloudGuideExpanded = cloudGuideExpanded,
                                onToggleCloudGuide = onToggleCloudGuide,
                                onStartEditClientId = onStartEditClientId,
                                onResetClientId = onResetClientId,
                                onOpenConsole = onOpenConsole,
                                onCopyValue = onCopyValue
                            )
                        }
                    }
                }
                }
            }

            // =========================================================================
            // 3. RECORDING FOLDER SECTION
            // =========================================================================
            item {
                SectionHeader(title = stringResource(R.string.settings_section_folder), modifier = Modifier.semantics { heading() })
            }

            item {
                CvCard {
                    Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = settings.selectedFolderDisplayName ?: stringResource(R.string.settings_no_folder_selected),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (settings.isFolderSelected) stringResource(R.string.settings_local_dir) else stringResource(R.string.settings_folder_needed),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Test Access live feedback banner
                        AnimatedVisibility(
                            visible = folderTestResult.isTesting || folderTestResult.message != null,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        when (folderTestResult.isSuccess) {
                                            true -> CallVaultTheme.statusColors.completed.containerColor
                                            false -> CallVaultTheme.statusColors.failed.containerColor
                                            else -> MaterialTheme.colorScheme.surfaceVariant
                                        }
                                    )
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                if (folderTestResult.isTesting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.settings_scanning_dir),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (folderTestResult.isSuccess == true) Icons.Default.CheckCircle else Icons.Default.Error,
                                        contentDescription = null,
                                        tint = if (folderTestResult.isSuccess == true)
                                            CallVaultTheme.statusColors.completed.color
                                        else
                                            CallVaultTheme.statusColors.failed.color,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = folderTestResult.message ?: "",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (folderTestResult.isSuccess == true)
                                            CallVaultTheme.statusColors.completed.color
                                        else
                                            CallVaultTheme.statusColors.failed.color
                                    )
                                }
                            }
                        }

                        if (stackFolderButtons) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                SecondaryButton(
                                    text = stringResource(R.string.settings_test_access),
                                    onClick = onTestFolderAccess,
                                    fullWidth = true
                                )
                                PrimaryButton(
                                    text = stringResource(R.string.settings_change_folder),
                                    onClick = onNavigateToFolderSelect,
                                    fullWidth = true
                                )
                            }
                        } else {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                SecondaryButton(
                                    text = stringResource(R.string.settings_test_access),
                                    onClick = onTestFolderAccess,
                                    fullWidth = false,
                                    modifier = Modifier.weight(1f)
                                )
                                PrimaryButton(
                                    text = stringResource(R.string.settings_change_folder),
                                    onClick = onNavigateToFolderSelect,
                                    fullWidth = false,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // 4. NOTIFICATIONS SECTION
            // =========================================================================
            item {
                SectionHeader(title = stringResource(R.string.settings_section_notifications), modifier = Modifier.semantics { heading() })
            }

            item {
                CvCard(contentPadding = 0.dp) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                        modifier = Modifier.padding(vertical = CallVaultTheme.spacing.xs)
                    ) {
                        SettingToggleRow(
                            title = stringResource(R.string.settings_notif_master_title),
                            description = stringResource(R.string.settings_notif_master_desc),
                            checked = settings.notificationsEnabled,
                            onCheckedChange = onNotificationsEnabledChange,
                            icon = Icons.Default.Notifications
                        )

                        AnimatedVisibility(visible = settings.notificationsEnabled) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                                modifier = Modifier.padding(start = 8.dp)
                            ) {
                                SettingToggleRow(
                                    title = stringResource(R.string.settings_notif_completed_title),
                                    description = stringResource(R.string.settings_notif_completed_desc),
                                    checked = settings.notifyCompleted,
                                    onCheckedChange = onNotifyCompletedChange,
                                    icon = Icons.Default.CloudDone
                                )
                                SettingToggleRow(
                                    title = stringResource(R.string.settings_notif_failed_title),
                                    description = stringResource(R.string.settings_notif_failed_desc),
                                    checked = settings.notifyFailed,
                                    onCheckedChange = onNotifyFailedChange,
                                    icon = Icons.Default.ErrorOutline
                                )
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // 5. PRIVACY SECTION
            // =========================================================================
            item {
                SectionHeader(title = stringResource(R.string.settings_section_privacy), modifier = Modifier.semantics { heading() })
            }

            item {
                CvCard(contentPadding = 0.dp) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                        modifier = Modifier.padding(vertical = CallVaultTheme.spacing.xs)
                    ) {
                        SettingToggleRow(
                            title = stringResource(R.string.settings_mask_title),
                            description = stringResource(R.string.settings_mask_desc),
                            checked = settings.maskFilenames,
                            onCheckedChange = onMaskFilenamesChange,
                            icon = Icons.Default.VisibilityOff
                        )

                        SettingToggleRow(
                            title = stringResource(R.string.settings_flag_secure_title),
                            description = stringResource(R.string.settings_flag_secure_desc),
                            checked = settings.flagSecureEnabled,
                            onCheckedChange = onFlagSecureChange,
                            icon = Icons.Default.Security
                        )

                        SettingToggleRow(
                            title = stringResource(R.string.settings_biometric_title),
                            description = stringResource(R.string.settings_biometric_desc, stringResource(R.string.app_name)),
                            checked = settings.biometricLockEnabled,
                            onCheckedChange = onBiometricLockChange,
                            icon = Icons.Default.Fingerprint
                        )

                        AnimatedVisibility(
                            visible = biometricCapabilityError != null,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            biometricCapabilityError?.let { errorMsg ->
                                ErrorBanner(
                                    title = stringResource(R.string.settings_biometric_error_title),
                                    message = errorMsg,
                                    retryLabel = stringResource(R.string.settings_biometric_security_settings),
                                    onRetry = onOpenSecuritySettings,
                                    onDismiss = onDismissBiometricError
                                )
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // 6. APPEARANCE SECTION
            // =========================================================================
            item {
                SectionHeader(title = stringResource(R.string.settings_section_appearance), modifier = Modifier.semantics { heading() })
            }

            item {
                CvCard {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Brightness4,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_theme_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.settings_theme_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs)
                        ) {
                            ThemePreference.entries.forEach { theme ->
                                val isSelected = settings.themeMode == theme
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { onThemeSelected(theme) },
                                    shape = CircleShape,
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = if (isSelected) {
                                            glass.specularTopLeft.copy(alpha = if (glass.isDark) 0.45f else 0.92f)
                                        } else {
                                            glass.dividerColor
                                        }
                                    ),
                                    label = {
                                        Text(
                                            text = theme.title,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = glass.glassWell,
                                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        selectedContainerColor = if (glass.isDark) {
                                            Color(0x528C9EFF)
                                        } else {
                                            Color(0xF0FFFFFF)
                                        },
                                        selectedLabelColor = MaterialTheme.colorScheme.primary
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // 7. ABOUT SECTION
            // =========================================================================
            item {
                SectionHeader(title = stringResource(R.string.settings_section_about), modifier = Modifier.semantics { heading() })
            }

            item {
                CvCard {
                    Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(
                                        R.string.settings_version_format,
                                        BuildConfig.VERSION_NAME,
                                        BuildConfig.VERSION_CODE
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Privacy Statement Banner
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(glass.glassWell)
                                .border(1.dp, glass.dividerColor, RoundedCornerShape(14.dp))
                                .padding(CallVaultTheme.spacing.default)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_privacy_statement),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        // Help & Troubleshooting Link
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                                .clickable(role = Role.Button, onClick = onNavigateToTroubleshooting)
                                .padding(vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Help,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_troubleshooting_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.settings_troubleshooting_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Privacy Policy Link
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                                .clickable(role = Role.Button, onClick = onPrivacyPolicyClick)
                                .padding(vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PrivacyTip,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_privacy_policy_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.settings_privacy_policy_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        // Contact Support Link
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                                .clickable(role = Role.Button, onClick = onContactSupportClick)
                                .padding(vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Email,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_contact_support_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.settings_contact_support_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Open Source Licenses Link
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                                .clickable(role = Role.Button, onClick = onShowLicensesClick)
                                .padding(vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Description,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_licenses_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.settings_licenses_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (BuildConfig.DEBUG) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                            // Developer-only: Device Compatibility Report Link
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                                    .clickable(onClick = onNavigateToCompatibilityReport)
                                    .padding(vertical = 4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PhoneAndroid,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.settings_report_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_report_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            // Developer-only: Export diagnostic log button
                            SecondaryButton(
                                text = stringResource(R.string.settings_export_log),
                                icon = Icons.Default.Share,
                                fullWidth = true,
                                onClick = onExportLogClick
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
fun SettingsBackupCard(
    isDriveConnected: Boolean,
    isFolderSelected: Boolean,
    folderAccessState: AccessState,
    backupEnabled: Boolean,
    wifiOnly: Boolean,
    backupExistingRecordings: Boolean,
    olderRecordingsCount: Int,
    retryingCount: Int?,
    onAutomaticBackupChange: (Boolean) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onBackupExistingChange: (Boolean) -> Unit,
    onRetryFailedUploads: () -> Unit,
    modifier: Modifier = Modifier,
    onMobileAndWifiChange: (Boolean) -> Unit = { onWifiOnlyChange(!it) },
    failedCount: Int = 0,
    isBackfillInProgress: Boolean = false
) {
    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
            val isFolderReady = isFolderSelected && folderAccessState == AccessState.OK
            val canEnableBackup = isDriveConnected && isFolderReady
            val backupDescription = when {
                !isDriveConnected && !isFolderSelected ->
                    stringResource(R.string.dashboard_backup_hint_neither)
                !isDriveConnected ->
                    stringResource(R.string.dashboard_backup_hint_no_drive)
                !isFolderSelected ->
                    stringResource(R.string.dashboard_backup_hint_no_folder)
                folderAccessState != AccessState.OK ->
                    stringResource(R.string.dashboard_backup_hint_no_access)
                else ->
                    stringResource(R.string.dashboard_backup_hint_active)
            }
            SettingToggleRow(
                title = stringResource(R.string.dashboard_backup_title),
                description = backupDescription,
                checked = backupEnabled,
                enabled = canEnableBackup,
                onCheckedChange = onAutomaticBackupChange,
                icon = Icons.Default.Cloud
            )

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(vertical = CallVaultTheme.spacing.xs)
            )

            Text(
                text = stringResource(R.string.settings_upload_over_caption),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = CallVaultTheme.spacing.default,
                    vertical = CallVaultTheme.spacing.xs
                )
            )

            SettingToggleRow(
                title = stringResource(R.string.settings_upload_mobile_wifi_title),
                description = stringResource(R.string.settings_upload_mobile_wifi_desc),
                checked = !wifiOnly,
                onCheckedChange = onMobileAndWifiChange,
                icon = Icons.Default.CellWifi
            )

            SettingToggleRow(
                title = stringResource(R.string.settings_wifi_only_title),
                description = stringResource(R.string.settings_wifi_only_desc),
                checked = wifiOnly,
                onCheckedChange = onWifiOnlyChange,
                icon = Icons.Default.Wifi
            )

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(vertical = CallVaultTheme.spacing.xs)
            )

            val existingDescription = when {
                isBackfillInProgress ->
                    stringResource(R.string.settings_existing_scanning_desc)
                backupExistingRecordings && olderRecordingsCount > 0 ->
                    pluralStringResource(R.plurals.settings_existing_count_desc, olderRecordingsCount, olderRecordingsCount)
                backupExistingRecordings ->
                    stringResource(R.string.settings_existing_included_desc)
                olderRecordingsCount > 0 ->
                    pluralStringResource(R.plurals.settings_existing_count_desc, olderRecordingsCount, olderRecordingsCount)
                else ->
                    stringResource(R.string.settings_existing_default_desc)
            }
            SettingToggleRow(
                title = stringResource(R.string.settings_existing_title),
                description = existingDescription,
                checked = backupExistingRecordings,
                onCheckedChange = onBackupExistingChange,
                icon = Icons.Default.Refresh
            )
        }
    }
}

@Composable
private fun SettingsGoogleCloudDetailsBody(
    googleCloudConfig: GoogleCloudConfigState,
    packageName: String,
    signingSha1: String?,
    cloudGuideExpanded: Boolean,
    onToggleCloudGuide: () -> Unit,
    onStartEditClientId: () -> Unit,
    onResetClientId: () -> Unit,
    onOpenConsole: () -> Unit,
    onCopyValue: (String, String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)) {
        GoogleCloudConfiguredRow(
            webClientId = googleCloudConfig.webClientId.orEmpty(),
            source = googleCloudConfig.clientIdSource,
            title = stringResource(R.string.settings_google_cloud_config_title),
            showSource = true,
            onEdit = onStartEditClientId,
            onReset = onResetClientId
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        ExpandableGoogleCloudGuide(
            expanded = cloudGuideExpanded,
            onToggle = onToggleCloudGuide,
            onOpenConsole = onOpenConsole
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        AppSigningDetailsSection(
            packageName = packageName,
            signingSha1 = signingSha1,
            onCopy = onCopyValue
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsGoogleDriveCard(
    isDriveConnected: Boolean,
    googleAccountEmail: String?,
    onOpenInDrive: () -> Unit,
    onDisconnectClick: () -> Unit,
    onConnectClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Cloud,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_connected_account),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = googleAccountEmail ?: stringResource(R.string.settings_not_connected),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = if (isDriveConnected)
                            MaterialTheme.colorScheme.onSurfaceVariant
                        else
                            MaterialTheme.colorScheme.error
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                itemVerticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.settings_cloud_folder),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.settings_cloud_folder_path, DriveRepository.DRIVE_FOLDER_NAME),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (isDriveConnected) {
                    TextButton(onClick = onOpenInDrive) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.settings_open_in_drive),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (isDriveConnected) {
                    SecondaryButton(
                        text = stringResource(R.string.settings_disconnect),
                        fullWidth = false,
                        onClick = onDisconnectClick
                    )
                } else {
                    PrimaryButton(
                        text = stringResource(R.string.connect_drive_title),
                        fullWidth = false,
                        onClick = onConnectClick
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsBackupCardPreviewContent() {
    SettingsBackupCard(
        isDriveConnected = true,
        isFolderSelected = true,
        folderAccessState = AccessState.OK,
        backupEnabled = true,
        wifiOnly = false,
        backupExistingRecordings = false,
        olderRecordingsCount = 12,
        retryingCount = null,
        failedCount = 2,
        onAutomaticBackupChange = {},
        onWifiOnlyChange = {},
        onBackupExistingChange = {},
        onRetryFailedUploads = {},
        modifier = Modifier.padding(16.dp)
    )
}

@Preview(
    name = "Backup Card - Light 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SettingsBackupCardLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        SettingsBackupCardPreviewContent()
    }
}

@Preview(
    name = "Backup Card - Light 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SettingsBackupCardLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        SettingsBackupCardPreviewContent()
    }
}

@Preview(
    name = "Backup Card - Dark 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SettingsBackupCardDark1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        SettingsBackupCardPreviewContent()
    }
}

@Preview(
    name = "Backup Card - Dark 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SettingsBackupCardDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        SettingsBackupCardPreviewContent()
    }
}

@Composable
private fun SettingsGoogleDriveCardPreviewContent(connected: Boolean = true) {
    SettingsGoogleDriveCard(
        isDriveConnected = connected,
        googleAccountEmail = if (connected) "alice.recordings.backup@gmail.com" else null,
        onOpenInDrive = {},
        onDisconnectClick = {},
        onConnectClick = {},
        modifier = Modifier.padding(16.dp)
    )
}

@Preview(
    name = "Google Drive Card - Light 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SettingsGoogleDriveCardLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        SettingsGoogleDriveCardPreviewContent(connected = true)
    }
}

@Preview(
    name = "Google Drive Card - Light 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SettingsGoogleDriveCardLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        SettingsGoogleDriveCardPreviewContent(connected = true)
    }
}

@Preview(
    name = "Google Drive Card - Dark 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SettingsGoogleDriveCardDark1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        SettingsGoogleDriveCardPreviewContent(connected = true)
    }
}

@Preview(
    name = "Google Drive Card - Dark 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SettingsGoogleDriveCardDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        SettingsGoogleDriveCardPreviewContent(connected = true)
    }
}

@Preview(
    name = "Google Drive Card Disconnected - Light 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SettingsGoogleDriveCardDisconnectedLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        SettingsGoogleDriveCardPreviewContent(connected = false)
    }
}

@Preview(
    name = "Google Drive Card Disconnected - Dark 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SettingsGoogleDriveCardDisconnectedDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        SettingsGoogleDriveCardPreviewContent(connected = false)
    }
}

@Composable
private fun SettingsScreenPreviewContent(themePreference: ThemePreference) {
    CallVaultTheme(themePreference = themePreference) {
        SettingsContent(
            settings = AppSettings(
                googleAccountEmail = "backup.user@gmail.com",
                selectedFolderUri = "Recordings/Call",
                selectedFolderDisplayName = "Call Recordings",
                backupEnabled = true,
                wifiOnly = false,
                themeMode = themePreference
            ),
            folderAccessState = AccessState.OK,
            olderCount = 4,
            folderTestResult = FolderTestResult(isSuccess = true, fileCount = 12, message = "Access confirmed: 12 audio recordings verified"),
            retryingCount = null,
            biometricCapabilityError = null,
            googleCloudConfig = GoogleCloudConfigState(
                webClientId = "123456789012-abc.apps.googleusercontent.com"
            ),
            packageName = "com.callvault.app",
            signingSha1 = "A1:B2:C3:D4",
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

@Preview(
    name = "Settings Screen - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SettingsScreenLight1xPreview() {
    SettingsScreenPreviewContent(ThemePreference.LIGHT)
}

@Preview(
    name = "Settings Screen - Light 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SettingsScreenLight2xPreview() {
    SettingsScreenPreviewContent(ThemePreference.LIGHT)
}

@Preview(
    name = "Settings Screen - Dark 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SettingsScreenDark1xPreview() {
    SettingsScreenPreviewContent(ThemePreference.DARK)
}

@Preview(
    name = "Settings Screen - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SettingsScreenDark2xPreview() {
    SettingsScreenPreviewContent(ThemePreference.DARK)
}
