package com.callvault.app.ui.screens.troubleshooting

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.callvault.app.R
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.diagnostics.BackgroundPowerStatus
import com.callvault.app.domain.diagnostics.DiagnosticNextAction
import com.callvault.app.domain.diagnostics.ForceStopAssessment
import com.callvault.app.domain.diagnostics.ForceStopStatus
import com.callvault.app.domain.diagnostics.PipelineDiagnosticReportFormatter
import com.callvault.app.domain.diagnostics.PipelineHealthSummary
import com.callvault.app.domain.diagnostics.RecordingDiagnosticItem
import com.callvault.app.domain.diagnostics.RecordingDiagnosticReason
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.source.AccessState
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.CvTopBar
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.LiquidGlassIconButton
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.SectionHeader
import com.callvault.app.ui.components.StatusChip
import com.callvault.app.ui.screens.history.HistoryViewModel
import com.callvault.app.ui.screens.history.localizedLabel
import com.callvault.app.ui.screens.history.resolveHistoryStatusPresentation
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import com.callvault.app.ui.theme.cvFilterChipBorder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PipelineDiagnosticsScreen(
    onNavigateBack: () -> Unit,
    onNavigateToConnectDrive: () -> Unit,
    onNavigateToSelectFolder: () -> Unit,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PipelineDiagnosticsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val mediaPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val mediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshDiagnostics()
    }

    LaunchedEffect(Unit) {
        viewModel.userMessage.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val clipLabel = stringResource(R.string.diagnostics_report_clip_label)
    val copiedMsg = stringResource(R.string.diagnostics_report_copied)

    PipelineDiagnosticsContent(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onNavigateBack = onNavigateBack,
        onRefresh = { viewModel.refreshDiagnostics() },
        onFilterChange = { viewModel.setFilterOnlyNotUploaded(it) },
        onSelectRecording = { viewModel.selectRecording(it) },
        onExecuteAction = { item ->
            when (item.diagnostic.nextAction) {
                DiagnosticNextAction.RECONNECT_DRIVE -> onNavigateToConnectDrive()
                DiagnosticNextAction.SELECT_FOLDER -> onNavigateToSelectFolder()
                DiagnosticNextAction.OPEN_BACKUP_SETTINGS -> onNavigateToSettings()
                DiagnosticNextAction.GRANT_MEDIA_PERMISSION -> mediaLauncher.launch(mediaPerm)
                else -> viewModel.executeAction(item)
            }
        },
        onCopyReport = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText(clipLabel, uiState.reportText)
            clipboard?.setPrimaryClip(clip)
            Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
        },
        modifier = modifier
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PipelineDiagnosticsContent(
    uiState: PipelineDiagnosticsUiState,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onRefresh: () -> Unit,
    onFilterChange: (Boolean) -> Unit,
    onSelectRecording: (RecordingDiagnosticItem?) -> Unit,
    onExecuteAction: (RecordingDiagnosticItem) -> Unit,
    onCopyReport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val backdropHaze = LocalBackdropHazeState.current
    Box(modifier = modifier.fillMaxSize()) {
        if (backdropHaze == null) {
            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        }
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                val refreshDesc = stringResource(R.string.troubleshooting_recheck)
                CvTopBar(
                    title = stringResource(R.string.diagnostics_topbar_title),
                    onNavigateBack = onNavigateBack,
                    actions = {
                        LiquidGlassIconButton(
                            onClick = onRefresh,
                            enabled = !uiState.isRefreshing,
                            modifier = Modifier.semantics { contentDescription = refreshDesc }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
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
            item {
                Text(
                    text = stringResource(R.string.diagnostics_card_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            item {
                PipelineHealthSummaryCard(
                    summary = uiState.healthSummary,
                    onCopyReport = onCopyReport
                )
            }

            item {
                SectionHeader(title = stringResource(R.string.diagnostics_recordings_header))
            }

            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilterChip(
                        selected = !uiState.filterOnlyNotUploaded,
                        onClick = { onFilterChange(false) },
                        shape = CircleShape,
                        border = cvFilterChipBorder(enabled = true, selected = !uiState.filterOnlyNotUploaded),
                        label = { Text(stringResource(R.string.diagnostics_filter_all)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                    )
                    FilterChip(
                        selected = uiState.filterOnlyNotUploaded,
                        onClick = { onFilterChange(true) },
                        shape = CircleShape,
                        border = cvFilterChipBorder(enabled = true, selected = uiState.filterOnlyNotUploaded),
                        label = { Text(stringResource(R.string.diagnostics_filter_not_uploaded)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                    )
                }
            }

            if (uiState.filteredRecordings.isEmpty()) {
                item {
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.diagnostics_recordings_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(uiState.filteredRecordings, key = { it.recordingId }) { item ->
                    RecordingDiagnosticCard(
                        item = item,
                        maskFilenames = uiState.maskFilenames,
                        onClick = { onSelectRecording(item) },
                        onExecuteAction = { onExecuteAction(item) }
                    )
                }
            }
        }
        }
    }

    uiState.selectedRecording?.let { recording ->
        val glass = CallVaultTheme.liquidGlass
        ModalBottomSheet(
            onDismissRequest = { onSelectRecording(null) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = if (glass.isDark) Color(0xEB1A2236) else Color(0xF2F4F7FF),
            scrimColor = if (glass.isDark) Color(0x88040814) else Color(0x380F172A)
        ) {
            RecordingEventTimelineSheet(
                item = recording,
                events = uiState.selectedRecordingEvents,
                maskFilenames = uiState.maskFilenames,
                onExecuteAction = { onExecuteAction(recording) },
                onDismiss = { onSelectRecording(null) }
            )
        }
    }
}

@Composable
fun PipelineHealthSummaryCard(
    summary: PipelineHealthSummary,
    onCopyReport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stackFields = LocalDensity.current.fontScale >= 1.5f
    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs)) {
            Text(
                text = stringResource(R.string.diagnostics_health_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(vertical = CallVaultTheme.spacing.xs)
            )

            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_backup),
                value = if (summary.backupEnabled) {
                    stringResource(R.string.diagnostics_value_enabled)
                } else {
                    stringResource(R.string.diagnostics_value_off)
                },
                isHealthy = summary.backupEnabled,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_drive),
                value = if (summary.driveConnected) {
                    stringResource(R.string.diagnostics_value_connected)
                } else {
                    stringResource(R.string.diagnostics_value_disconnected)
                },
                isHealthy = summary.driveConnected,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_auth),
                value = summary.authState.name,
                isHealthy = summary.authState == AuthState.CONNECTED,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_folder),
                value = if (!summary.folderSelected) {
                    stringResource(R.string.diagnostics_value_not_selected)
                } else {
                    summary.folderAccessState.name
                },
                isHealthy = summary.folderSelected && summary.folderAccessState == AccessState.OK,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_media),
                value = if (summary.mediaPermissionGranted) {
                    stringResource(R.string.diagnostics_value_granted)
                } else {
                    stringResource(R.string.diagnostics_value_denied)
                },
                isHealthy = summary.mediaPermissionGranted,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_notif),
                value = if (summary.notificationsGranted) {
                    stringResource(R.string.diagnostics_value_allowed)
                } else {
                    stringResource(R.string.diagnostics_value_blocked)
                },
                isHealthy = summary.notificationsGranted,
                stackFields = stackFields
            )
            val effectivePowerStatus = summary.effectivePowerStatus
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_battery),
                value = when (effectivePowerStatus) {
                    BackgroundPowerStatus.UNRESTRICTED -> stringResource(R.string.diagnostics_value_unrestricted)
                    BackgroundPowerStatus.OEM_ALLOWED -> stringResource(R.string.diagnostics_value_oem_allowed)
                    BackgroundPowerStatus.OPTIMIZED_UNEXEMPTED,
                    BackgroundPowerStatus.RESTRICTED_BY_OS -> stringResource(R.string.diagnostics_value_restricted)
                },
                isHealthy = effectivePowerStatus.isHealthyForBackground,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_network),
                value = if (summary.wifiOnly) {
                    stringResource(R.string.report_upload_over_wifi_only)
                } else {
                    stringResource(R.string.report_upload_over_mobile_wifi)
                },
                isHealthy = true,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_pending),
                value = summary.pendingCount.toString(),
                isHealthy = summary.pendingCount == 0,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_oldest_pending),
                value = PipelineDiagnosticReportFormatter.formatDurationAge(summary.oldestPendingAgeMillis),
                isHealthy = summary.pendingCount == 0,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_last_trigger),
                value = PipelineDiagnosticReportFormatter.formatTimestamp(summary.lastTriggerTimeMillis),
                isHealthy = summary.lastTriggerTimeMillis != null,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_last_upload),
                value = PipelineDiagnosticReportFormatter.formatTimestamp(summary.lastSuccessfulUploadTimeMillis),
                isHealthy = summary.lastSuccessfulUploadTimeMillis != null,
                stackFields = stackFields
            )
            HealthMetricRow(
                label = stringResource(R.string.diagnostics_health_force_stop),
                value = summary.forceStopAssessment.summary,
                isHealthy = !summary.forceStopAssessment.isRecent,
                stackFields = stackFields
            )

            if (!effectivePowerStatus.isHealthyForBackground ||
                summary.isAppBackgroundRestricted ||
                summary.forceStopAssessment.isRecent
            ) {
                val appName = stringResource(R.string.app_name)
                val context = LocalContext.current
                val oemProfile = remember(context) {
                    DeviceProfileManager(context).getProfileForCurrentDevice()
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = CallVaultTheme.spacing.xs)
                        .clip(RoundedCornerShape(8.dp))
                        .background(CallVaultTheme.statusColors.waiting.containerColor)
                        .padding(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.troubleshooting_force_stop_banner_title),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = CallVaultTheme.statusColors.waiting.color
                    )
                    Text(
                        text = stringResource(
                            R.string.troubleshooting_oem_quick_steps,
                            oemProfile.displayName,
                            oemProfile.batteryGuide.steps
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.troubleshooting_force_stop_note, appName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))

            SecondaryButton(
                text = stringResource(R.string.diagnostics_copy_report),
                onClick = onCopyReport,
                icon = Icons.Default.ContentCopy,
                fullWidth = true
            )
        }
    }
}

@Composable
private fun HealthMetricRow(
    label: String,
    value: String,
    isHealthy: Boolean,
    stackFields: Boolean
) {
    val valueColor = if (isHealthy) {
        MaterialTheme.colorScheme.onSurface
    } else {
        CallVaultTheme.statusColors.waiting.color
    }
    if (stackFields) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = valueColor
            )
        }
    } else {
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
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = valueColor,
                textAlign = TextAlign.End,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun RecordingDiagnosticCard(
    item: RecordingDiagnosticItem,
    maskFilenames: Boolean,
    onClick: () -> Unit,
    onExecuteAction: () -> Unit
) {
    val displayName = if (maskFilenames) item.maskedFilename else item.originalFilename
    val presentation = resolveHistoryStatusPresentation(
        fileStatus = item.fileStatus,
        uploadStatus = item.uploadStatus,
        hasUploadRow = item.hasUploadRow
    )
    val statusLabel = presentation.localizedLabel()
    val isActionableButton = item.diagnostic.nextAction in setOf(
        DiagnosticNextAction.RETRY_NOW,
        DiagnosticNextAction.BACK_UP_SKIPPED,
        DiagnosticNextAction.RECONNECT_DRIVE,
        DiagnosticNextAction.SELECT_FOLDER,
        DiagnosticNextAction.GRANT_MEDIA_PERMISSION,
        DiagnosticNextAction.OPEN_BACKUP_SETTINGS,
        DiagnosticNextAction.TRIGGER_UPLOAD_QUEUE,
        DiagnosticNextAction.FREE_DRIVE_SPACE
    )

    CvCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${HistoryViewModel.formatFileSize(item.fileSize)} • ${HistoryViewModel.formatDateShort(item.detectedTimestamp)} ${HistoryViewModel.formatTimeOnly(item.detectedTimestamp)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusChip(
                    status = presentation.badgeStatus,
                    customLabel = statusLabel
                )
            }

            Text(
                text = item.diagnostic.reason,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            item.diagnostic.nextActionLabel?.let { nextLabel ->
                val isLargeFontScale = LocalDensity.current.fontScale >= 1.5f
                if (isLargeFontScale && isActionableButton) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_next_action_label, nextLabel),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        SecondaryButton(
                            text = nextLabel,
                            onClick = onExecuteAction,
                            fullWidth = true
                        )
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_next_action_label, nextLabel),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        if (isActionableButton) {
                            SecondaryButton(
                                text = nextLabel,
                                onClick = onExecuteAction,
                                fullWidth = false,
                                modifier = Modifier.weight(0.48f, fill = false)
                            )
                        }
                    }
                }
            }

            Text(
                text = stringResource(R.string.diagnostics_timeline_tap_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun RecordingEventTimelineSheet(
    item: RecordingDiagnosticItem,
    events: List<PipelineEventEntity>,
    maskFilenames: Boolean,
    onExecuteAction: () -> Unit,
    onDismiss: () -> Unit
) {
    val displayName = if (maskFilenames) item.maskedFilename else item.originalFilename
    val closeDesc = stringResource(R.string.action_close)
    val isActionable = item.diagnostic.nextAction in setOf(
        DiagnosticNextAction.RETRY_NOW,
        DiagnosticNextAction.BACK_UP_SKIPPED,
        DiagnosticNextAction.RECONNECT_DRIVE,
        DiagnosticNextAction.SELECT_FOLDER,
        DiagnosticNextAction.GRANT_MEDIA_PERMISSION,
        DiagnosticNextAction.OPEN_BACKUP_SETTINGS,
        DiagnosticNextAction.TRIGGER_UPLOAD_QUEUE,
        DiagnosticNextAction.FREE_DRIVE_SPACE
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = CallVaultTheme.spacing.xl)
            .padding(bottom = CallVaultTheme.spacing.xxl)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.diagnostics_timeline_sheet_title, item.recordingId),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = closeDesc }
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null
                )
            }
        }

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(CallVaultTheme.spacing.default)
            ) {
                Text(
                    text = item.diagnostic.reason,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                item.diagnostic.nextActionLabel?.let { nextLabel ->
                    Text(
                        text = stringResource(R.string.diagnostics_next_action_label, nextLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (isActionable && item.diagnostic.nextActionLabel != null) {
            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))
            PrimaryButton(
                text = item.diagnostic.nextActionLabel,
                onClick = onExecuteAction,
                fullWidth = true
            )
        }

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

        if (events.isEmpty()) {
            Text(
                text = stringResource(R.string.diagnostics_timeline_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 120.dp)
            ) {
                items(events, key = { it.id }) { ev ->
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = ev.reasonCode,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${ev.stage} • ${ev.result}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                            }
                            Text(
                                text = PipelineDiagnosticReportFormatter.formatTimestamp(ev.timestamp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            ev.details?.takeIf { it.isNotBlank() }?.let { detail ->
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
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
private fun sampleDiagnosticsPreviewState(): PipelineDiagnosticsUiState {
    val now = 1_700_000_000_000L
    val rec1 = RecordingDiagnosticItem(
        recordingId = 101L,
        uploadId = "u-101",
        originalFilename = "Call_101.m4a",
        maskedFilename = "Recording_101.m4a",
        fileSize = 2_400_000L,
        fileFormat = "m4a",
        detectedTimestamp = now - 600_000L,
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
    val rec2 = RecordingDiagnosticItem(
        recordingId = 102L,
        uploadId = "u-102",
        originalFilename = "Call_102.m4a",
        maskedFilename = "Recording_102.m4a",
        fileSize = 1_800_000L,
        fileFormat = "m4a",
        detectedTimestamp = now - 1_200_000L,
        fileStatus = FileStatus.READY,
        uploadStatus = UploadStatus.RETRY_PENDING,
        hasUploadRow = true,
        retryCount = 2,
        maxRetries = 6,
        nextRetryAt = now + 600_000L,
        errorMessage = "Network error",
        diagnostic = RecordingDiagnosticReason(
            reason = "Retry 2 of 6 in 10 min",
            nextActionLabel = "Retry now",
            nextAction = DiagnosticNextAction.RETRY_NOW
        )
    )
    return PipelineDiagnosticsUiState(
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
            pendingCount = 2,
            oldestPendingDetectedAt = now - 1_200_000L,
            oldestPendingAgeMillis = 1_200_000L,
            lastTriggerTimeMillis = now - 300_000L,
            lastSuccessfulUploadTimeMillis = now - 3_600_000L,
            forceStopAssessment = ForceStopAssessment(
                status = ForceStopStatus.NONE,
                summary = "No recent force-stop detected"
            ),
            processStartTimeMillis = now - 7_200_000L
        ),
        recordings = listOf(rec1, rec2),
        filteredRecordings = listOf(rec1, rec2),
        maskFilenames = true
    )
}

@Preview(
    name = "Pipeline Diagnostics - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun PipelineDiagnosticsLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        PipelineDiagnosticsContent(
            uiState = sampleDiagnosticsPreviewState(),
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onRefresh = {},
            onFilterChange = {},
            onSelectRecording = {},
            onExecuteAction = {},
            onCopyReport = {}
        )
    }
}

@Preview(
    name = "Pipeline Diagnostics - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun PipelineDiagnosticsDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        PipelineDiagnosticsContent(
            uiState = sampleDiagnosticsPreviewState(),
            snackbarHostState = remember { SnackbarHostState() },
            onNavigateBack = {},
            onRefresh = {},
            onFilterChange = {},
            onSelectRecording = {},
            onExecuteAction = {},
            onCopyReport = {}
        )
    }
}
