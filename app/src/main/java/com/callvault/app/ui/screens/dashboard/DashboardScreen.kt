package com.callvault.app.ui.screens.dashboard

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.callvault.app.R
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.diagnostics.PipelineNetworkState
import com.callvault.app.domain.model.ActiveUploadProgress
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.HistoryItemModel
import java.util.concurrent.TimeUnit
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.source.AccessState
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.ErrorBanner
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.LiquidGlassIconButton
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.StatTile
import com.callvault.app.ui.components.liquidGlassSurface
import com.callvault.app.ui.screens.history.HistoryViewModel
import com.callvault.app.ui.theme.CallVaultMotion
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import com.callvault.app.ui.theme.LocalLiquidGlassBottomPadding
import com.callvault.app.ui.theme.withTabularFigures
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import com.callvault.app.util.BatterySettingsNavigator

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    onNavigateToHistoryFiltered: (UploadStatus?) -> Unit,
    onNavigateToPreview: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToFolderSelect: () -> Unit,
    onNavigateToConnectDrive: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToTroubleshooting: () -> Unit = {},
    onNavigateToPipelineDiagnostics: () -> Unit = {},
    viewModel: DashboardViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? Activity
    val haptic = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.userMessage.collect { msg ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    val consentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onConsentResult(
            success = result.resultCode == Activity.RESULT_OK,
            activity = activity,
            onNavigateToConnectDrive = onNavigateToConnectDrive
        )
    }

    LaunchedEffect(uiState.pendingConsentIntent) {
        val pendingIntent = uiState.pendingConsentIntent
        if (pendingIntent != null) {
            consentLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        }
    }

    var showMediaRationaleDialog by remember { mutableStateOf(false) }
    var showMediaDeniedDialog by remember { mutableStateOf(false) }
    var showNotifRationaleDialog by remember { mutableStateOf(false) }
    var showNotifDeniedDialog by remember { mutableStateOf(false) }
    var pendingEnableAfterNotifPrompt by remember { mutableStateOf(false) }
    var hasPromptedNotifAtEnable by remember { mutableStateOf(false) }

    val mediaPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshSystemState()
    }

    // Media audio permission launcher
    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshSystemState()
        if (!granted) {
            showMediaDeniedDialog = true
        }
    }

    val handleEnableNotificationsAction: () -> Unit = {
        val enablingInAppOnly = !uiState.settings.notificationsEnabled && uiState.setupChecklist.areNotificationsAllowed
        if (!uiState.settings.notificationsEnabled) {
            viewModel.enableInAppNotifications()
        }
        if (!enablingInAppOnly) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !uiState.setupChecklist.areNotificationsAllowed
            ) {
                pendingEnableAfterNotifPrompt = false
                showNotifRationaleDialog = true
            } else {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
                context.startActivity(intent)
            }
        }
    }

    // Notification permission launcher
    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshSystemState()
        val shouldCompleteChecklist = pendingEnableAfterNotifPrompt
        pendingEnableAfterNotifPrompt = false
        if (shouldCompleteChecklist) {
            viewModel.completeChecklistAndEnableBackup()
        } else {
            if (!granted) {
                showNotifDeniedDialog = true
            }
            viewModel.triggerManualSync()
        }
    }

    // Auto-complete setup when all 5 checklist steps are fulfilled
    LaunchedEffect(uiState.setupChecklist.isComplete, uiState.showFirstRunChecklist) {
        if (uiState.showFirstRunChecklist && uiState.setupChecklist.isComplete && !uiState.isCelebrating) {
            viewModel.completeChecklistAndEnableBackup()
        }
    }

    DashboardContent(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onRefreshClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.triggerManualSync(scheduleExpeditedWorker = true)
        },
        onAutomaticBackupChange = { enabled ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.setAutomaticBackup(enabled)
        },
        onAttentionAction = { issue ->
            when (issue) {
                VaultAttentionIssue.AUTH_EXPIRED ->
                    viewModel.onAuthExpiredSignInClick(
                        activity = activity,
                        onNavigateToConnectDrive = onNavigateToConnectDrive
                    )
                VaultAttentionIssue.FOLDER_PERMISSION_LOST -> onNavigateToFolderSelect()
                VaultAttentionIssue.DRIVE_FULL -> {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, "https://drive.google.com/drive/u/0/quota".toUri())
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        onNavigateToSettings()
                    }
                }
                VaultAttentionIssue.BATTERY_RESTRICTION -> {
                    viewModel.onBatteryExemptionLaunched()
                    BatterySettingsNavigator.openBatteryOptimizationSettings(context)
                }
                VaultAttentionIssue.WORKER_STOPPED -> onNavigateToTroubleshooting()
                VaultAttentionIssue.NOTIFICATIONS_OFF -> handleEnableNotificationsAction()
            }
        },
        onBannerAction = { banner ->
            when (banner.action) {
                DashboardBannerAction.REAUTH_DRIVE ->
                    viewModel.onAuthExpiredSignInClick(
                        activity = activity,
                        onNavigateToConnectDrive = onNavigateToConnectDrive
                    )
                DashboardBannerAction.FIX_FOLDER -> onNavigateToFolderSelect()
                DashboardBannerAction.REQUEST_MEDIA_PERMISSION -> showMediaRationaleDialog = true
                DashboardBannerAction.MANAGE_DRIVE_STORAGE -> {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, "https://drive.google.com/drive/u/0/quota".toUri())
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        onNavigateToSettings()
                    }
                }
                DashboardBannerAction.OPEN_SETTINGS -> onNavigateToSettings()
                DashboardBannerAction.OPEN_APP_SETTINGS -> {
                    viewModel.onBatteryExemptionLaunched()
                    BatterySettingsNavigator.openOemBackgroundSettings(context)
                }
                DashboardBannerAction.OPEN_TROUBLESHOOTING -> onNavigateToTroubleshooting()
                DashboardBannerAction.OPEN_PIPELINE_DIAGNOSTICS -> onNavigateToPipelineDiagnostics()
                DashboardBannerAction.REQUEST_BATTERY_EXEMPTION -> {
                    viewModel.onBatteryExemptionLaunched()
                    BatterySettingsNavigator.openBatteryOptimizationSettings(context)
                }
                DashboardBannerAction.ENABLE_NOTIFICATIONS -> handleEnableNotificationsAction()
            }
        },
        onDismissAttention = { viewModel.clearAttentionIssue() },
        onNavigateToHistoryFiltered = onNavigateToHistoryFiltered,
        onNavigateToConnectDrive = onNavigateToConnectDrive,
        onNavigateToFolderSelect = onNavigateToFolderSelect,
        onRetryAllFailed = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.retryAllFailedUploads()
        },
        onChecklistAllowMedia = { showMediaRationaleDialog = true },
        onChecklistAllowNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pendingEnableAfterNotifPrompt = false
                showNotifRationaleDialog = true
            } else {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
                context.startActivity(intent)
            }
        },
        onChecklistAllowBackground = {
            viewModel.onBatteryExemptionLaunched()
            BatterySettingsNavigator.openBatteryOptimizationSettings(context)
        },
        onChecklistEnableBackup = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !uiState.setupChecklist.areNotificationsAllowed &&
                !hasPromptedNotifAtEnable
            ) {
                hasPromptedNotifAtEnable = true
                pendingEnableAfterNotifPrompt = true
                showNotifRationaleDialog = true
            } else {
                viewModel.completeChecklistAndEnableBackup()
            }
        },
        modifier = modifier
    )

    // Media Audio Permission Rationale Dialog
    if (showMediaRationaleDialog) {
        val appName = stringResource(R.string.app_name)
        AlertDialog(
            onDismissRequest = { showMediaRationaleDialog = false },
            title = { Text(stringResource(R.string.perm_media_rationale_title)) },
            text = { Text(stringResource(R.string.perm_media_rationale_msg, appName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showMediaRationaleDialog = false
                        mediaPermLauncher.launch(mediaPermission)
                    }
                ) {
                    Text(stringResource(R.string.action_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { showMediaRationaleDialog = false }) {
                    Text(stringResource(R.string.action_not_now))
                }
            }
        )
    }

    // Media Permission Denied -> Open Settings Guidance Dialog
    if (showMediaDeniedDialog) {
        val appName = stringResource(R.string.app_name)
        AlertDialog(
            onDismissRequest = { showMediaDeniedDialog = false },
            title = { Text(stringResource(R.string.perm_media_blocked_title)) },
            text = { Text(stringResource(R.string.perm_media_blocked_msg, appName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showMediaDeniedDialog = false
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", context.packageName, null)
                        }
                        context.startActivity(intent)
                    }
                ) {
                    Text(stringResource(R.string.perm_open_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = { showMediaDeniedDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Notification Permission Rationale Dialog
    if (showNotifRationaleDialog) {
        val appName = stringResource(R.string.app_name)
        AlertDialog(
            onDismissRequest = {
                showNotifRationaleDialog = false
                if (pendingEnableAfterNotifPrompt) {
                    pendingEnableAfterNotifPrompt = false
                    viewModel.completeChecklistAndEnableBackup()
                }
            },
            title = { Text(stringResource(R.string.perm_notif_rationale_title)) },
            text = { Text(stringResource(R.string.perm_notif_rationale_msg, appName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showNotifRationaleDialog = false
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            }
                            context.startActivity(intent)
                        }
                    }
                ) {
                    Text(stringResource(R.string.perm_notif_allow))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showNotifRationaleDialog = false
                        if (pendingEnableAfterNotifPrompt) {
                            pendingEnableAfterNotifPrompt = false
                            viewModel.completeChecklistAndEnableBackup()
                        }
                    }
                ) {
                    Text(stringResource(R.string.action_skip))
                }
            }
        )
    }

    // Notification Permission Denied -> App Notification Settings Dialog
    if (showNotifDeniedDialog) {
        AlertDialog(
            onDismissRequest = { showNotifDeniedDialog = false },
            title = { Text(stringResource(R.string.perm_notif_blocked_title)) },
            text = { Text(stringResource(R.string.perm_notif_blocked_msg)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showNotifDeniedDialog = false
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        }
                        context.startActivity(intent)
                    }
                ) {
                    Text(stringResource(R.string.perm_notif_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = { showNotifDeniedDialog = false }) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }

    // OEM Battery / Background Activity Confirmation Dialog (OnePlus / ColorOS / Xiaomi / Vivo)
    uiState.oemBatteryDialog?.let { dialog ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissOemBatteryDialog() },
            title = { Text(stringResource(R.string.oem_battery_dialog_title)) },
            text = {
                Text(
                    text = stringResource(R.string.oem_battery_dialog_intro, dialog.deviceName) +
                        "\n\n" + dialog.steps,
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.confirmOemBatteryEnabled() },
                    modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                ) {
                    Text(stringResource(R.string.oem_battery_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.dismissOemBatteryDialog()
                        viewModel.onBatteryExemptionLaunched()
                        BatterySettingsNavigator.openOemBackgroundSettings(context)
                    },
                    modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                ) {
                    Text(stringResource(R.string.oem_battery_dialog_open_settings))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardContent(
    uiState: DashboardUiState,
    snackbarHostState: SnackbarHostState,
    onRefreshClick: () -> Unit,
    onAttentionAction: (VaultAttentionIssue) -> Unit,
    onDismissAttention: () -> Unit,
    onNavigateToHistoryFiltered: (UploadStatus?) -> Unit,
    modifier: Modifier = Modifier,
    onAutomaticBackupChange: (Boolean) -> Unit = {},
    onNavigateToConnectDrive: () -> Unit = {},
    onNavigateToFolderSelect: () -> Unit = {},
    onRetryAllFailed: () -> Unit = {},
    onChecklistAllowMedia: () -> Unit = {},
    onChecklistAllowNotifications: () -> Unit = {},
    onChecklistAllowBackground: () -> Unit = {},
    onChecklistEnableBackup: () -> Unit = {},
    onBannerAction: ((DashboardBannerModel) -> Unit)? = null
) {
    val glass = CallVaultTheme.liquidGlass
    val backdropHaze = LocalBackdropHazeState.current
    val bottomDockPadding = LocalLiquidGlassBottomPadding.current
    val isInspection = LocalInspectionMode.current

    Box(modifier = modifier.fillMaxSize()) {
        if (backdropHaze == null) {
            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        }
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                val topBarModifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (backdropHaze != null && !isInspection) {
                            Modifier.hazeEffect(
                                state = backdropHaze,
                                style = HazeStyle(
                                    backgroundColor = Color.Transparent,
                                    tint = HazeTint(glass.hazeTintColor),
                                    blurRadius = 22.dp,
                                    noiseFactor = 0.02f
                                )
                            )
                        } else {
                            Modifier
                        }
                    )
                    .background(glass.topBarBrush)
                Column(modifier = topBarModifier) {
                    CenterAlignedTopAppBar(
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Security,
                                    contentDescription = stringResource(R.string.dashboard_vault_icon_cd),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        },
                        actions = {
                            LiquidGlassIconButton(
                                onClick = onRefreshClick,
                                enabled = !uiState.isSyncing,
                                tint = if (uiState.isSyncing) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            ) {
                                Icon(
                                    imageVector = if (uiState.isSyncing) Icons.Default.CloudSync else Icons.Default.Refresh,
                                    contentDescription = if (uiState.isSyncing) {
                                        stringResource(R.string.dashboard_syncing_cd)
                                    } else {
                                        stringResource(R.string.dashboard_refresh_cd)
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent
                        )
                    )
                    HorizontalDivider(thickness = 1.dp, color = glass.dividerColor)
                }
            },
            modifier = Modifier.fillMaxSize()
        ) { innerPadding ->
            val layoutDirection = LocalLayoutDirection.current
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding())
                    .consumeWindowInsets(innerPadding)
                    .testTag("dashboard_list"),
                contentPadding = PaddingValues(
                    start = innerPadding.calculateStartPadding(layoutDirection) + CallVaultTheme.spacing.default,
                    end = innerPadding.calculateEndPadding(layoutDirection) + CallVaultTheme.spacing.default,
                    top = CallVaultTheme.spacing.sm,
                    bottom = innerPadding.calculateBottomPadding() + bottomDockPadding + CallVaultTheme.spacing.xxl
                ),
                verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)
            ) {
            if (uiState.showFirstRunChecklist || uiState.isCelebrating) {
                item(key = "setup_checklist") {
                    FirstRunSetupChecklistCard(
                        checklist = uiState.setupChecklist,
                        hasSelectedFolderUri = uiState.settings.isFolderSelected,
                        isOemBackgroundConfirmed = uiState.isOemBackgroundConfirmed,
                        isCelebrating = uiState.isCelebrating,
                        onConnectDrive = onNavigateToConnectDrive,
                        onSelectFolder = onNavigateToFolderSelect,
                        onAllowMedia = onChecklistAllowMedia,
                        onAllowNotifications = onChecklistAllowNotifications,
                        onAllowBackground = onChecklistAllowBackground,
                        onEnableBackup = onChecklistEnableBackup
                    )
                }
            } else {
                // Single prioritized attention banner (uses diagnostic banner when provided; falls back to legacy VaultAttentionIssue)
                val activeBanner = uiState.attentionBanner ?: uiState.attentionIssue?.let { issue ->
                    val defaultAction = when (issue) {
                        VaultAttentionIssue.AUTH_EXPIRED -> DashboardBannerAction.REAUTH_DRIVE
                        VaultAttentionIssue.FOLDER_PERMISSION_LOST -> DashboardBannerAction.FIX_FOLDER
                        VaultAttentionIssue.DRIVE_FULL -> DashboardBannerAction.MANAGE_DRIVE_STORAGE
                        VaultAttentionIssue.BATTERY_RESTRICTION -> DashboardBannerAction.REQUEST_BATTERY_EXEMPTION
                        VaultAttentionIssue.WORKER_STOPPED -> DashboardBannerAction.OPEN_TROUBLESHOOTING
                        VaultAttentionIssue.NOTIFICATIONS_OFF -> DashboardBannerAction.ENABLE_NOTIFICATIONS
                    }
                    issue.toDefaultBanner(defaultAction)
                }
                activeBanner?.let { banner ->
                    item(key = "attention_banner") {
                        val appName = stringResource(R.string.app_name)
                        ErrorBanner(
                            title = stringResource(banner.titleRes),
                            message = if (banner.formatWithAppName) {
                                stringResource(banner.messageRes, appName)
                            } else {
                                stringResource(banner.messageRes)
                            },
                            onRetry = {
                                if (onBannerAction != null) {
                                    onBannerAction(banner)
                                } else {
                                    banner.issue?.let(onAttentionAction)
                                }
                            },
                            retryLabel = stringResource(banner.actionLabelRes),
                            onDismiss = onDismissAttention
                        )
                    }
                }

                // Protection ring with backup status pill, live upload progress, and "Last backup" time
                item(key = "protection_ring") {
                    HeroVaultStatusCard(
                        counters = uiState.counters,
                        settings = uiState.settings,
                        networkState = uiState.networkState,
                        activeUpload = uiState.activeUpload,
                        lastBackupRelativeTime = formatLocalizedLastBackupTime(
                            lastCompletedTimestamp = uiState.counters.lastSuccessfulBackupTimestamp,
                            currentTimeMillis = uiState.currentTimeMillis
                        ),
                        modifier = Modifier.testTag("dashboard_hero_card")
                    )
                }

                // Stat tiles: Uploaded (+ total size), Pending, Failed (+ Retry All)
                item(key = "stat_tiles") {
                    val stackTiles = LocalDensity.current.fontScale >= 1.5f
                    val uploadedSizeText = HistoryViewModel.formatFileSize(uiState.counters.uploadedTotalBytes)
                    val isWaitingForWifi = uiState.settings.backupEnabled &&
                        uiState.settings.wifiOnly &&
                        uiState.networkState != PipelineNetworkState.CONNECTED
                    val isOffline = uiState.settings.backupEnabled &&
                        !uiState.settings.wifiOnly &&
                        uiState.networkState == PipelineNetworkState.OFFLINE
                    val pendingSubtitle = when {
                        uiState.counters.pendingCount == 0 -> stringResource(R.string.dashboard_stat_all_synced)
                        !uiState.settings.backupEnabled -> stringResource(R.string.dashboard_stat_paused)
                        isWaitingForWifi -> stringResource(R.string.dashboard_stat_on_wifi)
                        isOffline -> stringResource(R.string.dashboard_stat_offline)
                        else -> stringResource(R.string.dashboard_stat_waiting)
                    }
                    val failedCount = uiState.counters.failedCount
                    val failedFooter: @Composable () -> Unit = {
                        if (failedCount > 0) {
                            RetryAllTilePill(
                                isRetrying = uiState.isRetryingFailed,
                                expandedWidth = stackTiles,
                                onClick = onRetryAllFailed
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.dashboard_stat_all_clear),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = CallVaultTheme.statusColors.completed.color,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (stackTiles) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatTile(
                                title = stringResource(R.string.dashboard_stat_uploaded),
                                value = uiState.counters.uploadedCount.toString(),
                                subtitle = uploadedSizeText,
                                icon = Icons.Default.CloudDone,
                                iconTint = CallVaultTheme.statusColors.completed.color,
                                iconBackground = CallVaultTheme.statusColors.completed.containerColor,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { onNavigateToHistoryFiltered(UploadStatus.COMPLETED) }
                            )
                            StatTile(
                                title = stringResource(R.string.dashboard_stat_pending),
                                value = uiState.counters.pendingCount.toString(),
                                subtitle = pendingSubtitle,
                                icon = Icons.Default.HourglassTop,
                                iconTint = CallVaultTheme.statusColors.waiting.color,
                                iconBackground = CallVaultTheme.statusColors.waiting.containerColor,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { onNavigateToHistoryFiltered(UploadStatus.WAITING) }
                            )
                            StatTile(
                                title = stringResource(R.string.dashboard_stat_failed),
                                value = failedCount.toString(),
                                icon = Icons.Default.Error,
                                iconTint = CallVaultTheme.statusColors.failed.color,
                                iconBackground = CallVaultTheme.statusColors.failed.containerColor,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { onNavigateToHistoryFiltered(UploadStatus.FAILED) },
                                footerContent = failedFooter
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatTile(
                                title = stringResource(R.string.dashboard_stat_uploaded),
                                value = uiState.counters.uploadedCount.toString(),
                                subtitle = uploadedSizeText,
                                icon = Icons.Default.CloudDone,
                                iconTint = CallVaultTheme.statusColors.completed.color,
                                iconBackground = CallVaultTheme.statusColors.completed.containerColor,
                                modifier = Modifier.weight(1f),
                                onClick = { onNavigateToHistoryFiltered(UploadStatus.COMPLETED) }
                            )

                            StatTile(
                                title = stringResource(R.string.dashboard_stat_pending),
                                value = uiState.counters.pendingCount.toString(),
                                subtitle = pendingSubtitle,
                                icon = Icons.Default.HourglassTop,
                                iconTint = CallVaultTheme.statusColors.waiting.color,
                                iconBackground = CallVaultTheme.statusColors.waiting.containerColor,
                                modifier = Modifier.weight(1f),
                                onClick = { onNavigateToHistoryFiltered(UploadStatus.WAITING) }
                            )

                            StatTile(
                                title = stringResource(R.string.dashboard_stat_failed),
                                value = failedCount.toString(),
                                icon = Icons.Default.Error,
                                iconTint = CallVaultTheme.statusColors.failed.color,
                                iconBackground = CallVaultTheme.statusColors.failed.containerColor,
                                modifier = Modifier.weight(1f),
                                onClick = { onNavigateToHistoryFiltered(UploadStatus.FAILED) },
                                footerContent = failedFooter
                            )
                        }
                    }
                }

                // Recent Backups mini-list (latest 3 completed recordings)
                item(key = "recent_backups") {
                    RecentBackupsCard(
                        recentBackups = uiState.recentBackups,
                        maskFilenames = uiState.settings.maskFilenames,
                        currentTimeMillis = uiState.currentTimeMillis,
                        onViewAllClick = { onNavigateToHistoryFiltered(null) },
                        onItemClick = { onNavigateToHistoryFiltered(UploadStatus.COMPLETED) },
                        modifier = Modifier.testTag("dashboard_recent_backups_card")
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun RetryAllTilePill(
    isRetrying: Boolean,
    expandedWidth: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val failedColors = CallVaultTheme.statusColors.failed
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .then(if (expandedWidth) Modifier.fillMaxWidth() else Modifier)
            .defaultMinSize(minHeight = if (expandedWidth) CallVaultTheme.spacing.minTouchTarget else 30.dp)
            .clip(CircleShape)
            .background(failedColors.containerColor)
            .border(1.dp, failedColors.color.copy(alpha = 0.45f), CircleShape)
            .clickable(enabled = !isRetrying, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .testTag("dashboard_retry_all_button")
    ) {
        Text(
            text = if (isRetrying) {
                stringResource(R.string.dashboard_stat_retrying)
            } else {
                stringResource(R.string.dashboard_stat_retry_all)
            },
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = failedColors.color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecentBackupsCard(
    recentBackups: List<HistoryItemModel>,
    maskFilenames: Boolean,
    currentTimeMillis: Long,
    onViewAllClick: () -> Unit,
    onItemClick: (HistoryItemModel) -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = CallVaultTheme.liquidGlass
    val completedColors = CallVaultTheme.statusColors.completed
    val stackBadge = LocalDensity.current.fontScale >= 1.5f

    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = CallVaultMotion.listItemSizeSpec)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.dashboard_recent_backups_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    contentAlignment = Alignment.CenterEnd,
                    modifier = Modifier
                        .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onViewAllClick)
                        .padding(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.dashboard_recent_backups_view_all),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
            }

            if (recentBackups.isEmpty()) {
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                Text(
                    text = stringResource(R.string.dashboard_recent_backups_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                recentBackups.take(3).forEachIndexed { index, item ->
                    key(item.recordingId) {
                        if (index > 0) {
                            HorizontalDivider(
                                color = glass.dividerColor,
                                modifier = Modifier.padding(vertical = CallVaultTheme.spacing.xs)
                            )
                        }
                        val displayName = if (maskFilenames) item.maskedFilename else item.originalFilename
                        val timestamp = item.uploadCompletedAt ?: item.detectedTimestamp
                        val timeStr = formatRecentBackupTime(timestamp, currentTimeMillis)
                        val sizeStr = HistoryViewModel.formatFileSize(item.fileSize)
                        val metaStr = stringResource(R.string.dashboard_recent_backup_meta, timeStr, sizeStr)

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onItemClick(item) }
                                .padding(vertical = 6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (glass.isDark) 0.55f else 0.75f))
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Audiotrack,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(CallVaultTheme.spacing.sm))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = metaStr,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (!stackBadge) {
                                    Spacer(modifier = Modifier.width(CallVaultTheme.spacing.xs))
                                    BackedUpBadge(
                                        textColor = completedColors.color,
                                        containerColor = completedColors.containerColor
                                    )
                                }
                            }
                            if (stackBadge) {
                                Spacer(modifier = Modifier.height(6.dp))
                                BackedUpBadge(
                                    textColor = completedColors.color,
                                    containerColor = completedColors.containerColor,
                                    modifier = Modifier.padding(start = 44.dp)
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
private fun BackedUpBadge(
    textColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(CircleShape)
            .background(containerColor)
            .border(1.dp, textColor.copy(alpha = 0.35f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Icon(
            imageVector = Icons.Default.Check,
            contentDescription = null,
            tint = textColor,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = stringResource(R.string.dashboard_recent_backups_badge),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = textColor,
            maxLines = 1
        )
    }
}

@Composable
private fun formatRecentBackupTime(timestamp: Long, currentTimeMillis: Long): String {
    val dateHeader = HistoryViewModel.formatDateHeader(timestamp, currentTimeMillis)
    return if (dateHeader == "Today") {
        HistoryViewModel.formatTimeOnly(timestamp)
    } else {
        dateHeader
    }
}

/**
 * 5-Step First-Run Setup Checklist Card reflecting real device & permission state.
 */
@Composable
fun FirstRunSetupChecklistCard(
    checklist: SetupChecklistState,
    hasSelectedFolderUri: Boolean,
    isCelebrating: Boolean,
    onConnectDrive: () -> Unit,
    onSelectFolder: () -> Unit,
    onAllowMedia: () -> Unit,
    onAllowNotifications: () -> Unit,
    onAllowBackground: () -> Unit,
    onEnableBackup: () -> Unit,
    modifier: Modifier = Modifier,
    isOemBackgroundConfirmed: Boolean = false
) {
    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = CallVaultMotion.listItemSizeSpec)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isCelebrating) stringResource(R.string.checklist_configured_title) else stringResource(R.string.checklist_ready_title),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (isCelebrating)
                            stringResource(R.string.checklist_configured_subtitle)
                        else
                            pluralStringResource(R.plurals.checklist_ready_subtitle, checklist.totalStepsCount, checklist.totalStepsCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            if (checklist.isComplete)
                                CallVaultTheme.statusColors.completed.containerColor
                            else
                                MaterialTheme.colorScheme.surfaceVariant
                        )
                ) {
                    Text(
                        text = stringResource(
                            R.string.dashboard_step_completed_count,
                            checklist.completedStepsCount,
                            checklist.totalStepsCount
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (checklist.isComplete)
                            CallVaultTheme.statusColors.completed.color
                        else
                            MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

            LinearProgressIndicator(
                progress = { checklist.completedStepsCount / checklist.totalStepsCount.toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant
            )

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.lg))

            // Step 1: Connect Google Drive
            ChecklistStepRow(
                stepNumber = "1",
                title = stringResource(R.string.checklist_step1_title),
                subtitle = if (checklist.isDriveConnected) stringResource(R.string.checklist_step1_done) else stringResource(R.string.checklist_step1_todo),
                isDone = checklist.isDriveConnected,
                onClick = onConnectDrive
            )

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))

            // Step 2: Choose recordings folder (selected & accessible)
            ChecklistStepRow(
                stepNumber = "2",
                title = stringResource(R.string.checklist_step2_title),
                subtitle = when {
                    checklist.isFolderSelected -> stringResource(R.string.checklist_step2_done)
                    hasSelectedFolderUri -> stringResource(R.string.checklist_step2_regrant)
                    else -> stringResource(R.string.checklist_step2_todo)
                },
                isDone = checklist.isFolderSelected,
                onClick = onSelectFolder
            )

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))

            // Step 3: Media permission granted
            ChecklistStepRow(
                stepNumber = "3",
                title = stringResource(R.string.checklist_step3_title),
                subtitle = if (checklist.isMediaPermissionGranted) stringResource(R.string.checklist_step3_done) else stringResource(R.string.checklist_step3_todo),
                isDone = checklist.isMediaPermissionGranted,
                onClick = onAllowMedia
            )

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))

            // Step 4: Allow notifications
            ChecklistStepRow(
                stepNumber = "4",
                title = stringResource(R.string.checklist_step4_title),
                subtitle = if (checklist.areNotificationsAllowed) stringResource(R.string.checklist_step4_done) else stringResource(R.string.checklist_step4_todo),
                isDone = checklist.areNotificationsAllowed,
                onClick = onAllowNotifications
            )

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))

            // Step 5: Allow background activity
            ChecklistStepRow(
                stepNumber = "5",
                title = stringResource(R.string.checklist_step5_title),
                subtitle = when {
                    checklist.isBackgroundActivityAllowed && isOemBackgroundConfirmed ->
                        stringResource(R.string.checklist_step5_oem_done)
                    checklist.isBackgroundActivityAllowed ->
                        stringResource(R.string.checklist_step5_done)
                    else ->
                        stringResource(R.string.checklist_step5_todo)
                },
                isDone = checklist.isBackgroundActivityAllowed,
                onClick = onAllowBackground
            )

            if (!isCelebrating) {
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.lg))
                PrimaryButton(
                    text = stringResource(R.string.checklist_enable_backup),
                    onClick = onEnableBackup,
                    enabled = checklist.canEnableBackup,
                    fullWidth = true
                )
                if (!checklist.canEnableBackup) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.checklist_enable_backup_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (isCelebrating) {
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.lg))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CallVaultTheme.statusColors.completed.containerColor)
                        .padding(CallVaultTheme.spacing.default)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = CallVaultTheme.statusColors.completed.color,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.checklist_active_banner),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = CallVaultTheme.statusColors.completed.color
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChecklistStepRow(
    stepNumber: String,
    title: String,
    subtitle: String,
    isDone: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val statusText = stringResource(
        if (isDone) R.string.dashboard_step_status_completed else R.string.dashboard_step_status_incomplete
    )
    val stepDesc = stringResource(R.string.dashboard_step_cd, title, statusText)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "$stepDesc. $subtitle"
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(
                    if (isDone)
                        CallVaultTheme.statusColors.completed.containerColor
                    else
                        MaterialTheme.colorScheme.surfaceVariant
                )
        ) {
            if (isDone) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = CallVaultTheme.statusColors.completed.color,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                Text(
                    text = stepNumber,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (isDone) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Hero Card: Backup status pill, circular progress ring, optional live upload progress bar,
 * and last successful backup timestamp.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HeroVaultStatusCard(
    counters: DashboardCounters,
    lastBackupRelativeTime: String,
    modifier: Modifier = Modifier,
    settings: AppSettings = AppSettings(),
    networkState: PipelineNetworkState = PipelineNetworkState.CONNECTED,
    activeUpload: ActiveUploadProgress? = null
) {
    val animatedProgress by animateFloatAsState(
        targetValue = counters.backupPercentage,
        animationSpec = tween(durationMillis = 800, easing = FastOutSlowInEasing),
        label = "hero_progress"
    )

    val glass = CallVaultTheme.liquidGlass
    val trackColor = glass.ringTrack
    val arcBrush = Brush.linearGradient(
        colors = listOf(glass.ringGradStart, glass.ringGradEnd)
    )
    val glowColor = glass.ringGradStart.copy(alpha = if (glass.isDark) 0.28f else 0.18f)

    val isPausedForWifi = settings.backupEnabled &&
        settings.wifiOnly &&
        networkState != PipelineNetworkState.CONNECTED
    val isOffline = settings.backupEnabled &&
        !settings.wifiOnly &&
        networkState == PipelineNetworkState.OFFLINE
    val isPausedState = !settings.backupEnabled || isPausedForWifi || isOffline

    val ringProgressDesc = stringResource(
        R.string.dashboard_hero_ring_cd,
        (counters.backupPercentage * 100).toInt()
    )
    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth()
        ) {
            // Compact real-time status pill replacing the duplicate Auto Backup switch card
            val pillBg = if (isPausedState) {
                CallVaultTheme.statusColors.waiting.containerColor
            } else {
                glass.glassWell
            }
            val pillBorder = if (isPausedState) {
                CallVaultTheme.statusColors.waiting.color.copy(alpha = 0.42f)
            } else {
                glass.dividerColor
            }
            val dotColor = when {
                !settings.backupEnabled -> CallVaultTheme.statusColors.failed.color
                isPausedForWifi || isOffline -> CallVaultTheme.statusColors.waiting.color
                else -> CallVaultTheme.statusColors.completed.color
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(pillBg)
                    .border(1.dp, pillBorder, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("dashboard_status_pill")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = if (settings.backupEnabled) {
                            stringResource(R.string.dashboard_status_auto_on)
                        } else {
                            stringResource(R.string.dashboard_status_auto_off)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (isPausedState && settings.backupEnabled) {
                            CallVaultTheme.statusColors.waiting.color
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }

                if (settings.backupEnabled) {
                    val netLabel = when {
                        isPausedForWifi -> stringResource(R.string.dashboard_status_paused_wifi)
                        isOffline -> stringResource(R.string.dashboard_status_offline)
                        settings.wifiOnly -> stringResource(R.string.dashboard_status_wifi_only)
                        else -> stringResource(R.string.dashboard_status_wifi_mobile)
                    }
                    val netIcon = when {
                        isOffline -> Icons.Default.WifiOff
                        settings.wifiOnly -> Icons.Default.Wifi
                        else -> Icons.Default.SignalCellularAlt
                    }
                    val netColor = if (isPausedForWifi || isOffline) {
                        CallVaultTheme.statusColors.waiting.color
                    } else {
                        MaterialTheme.colorScheme.primary
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "•",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Icon(
                            imageVector = netIcon,
                            contentDescription = null,
                            tint = netColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = netLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = netColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

            val fontScale = LocalDensity.current.fontScale
            val ringScale = if (fontScale > 1.25f) fontScale.coerceAtMost(2.0f) else 1f
            val ringSize = (160f * (1f + (ringScale - 1f) * 0.65f)).dp
            val innerDiscMinSize = (108f * (1f + (ringScale - 1f) * 0.65f)).dp

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(ringSize)
                    .semantics {
                        contentDescription = ringProgressDesc
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val stroke = 13.dp.toPx()
                    val radius = (size.minDimension - stroke) / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)

                    // Track circle
                    drawCircle(
                        color = trackColor,
                        radius = radius,
                        center = center,
                        style = Stroke(width = stroke)
                    )

                    // Soft ambient arc halo
                    drawArc(
                        color = glowColor,
                        startAngle = -90f,
                        sweepAngle = animatedProgress * 360f,
                        useCenter = false,
                        topLeft = Offset(center.x - radius, center.y - radius),
                        size = Size(radius * 2f, radius * 2f),
                        style = Stroke(width = stroke * 1.45f, cap = StrokeCap.Round)
                    )

                    // Luminous liquid gradient arc
                    drawArc(
                        brush = arcBrush,
                        startAngle = -90f,
                        sweepAngle = animatedProgress * 360f,
                        useCenter = false,
                        topLeft = Offset(center.x - radius, center.y - radius),
                        size = Size(radius * 2f, radius * 2f),
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                }

                // Inner frosted glass disc
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = innerDiscMinSize, minHeight = innerDiscMinSize)
                        .liquidGlassSurface(
                            shape = CircleShape,
                            shadowElevation = if (glass.isDark) 8.dp else 4.dp,
                            borderWidth = 1.dp,
                            customBrush = Brush.radialGradient(
                                colors = listOf(glass.glassWell, glass.glassWell.copy(alpha = 0.72f))
                            )
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        val centerTitle = when {
                            counters.isAllProtected -> stringResource(R.string.dashboard_hero_protected)
                            isPausedState && counters.failedCount == 0 && counters.pendingCount > 0 ->
                                pluralStringResource(R.plurals.dashboard_hero_paused, counters.pendingCount, counters.pendingCount)
                            else -> {
                                val waitingTotal = counters.pendingCount + counters.failedCount
                                pluralStringResource(R.plurals.dashboard_hero_waiting, waitingTotal, waitingTotal)
                            }
                        }

                        Text(
                            text = centerTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        val percentageText = "${(counters.backupPercentage * 100).toInt()}%"
                        Text(
                            text = percentageText,
                            style = MaterialTheme.typography.headlineMedium.withTabularFigures(),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            var displayedActiveUpload by remember { mutableStateOf(activeUpload) }
            if (activeUpload != null) {
                displayedActiveUpload = activeUpload
            }
            AnimatedVisibility(
                visible = activeUpload != null,
                enter = expandVertically(
                    animationSpec = tween(
                        durationMillis = CallVaultMotion.DURATION_FAST,
                        easing = CallVaultMotion.EmphasizedDecelerate
                    )
                ) + fadeIn(animationSpec = tween(durationMillis = CallVaultMotion.DURATION_FAST)),
                exit = shrinkVertically(
                    animationSpec = tween(
                        durationMillis = CallVaultMotion.DURATION_FAST,
                        easing = CallVaultMotion.EmphasizedAccelerate
                    )
                ) + fadeOut(animationSpec = tween(durationMillis = CallVaultMotion.DURATION_FAST))
            ) {
                val uploadItem = displayedActiveUpload ?: return@AnimatedVisibility
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))
                    val uploadDisplayName = if (settings.maskFilenames) {
                        uploadItem.maskedFilename
                    } else {
                        uploadItem.originalFilename
                    }
                    val fraction = uploadItem.progressFraction
                    val percent = uploadItem.progressPercent

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(glass.glassWell)
                            .border(1.dp, glass.dividerColor, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("dashboard_live_upload_card")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.dashboard_uploading_file, uploadDisplayName),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (percent != null) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.dashboard_uploading_percent, percent),
                                    style = MaterialTheme.typography.labelMedium.withTabularFigures(),
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = glass.ringTrack
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = glass.ringTrack
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.CloudQueue,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.dashboard_last_backup, lastBackupRelativeTime),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun formatLocalizedLastBackupTime(
    lastCompletedTimestamp: Long?,
    currentTimeMillis: Long
): String {
    val ts = lastCompletedTimestamp ?: return stringResource(R.string.dashboard_last_backup_never)
    val diffMs = currentTimeMillis - ts
    if (diffMs < 0) return stringResource(R.string.dashboard_last_backup_just_now)

    val minutes = TimeUnit.MILLISECONDS.toMinutes(diffMs)
    val hours = TimeUnit.MILLISECONDS.toHours(diffMs)
    val days = TimeUnit.MILLISECONDS.toDays(diffMs)

    return when {
        minutes < 1 -> stringResource(R.string.dashboard_last_backup_just_now)
        minutes == 1L -> stringResource(R.string.dashboard_last_backup_one_min)
        minutes < 60 -> stringResource(R.string.dashboard_last_backup_mins, minutes)
        hours == 1L -> stringResource(R.string.dashboard_last_backup_one_hour)
        hours < 24 -> pluralStringResource(R.plurals.dashboard_last_backup_hours, hours.toInt(), hours)
        days == 1L -> stringResource(R.string.dashboard_last_backup_yesterday)
        else -> pluralStringResource(
            R.plurals.dashboard_last_backup_days,
            days.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            days
        )
    }
}

@Composable
private fun DashboardPreviewContent() {
    val snackbarHostState = remember { SnackbarHostState() }
    val now = 1_120_000L
    val uiState = DashboardUiState(
        counters = DashboardCounters(
            totalRecordings = 25,
            uploadedCount = 20,
            pendingCount = 3,
            failedCount = 2,
            uploadedTotalBytes = 50_541_363L,
            lastSuccessfulBackupTimestamp = 1_000_000L
        ),
        activeUpload = ActiveUploadProgress(
            recordingId = 26L,
            uploadId = "up_26",
            originalFilename = "Call_20261127_1435.m4a",
            maskedFilename = "Recording_26.m4a",
            fileSize = 4_000_000L,
            bytesUploaded = 2_600_000L
        ),
        recentBackups = listOf(
            HistoryItemModel(
                recordingId = 25L,
                uploadId = "up_25",
                originalFilename = "Call_20261127_1423.m4a",
                maskedFilename = "Recording_25.m4a",
                localUri = "content://audio/25",
                fileSize = 1_887_436L,
                fileFormat = "m4a",
                detectedTimestamp = now - 600_000L,
                uploadStatus = UploadStatus.COMPLETED,
                uploadCompletedAt = now - 540_000L,
                googleDriveFileId = "drv_25",
                retryCount = 0,
                errorMessage = null
            ),
            HistoryItemModel(
                recordingId = 24L,
                uploadId = "up_24",
                originalFilename = "Call_20261127_1350.m4a",
                maskedFilename = "Recording_24.m4a",
                localUri = "content://audio/24",
                fileSize = 2_516_582L,
                fileFormat = "m4a",
                detectedTimestamp = now - 2_400_000L,
                uploadStatus = UploadStatus.COMPLETED,
                uploadCompletedAt = now - 2_300_000L,
                googleDriveFileId = "drv_24",
                retryCount = 0,
                errorMessage = null
            )
        ),
        settings = AppSettings(
            googleAccountEmail = "backup.user@gmail.com",
            selectedFolderUri = "Recordings/Call",
            selectedFolderDisplayName = "Recordings / Call",
            backupEnabled = true,
            wifiOnly = true,
            maskFilenames = false,
            isFirstRunSetupCompleted = true
        ),
        folderAccessState = AccessState.OK,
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
    DashboardContent(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onRefreshClick = {},
        onAttentionAction = {},
        onDismissAttention = {},
        onNavigateToHistoryFiltered = {}
    )
}

@Preview(
    name = "Dashboard - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun DashboardLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        DashboardPreviewContent()
    }
}

@Preview(
    name = "Dashboard - Light 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun DashboardLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        DashboardPreviewContent()
    }
}

@Preview(
    name = "Dashboard - Dark 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun DashboardDark1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        DashboardPreviewContent()
    }
}

@Preview(
    name = "Dashboard - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun DashboardDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        DashboardPreviewContent()
    }
}

@Composable
private fun DashboardProtectedStatePreviewContent(
    backupEnabled: Boolean,
    wifiOnly: Boolean
) {
    DashboardContent(
        uiState = DashboardUiState(
            counters = DashboardCounters(
                totalRecordings = 10,
                uploadedCount = 10,
                uploadedTotalBytes = 24_500_000L
            ),
            settings = AppSettings(
                googleAccountEmail = "backup.user@gmail.com",
                selectedFolderUri = "Recordings/Call",
                selectedFolderDisplayName = "Recordings / Call",
                backupEnabled = backupEnabled,
                wifiOnly = wifiOnly,
                isFirstRunSetupCompleted = true
            ),
            folderAccessState = AccessState.OK,
            authState = AuthState.CONNECTED,
            setupChecklist = SetupChecklistState(
                isDriveConnected = true,
                isFolderSelected = true,
                isMediaPermissionGranted = true,
                areNotificationsAllowed = true,
                isBackgroundActivityAllowed = true
            ),
            showFirstRunChecklist = false,
            currentTimeMillis = 1_120_000L
        ),
        snackbarHostState = remember { SnackbarHostState() },
        onRefreshClick = {},
        onAttentionAction = {},
        onDismissAttention = {},
        onNavigateToHistoryFiltered = {}
    )
}

@Preview(
    name = "Dashboard Auto Backup Off - Light",
    widthDp = 360,
    heightDp = 640,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun DashboardBackupOffLightPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        DashboardProtectedStatePreviewContent(backupEnabled = false, wifiOnly = true)
    }
}

@Preview(
    name = "Dashboard Protected - Dark",
    widthDp = 360,
    heightDp = 640,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun DashboardProtectedDarkPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        DashboardProtectedStatePreviewContent(backupEnabled = true, wifiOnly = false)
    }
}
