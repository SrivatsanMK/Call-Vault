package com.callvault.app.ui.screens.troubleshooting

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.callvault.app.BuildConfig
import com.callvault.app.R
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.DailyWorkerRunCounts
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.CvTopBar
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.SectionHeader
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import com.callvault.app.util.BatterySettingsNavigator

data class OemBatteryGuide(
    val brandName: String,
    val matchesDevice: Boolean,
    val steps: String,
    val tag: String
)

@Composable
fun TroubleshootingScreen(
    onNavigateBack: () -> Unit,
    onNavigateToSelectFolder: () -> Unit,
    onNavigateToConnectDrive: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToCompatibilityReport: () -> Unit = {},
    onNavigateToPipelineDiagnostics: () -> Unit = {},
    viewModel: TroubleshootingViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val debugUploadState by viewModel.debugUploadState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? Activity
    var hasPromptedMedia by rememberSaveable { mutableStateOf(false) }
    var hasPromptedNotif by rememberSaveable { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPowerState()
    }

    // MediaStore permission launcher
    val mediaPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val mediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasPromptedMedia = true
        viewModel.recheck()
        if (!isGranted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, mediaPerm)
        ) {
            BatterySettingsNavigator.openAppDetailsSettings(context)
        }
    }

    // Notification permission launcher
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasPromptedNotif = true
        viewModel.recheck()
        if (!isGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
        ) {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            context.startActivity(intent)
        }
    }

    val appName = stringResource(R.string.app_name)
    val onePlusSteps = stringResource(R.string.oem_guide_oneplus_steps, appName)
    val xiaomiSteps = stringResource(R.string.oem_guide_xiaomi_steps, appName)
    val samsungSteps = stringResource(R.string.oem_guide_samsung_steps, appName)
    val vivoOppoSteps = stringResource(R.string.oem_guide_vivo_oppo_steps, appName)
    val stockSteps = stringResource(R.string.oem_guide_stock_steps, appName)
    val manufacturer = Build.MANUFACTURER.lowercase()
    val oemGuides = remember(onePlusSteps, xiaomiSteps, samsungSteps, vivoOppoSteps, stockSteps, manufacturer) {
        listOf(
            OemBatteryGuide(
                brandName = "OnePlus (OxygenOS)",
                matchesDevice = manufacturer.contains("oneplus"),
                steps = onePlusSteps,
                tag = "OxygenOS / ColorOS"
            ),
            OemBatteryGuide(
                brandName = "Xiaomi / Redmi / POCO (HyperOS / MIUI)",
                matchesDevice = manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco"),
                steps = xiaomiSteps,
                tag = "HyperOS / MIUI"
            ),
            OemBatteryGuide(
                brandName = "Samsung (One UI)",
                matchesDevice = manufacturer.contains("samsung"),
                steps = samsungSteps,
                tag = "Samsung One UI"
            ),
            OemBatteryGuide(
                brandName = "Vivo / Oppo / Realme (ColorOS / Funtouch)",
                matchesDevice = manufacturer.contains("vivo") || manufacturer.contains("oppo") || manufacturer.contains("realme"),
                steps = vivoOppoSteps,
                tag = "ColorOS / Funtouch OS"
            ),
            OemBatteryGuide(
                brandName = "Google Pixel / Motorola / Stock Android",
                matchesDevice = manufacturer.contains("google") || manufacturer.contains("motorola") || manufacturer.contains("moto"),
                steps = stockSteps,
                tag = "Stock Android"
            )
        ).sortedByDescending { it.matchesDevice }
    }

    val openNotificationSettings: () -> Unit = {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        context.startActivity(intent)
    }

    val runFixAction: (FixActionType?) -> Unit = { actionType ->
        when (actionType) {
            FixActionType.REQUEST_MEDIA_PERMISSION -> {
                val shouldShowRationale = activity != null &&
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, mediaPerm)
                if (hasPromptedMedia && !shouldShowRationale) {
                    BatterySettingsNavigator.openAppDetailsSettings(context)
                } else {
                    mediaLauncher.launch(mediaPerm)
                }
            }
            FixActionType.PICK_SAF_FOLDER -> onNavigateToSelectFolder()
            FixActionType.RECONNECT_DRIVE -> onNavigateToConnectDrive()
            FixActionType.REQUEST_NOTIFICATION_PERMISSION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val shouldShowRationale = activity != null &&
                        ActivityCompat.shouldShowRequestPermissionRationale(
                            activity,
                            Manifest.permission.POST_NOTIFICATIONS
                        )
                    if (hasPromptedNotif && !shouldShowRationale) {
                        openNotificationSettings()
                    } else {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                } else {
                    openNotificationSettings()
                }
            }
            FixActionType.OPEN_BATTERY_SETTINGS -> BatterySettingsNavigator.openBatteryOptimizationSettings(context)
            FixActionType.OPEN_APP_SETTINGS -> BatterySettingsNavigator.openAppDetailsSettings(context)
            FixActionType.OPEN_ACCOUNT_SETTINGS -> {
                try {
                    context.startActivity(Intent(Settings.ACTION_ADD_ACCOUNT))
                } catch (_: Exception) {
                    try {
                        context.startActivity(Intent(Settings.ACTION_SYNC_SETTINGS))
                    } catch (_: Exception) {
                        context.startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                }
            }
            FixActionType.VIEW_COMPATIBILITY_REPORT -> onNavigateToCompatibilityReport()
            FixActionType.CONFIRM_OEM_BATTERY -> viewModel.confirmOemBatteryEnabled()
            FixActionType.MARK_FORCE_STOP_RESOLVED ->
                viewModel.markForceStopResolved(uiState.backgroundHealthAlert?.resolveForceStopExitTimestamp)
            null -> Unit
        }
    }

    TroubleshootingContent(
        uiState = uiState,
        debugUploadState = debugUploadState,
        oemGuides = oemGuides,
        onNavigateBack = onNavigateBack,
        onRecheck = { viewModel.recheck() },
        onFixAction = runFixAction,
        onNavigateToCompatibilityReport = onNavigateToCompatibilityReport,
        onNavigateToPipelineDiagnostics = onNavigateToPipelineDiagnostics,
        onTestSignInNow = { viewModel.testSignInNow() },
        onTriggerDebugTestUpload = { viewModel.triggerDebugTestUpload() },
        onConfirmOemBattery = { viewModel.confirmOemBatteryEnabled() },
        onMarkForceStopResolved = {
            viewModel.markForceStopResolved(uiState.backgroundHealthAlert?.resolveForceStopExitTimestamp)
        },
        modifier = modifier
    )
}

@Composable
fun TroubleshootingContent(
    uiState: TroubleshootingUiState,
    debugUploadState: DebugUploadState,
    oemGuides: List<OemBatteryGuide>,
    onNavigateBack: () -> Unit,
    onRecheck: () -> Unit,
    onFixAction: (FixActionType?) -> Unit,
    onNavigateToCompatibilityReport: () -> Unit,
    onTestSignInNow: () -> Unit,
    onTriggerDebugTestUpload: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToPipelineDiagnostics: () -> Unit = {},
    onConfirmOemBattery: () -> Unit = { onFixAction(FixActionType.CONFIRM_OEM_BATTERY) },
    onMarkForceStopResolved: () -> Unit = { onFixAction(FixActionType.MARK_FORCE_STOP_RESOLVED) }
) {
    val backdropHaze = LocalBackdropHazeState.current
    Box(modifier = modifier.fillMaxSize()) {
        if (backdropHaze == null) {
            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        }
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                CvTopBar(
                    title = stringResource(R.string.troubleshooting_title),
                    onNavigateBack = onNavigateBack
                )
            },
            modifier = Modifier.fillMaxSize()
        ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            contentPadding = PaddingValues(
                start = CallVaultTheme.spacing.default,
                end = CallVaultTheme.spacing.default,
                top = CallVaultTheme.spacing.xs,
                bottom = CallVaultTheme.spacing.xxl
            ),
            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)
        ) {
            if (BuildConfig.DEBUG) {
                item {
                    CvCard(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs)) {
                            Text(
                                text = stringResource(R.string.diagnostics_card_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.diagnostics_card_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                            PrimaryButton(
                                text = stringResource(R.string.diagnostics_card_action),
                                onClick = onNavigateToPipelineDiagnostics,
                                fullWidth = true
                            )
                        }
                    }
                }
            }

            item {
                WhyRecordingsNotShowingGuide()
            }

            uiState.backgroundHealthAlert?.let { alert ->
                item {
                    BackgroundHealthAlertCard(
                        alert = alert,
                        onOpenBattery = { onFixAction(FixActionType.OPEN_BATTERY_SETTINGS) },
                        onOpenAppSettings = { onFixAction(FixActionType.OPEN_APP_SETTINGS) },
                        onConfirmOemBattery = onConfirmOemBattery,
                        onMarkForceStopResolved = onMarkForceStopResolved
                    )
                }
            }

            item {
                SectionHeader(
                    title = stringResource(R.string.troubleshooting_checklist_title),
                    actionLabel = if (uiState.isChecking) stringResource(R.string.troubleshooting_checking) else stringResource(R.string.troubleshooting_recheck),
                    onActionClick = onRecheck
                )
            }

            // Compatibility Checklist Items
            items(uiState.checks, key = { it.id }) { checkItem ->
                CompatibilityCheckCard(
                    item = checkItem,
                    onFix = { onFixAction(checkItem.fixType) },
                    onSecondaryFix = { onFixAction(checkItem.secondaryFixType) }
                )
            }

            item {
                if (uiState.isChecking) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.troubleshooting_evaluating),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    PrimaryButton(
                        text = stringResource(R.string.troubleshooting_run_diagnostics),
                        onClick = onRecheck,
                        icon = Icons.Default.Refresh,
                        fullWidth = true
                    )
                }
            }

            if (BuildConfig.DEBUG) {
                item {
                    SecondaryButton(
                        text = stringResource(R.string.troubleshooting_view_report),
                        onClick = onNavigateToCompatibilityReport,
                        icon = Icons.Default.Info,
                        fullWidth = true
                    )
                }

                item {
                    GoogleSignInStatusCard(
                        status = uiState.signInStatus,
                        onTestSignInNow = onTestSignInNow
                    )
                }

                item {
                    BackgroundActivityCard(summary = uiState.backgroundActivity)
                }
            }

            if (BuildConfig.DEBUG) {
                item {
                    SectionHeader(title = stringResource(R.string.troubleshooting_debug_tools))
                }

                item {
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.troubleshooting_debug_trigger_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = uiState.lastContentTriggerText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                item {
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
                            Text(
                                text = stringResource(R.string.troubleshooting_debug_upload_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(
                                    R.string.troubleshooting_debug_upload_desc,
                                    DriveRepository.DRIVE_FOLDER_NAME
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            SecondaryButton(
                                text = if (debugUploadState is DebugUploadState.Uploading)
                                    stringResource(R.string.troubleshooting_debug_uploading)
                                else
                                    stringResource(R.string.troubleshooting_debug_upload_button),
                                onClick = onTriggerDebugTestUpload,
                                enabled = debugUploadState !is DebugUploadState.Uploading,
                                icon = Icons.Default.CloudUpload,
                                fullWidth = true
                            )
                            when (val uploadStatus = debugUploadState) {
                                is DebugUploadState.Uploading -> Unit
                                is DebugUploadState.Success -> {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(CallVaultTheme.statusColors.completed.containerColor)
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            tint = CallVaultTheme.statusColors.completed.color,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = uploadStatus.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = CallVaultTheme.statusColors.completed.color
                                        )
                                    }
                                }
                                is DebugUploadState.Error -> {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(CallVaultTheme.statusColors.failed.containerColor)
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Warning,
                                            contentDescription = null,
                                            tint = CallVaultTheme.statusColors.failed.color,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = uploadStatus.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = CallVaultTheme.statusColors.failed.color
                                        )
                                    }
                                }
                                DebugUploadState.Idle -> Unit
                            }
                        }
                    }
                }
            }

            item {
                SectionHeader(title = stringResource(R.string.troubleshooting_oem_header))
            }

            item {
                Text(
                    text = stringResource(R.string.troubleshooting_oem_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            item {
                val appName = stringResource(R.string.app_name)
                CvCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.troubleshooting_force_stop_note, appName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // OEM Battery Killers Instruction Cards (Matching manufacturer appears first)
            items(oemGuides, key = { it.brandName }) { guide ->
                OemBatteryInstructionCard(guide = guide)
            }
        }
        }
    }
}

/**
 * Expandable troubleshooting guide addressing "Why isn't my phone's recording showing up?"
 */
@Composable
fun WhyRecordingsNotShowingGuide(
    modifier: Modifier = Modifier
) {
    var isExpanded by remember { mutableStateOf(false) }

    CvCard(
        onClick = { isExpanded = !isExpanded },
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.troubleshooting_guide_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (isExpanded) stringResource(R.string.troubleshooting_guide_collapse) else stringResource(R.string.troubleshooting_guide_expand),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(
                        if (isExpanded) R.string.action_collapse else R.string.action_expand
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val appName = stringResource(R.string.app_name)

                    GuideItem(
                        title = stringResource(R.string.troubleshooting_guide_q1_title),
                        explanation = stringResource(R.string.troubleshooting_faq1_desc, appName)
                    )

                    GuideItem(
                        title = stringResource(R.string.troubleshooting_guide_q2_title),
                        explanation = stringResource(R.string.troubleshooting_faq2_desc, appName)
                    )

                    GuideItem(
                        title = stringResource(R.string.troubleshooting_guide_q3_title),
                        explanation = stringResource(R.string.troubleshooting_faq3_desc, appName)
                    )

                    GuideItem(
                        title = stringResource(R.string.troubleshooting_guide_q4_title),
                        explanation = stringResource(R.string.troubleshooting_faq4_desc, appName)
                    )

                    GuideItem(
                        title = stringResource(R.string.troubleshooting_guide_q5_title),
                        explanation = stringResource(R.string.troubleshooting_guide_q5_desc)
                    )
                }
            }
        }
    }
}

@Composable
private fun GuideItem(
    title: String,
    explanation: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = explanation,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun BackgroundHealthAlertCard(
    alert: BackgroundHealthAlertUi,
    onOpenBattery: () -> Unit,
    onOpenAppSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onConfirmOemBattery: () -> Unit = {},
    onMarkForceStopResolved: () -> Unit = {}
) {
    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.BatteryAlert,
                    contentDescription = null,
                    tint = CallVaultTheme.statusColors.waiting.color,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = alert.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = alert.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            Text(
                text = "${alert.deviceStepsTitle}:\n${alert.deviceSteps}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = alert.forceStopExplanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (alert.showBatteryFix) {
                    PrimaryButton(
                        text = stringResource(R.string.troubleshooting_fix_set_unrestricted),
                        onClick = onOpenBattery,
                        fullWidth = false
                    )
                }
                if (alert.showConfirmOemFix) {
                    SecondaryButton(
                        text = stringResource(R.string.troubleshooting_fix_confirm_oem),
                        onClick = onConfirmOemBattery,
                        fullWidth = false
                    )
                }
                if (alert.showAppInfoFix) {
                    SecondaryButton(
                        text = stringResource(R.string.troubleshooting_action_app_info),
                        onClick = onOpenAppSettings,
                        fullWidth = false
                    )
                }
                if (alert.resolveForceStopExitTimestamp != null) {
                    TextButton(
                        onClick = onMarkForceStopResolved,
                        modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                    ) {
                        Text(stringResource(R.string.troubleshooting_action_mark_resolved))
                    }
                }
            }
        }
    }
}

@Composable
fun OemBatteryInstructionCard(
    guide: OemBatteryGuide,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val badgeText = stringResource(R.string.troubleshooting_detected_device)
    val badgeStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val maxWidthPx = constraints.maxWidth
                val badgeWidthPx = if (guide.matchesDevice) {
                    textMeasurer.measure(badgeText, style = badgeStyle, maxLines = 1).size.width +
                        with(density) { 12.dp.roundToPx() }
                } else {
                    0
                }
                val leadingIconAndGapPx = with(density) { 38.dp.roundToPx() }
                val minTitleWidthPx = with(density) { 140.dp.roundToPx() }
                val stackBadge = guide.matchesDevice && (
                    density.fontScale >= 1.5f ||
                        maxWidthPx - leadingIconAndGapPx - badgeWidthPx < minTitleWidthPx
                    )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (guide.matchesDevice) Icons.Default.PhoneAndroid else Icons.Default.BatteryAlert,
                                contentDescription = null,
                                tint = if (guide.matchesDevice) MaterialTheme.colorScheme.primary else CallVaultTheme.statusColors.waiting.color,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = guide.brandName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (guide.matchesDevice && !stackBadge) {
                            Text(
                                text = badgeText,
                                style = badgeStyle,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (guide.matchesDevice && stackBadge) {
                        Text(
                            text = badgeText,
                            style = badgeStyle,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.primary)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Text(
                text = guide.steps,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

/**
 * Responsive card header that places the status pill beside [title] only when [title] retains
 * comfortable readable width (>= 140dp); otherwise stacks the pill cleanly below [title] so
 * long device/status pills never crush the title into 1-character vertical lines.
 */
@Composable
private fun CheckCardHeader(
    title: String,
    badgeText: String,
    badgeTextColor: Color,
    badgeContainerColor: Color,
    modifier: Modifier = Modifier,
    titleStyle: TextStyle = MaterialTheme.typography.titleMedium,
    badgeShape: Shape = CircleShape
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val badgeStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val maxWidthPx = constraints.maxWidth
        val badgeHorizontalPaddingPx = with(density) { 16.dp.roundToPx() }
        val gapPx = with(density) { 8.dp.roundToPx() }
        val minTitleWidthPx = with(density) { 140.dp.roundToPx() }
        val badgeMeasuredWidthPx = textMeasurer.measure(
            text = badgeText,
            style = badgeStyle,
            maxLines = 1
        ).size.width + badgeHorizontalPaddingPx

        val stackBadge = density.fontScale >= 1.5f ||
            badgeText.length > 18 ||
            maxWidthPx - badgeMeasuredWidthPx - gapPx < minTitleWidthPx

        if (stackBadge) {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = title,
                    style = titleStyle,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = badgeText,
                    style = badgeStyle,
                    color = badgeTextColor,
                    modifier = Modifier
                        .clip(badgeShape)
                        .background(badgeContainerColor)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = title,
                    style = titleStyle,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )

                Text(
                    text = badgeText,
                    style = badgeStyle,
                    color = badgeTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(badgeShape)
                        .background(badgeContainerColor)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
fun CompatibilityCheckCard(
    item: CompatibilityCheckItem,
    onFix: () -> Unit,
    modifier: Modifier = Modifier,
    onSecondaryFix: () -> Unit = {}
) {
    val (statusColor, containerColor, icon) = when (item.status) {
        CheckStatus.GREEN -> Triple(
            CallVaultTheme.statusColors.completed.color,
            CallVaultTheme.statusColors.completed.containerColor,
            Icons.Default.Check
        )
        CheckStatus.AMBER -> Triple(
            CallVaultTheme.statusColors.waiting.color,
            CallVaultTheme.statusColors.waiting.containerColor,
            Icons.Default.Warning
        )
        CheckStatus.RED -> Triple(
            CallVaultTheme.statusColors.failed.color,
            CallVaultTheme.statusColors.failed.containerColor,
            Icons.Default.Close
        )
    }

    CvCard(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(containerColor)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(20.dp)
                )
            }

            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))

            Column(modifier = Modifier.weight(1f)) {
                CheckCardHeader(
                    title = item.title,
                    badgeText = item.value,
                    badgeTextColor = statusColor,
                    badgeContainerColor = containerColor
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (item.fixActionLabel != null || item.secondaryFixActionLabel != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.End,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (item.secondaryFixActionLabel != null) {
                            TextButton(
                                onClick = onSecondaryFix,
                                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                            ) {
                                Text(
                                    text = item.secondaryFixActionLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (item.fixActionLabel != null) {
                            TextButton(
                                onClick = onFix,
                                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Build,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = item.fixActionLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GoogleSignInStatusCard(
    status: GoogleSignInDiagnosticsUi,
    onTestSignInNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stackFields = LocalDensity.current.fontScale >= 1.5f
    val (badgeColor, badgeContainer) = when (status.authState) {
        AuthState.CONNECTED -> CallVaultTheme.statusColors.completed.color to CallVaultTheme.statusColors.completed.containerColor
        AuthState.EXPIRED -> CallVaultTheme.statusColors.failed.color to CallVaultTheme.statusColors.failed.containerColor
        AuthState.DISCONNECTED -> CallVaultTheme.statusColors.waiting.color to CallVaultTheme.statusColors.waiting.containerColor
    }

    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)) {
            CheckCardHeader(
                title = stringResource(R.string.troubleshooting_sign_in_status_title),
                badgeText = status.authState.name,
                badgeTextColor = badgeColor,
                badgeContainerColor = badgeContainer
            )

            if (stackFields) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.troubleshooting_last_token_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = status.lastSuccessfulTokenText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.troubleshooting_last_failure_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = status.lastFailureCategoryText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.troubleshooting_last_token_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = status.lastSuccessfulTokenText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.troubleshooting_last_failure_label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = status.lastFailureCategoryText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }

            SecondaryButton(
                text = if (status.isTesting) {
                    stringResource(R.string.troubleshooting_testing_sign_in)
                } else {
                    stringResource(R.string.troubleshooting_test_sign_in_button)
                },
                onClick = onTestSignInNow,
                enabled = !status.isTesting,
                icon = Icons.Default.Refresh,
                fullWidth = true
            )

            status.testResultMessage?.let { resultMsg ->
                val isOk = status.testResultSuccess == true
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isOk) CallVaultTheme.statusColors.completed.containerColor
                            else CallVaultTheme.statusColors.failed.containerColor
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = if (isOk) Icons.Default.CheckCircle else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (isOk) CallVaultTheme.statusColors.completed.color else CallVaultTheme.statusColors.failed.color,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = resultMsg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isOk) CallVaultTheme.statusColors.completed.color else CallVaultTheme.statusColors.failed.color
                    )
                }
            }
        }
    }
}

@Composable
private fun BackgroundActivityCard(
    summary: BackgroundActivitySummary,
    modifier: Modifier = Modifier
) {
    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs)) {
            Text(
                text = stringResource(R.string.troubleshooting_background_activity_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.troubleshooting_background_activity_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider(
                modifier = Modifier.padding(vertical = CallVaultTheme.spacing.xs),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            BackgroundActivityMetricRow(
                label = stringResource(R.string.troubleshooting_bg_content_trigger),
                count = summary.totalContentTrigger
            )
            BackgroundActivityMetricRow(
                label = stringResource(R.string.troubleshooting_bg_skipped_unrelated),
                count = summary.totalContentTriggerSkippedUnrelated
            )
            BackgroundActivityMetricRow(
                label = stringResource(R.string.troubleshooting_bg_reconciliation),
                count = summary.totalReconciliation
            )
            BackgroundActivityMetricRow(
                label = stringResource(R.string.troubleshooting_bg_stability_check),
                count = summary.totalStabilityCheck
            )
            BackgroundActivityMetricRow(
                label = stringResource(R.string.troubleshooting_bg_upload),
                count = summary.totalUpload
            )

            if (summary.days.isEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.troubleshooting_bg_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = CallVaultTheme.spacing.xs),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                Text(
                    text = stringResource(R.string.troubleshooting_bg_daily_header),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                summary.days.forEach { day ->
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = day.date,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(
                                R.string.troubleshooting_bg_day_full,
                                day.contentTrigger,
                                day.contentTriggerSkippedUnrelated,
                                day.reconciliation,
                                day.stabilityCheck,
                                day.upload
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackgroundActivityMetricRow(
    label: String,
    count: Int
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun TroubleshootingPreviewContent(themePreference: ThemePreference) {
    CallVaultTheme(themePreference = themePreference) {
        TroubleshootingContent(
            uiState = TroubleshootingUiState(
                checks = listOf(
                    CompatibilityCheckItem(
                        id = "google_sign_in_check",
                        title = "Google sign-in",
                        value = "Ready",
                        status = CheckStatus.GREEN,
                        description = "Client ID: Valid • Android account: Found • Drive: Connected"
                    ),
                    CompatibilityCheckItem(
                        id = "battery_check",
                        title = "Battery Optimization",
                        value = "Optimized (Restricted)",
                        status = CheckStatus.AMBER,
                        description = "Aggressive background killers may delay sync.",
                        fixActionLabel = "Set Unrestricted",
                        fixType = FixActionType.OPEN_BATTERY_SETTINGS
                    )
                ),
                isChecking = false,
                signInStatus = GoogleSignInDiagnosticsUi(
                    authState = AuthState.CONNECTED,
                    lastSuccessfulTokenText = "2026-11-26 14:20:00",
                    lastFailureCategoryText = "None"
                ),
                backgroundActivity = BackgroundActivitySummary(
                    totalContentTrigger = 5,
                    totalContentTriggerSkippedUnrelated = 2,
                    totalReconciliation = 3,
                    totalStabilityCheck = 5,
                    totalUpload = 5,
                    days = listOf(
                        DailyWorkerRunCounts(
                            date = "2026-11-26",
                            contentTrigger = 3,
                            contentTriggerSkippedUnrelated = 1,
                            reconciliation = 1,
                            stabilityCheck = 3,
                            upload = 3
                        )
                    )
                )
            ),
            debugUploadState = DebugUploadState.Idle,
            oemGuides = listOf(
                OemBatteryGuide(
                    brandName = "Google Pixel / Motorola / Stock Android",
                    matchesDevice = true,
                    steps = "1. Open Battery settings\n2. Choose Unrestricted.",
                    tag = "Stock Android"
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

@Preview(
    name = "Troubleshooting - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun TroubleshootingLight1xPreview() {
    TroubleshootingPreviewContent(ThemePreference.LIGHT)
}

@Preview(
    name = "Troubleshooting - Light 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun TroubleshootingLight2xPreview() {
    TroubleshootingPreviewContent(ThemePreference.LIGHT)
}

@Preview(
    name = "Troubleshooting - Dark 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun TroubleshootingDark1xPreview() {
    TroubleshootingPreviewContent(ThemePreference.DARK)
}

@Preview(
    name = "Troubleshooting - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun TroubleshootingDark2xPreview() {
    TroubleshootingPreviewContent(ThemePreference.DARK)
}
