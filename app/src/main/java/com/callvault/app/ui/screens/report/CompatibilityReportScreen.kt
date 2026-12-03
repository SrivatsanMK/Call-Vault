package com.callvault.app.ui.screens.report

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.callvault.app.R
import com.callvault.app.domain.diagnostics.PipelineDiagnosticReportFormatter
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceQuirk
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.CvTopBar
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.LiquidGlassIconButton
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.SectionHeader
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState

@Composable
fun CompatibilityReportScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CompatibilityReportViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipLabel = stringResource(
        R.string.report_clipboard_label,
        stringResource(R.string.app_name)
    )
    val copiedToastText = stringResource(R.string.report_copied_toast)

    CompatibilityReportContent(
        uiState = uiState,
        onNavigateBack = onNavigateBack,
        onShare = { viewModel.shareReport(context) },
        onCopy = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText(clipLabel, uiState.shareText)
            clipboard?.setPrimaryClip(clip)
            Toast.makeText(context, copiedToastText, Toast.LENGTH_SHORT).show()
        },
        modifier = modifier
    )
}

@Composable
fun CompatibilityReportContent(
    uiState: CompatibilityReportUiState,
    onNavigateBack: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier
) {
    val data = uiState.reportData
    val backdropHaze = LocalBackdropHazeState.current

    Box(modifier = modifier.fillMaxSize()) {
        if (backdropHaze == null) {
            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        }
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                CvTopBar(
                    title = stringResource(R.string.report_title),
                    onNavigateBack = onNavigateBack,
                    actions = {
                        LiquidGlassIconButton(
                            onClick = onShare,
                            enabled = data != null
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = stringResource(R.string.report_share_cd),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                )
            },
            modifier = Modifier.fillMaxSize()
        ) { innerPadding ->
        if (data == null || uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        } else {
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
                    PrivacyGuaranteeCard()
                }

                // Protected dialer warning card if suspected
                if (data.protectedStorageSuspected) {
                    item {
                        ProtectedDialerWarningCard()
                    }
                }

                // 1. Device Hardware
                item {
                    SectionHeader(title = stringResource(R.string.report_section_hardware))
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReportRow(stringResource(R.string.report_label_manufacturer), data.manufacturer)
                            ReportRow(stringResource(R.string.report_label_brand), data.brand)
                            ReportRow(stringResource(R.string.report_label_model), data.model)
                            ReportRow(stringResource(R.string.report_label_device_product), "${data.device} (${data.hardware})")
                        }
                    }
                }

                // 2. Android Platform
                item {
                    SectionHeader(title = stringResource(R.string.report_section_platform))
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReportRow(
                                stringResource(R.string.report_label_os_version),
                                stringResource(R.string.report_label_os_value, data.androidVersion)
                            )
                            ReportRow(
                                stringResource(R.string.report_label_sdk_level),
                                stringResource(R.string.report_label_sdk_value, data.sdkInt)
                            )
                            ReportRow(stringResource(R.string.report_label_security_patch), data.securityPatch)
                        }
                    }
                }

                // 3. System Permissions
                item {
                    SectionHeader(title = stringResource(R.string.report_section_permissions))
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusRow(stringResource(R.string.report_label_media_access), data.mediaPermissionGranted)
                            StatusRow(stringResource(R.string.report_label_notifications), data.notificationsGranted)
                            StatusRow(
                                stringResource(R.string.report_label_battery),
                                data.effectivePowerStatus.isHealthyForBackground
                            )
                        }
                    }
                }

                // 4. Storage & Recording Folder
                item {
                    SectionHeader(title = stringResource(R.string.report_section_storage))
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReportRow(stringResource(R.string.report_label_access_mode), data.folderAccessMechanism)
                            StatusRow(stringResource(R.string.report_label_folder_configured), data.folderConfigured)
                            StatusRow(stringResource(R.string.report_label_directory_readable), data.folderReadable)
                            ReportRow(
                                stringResource(R.string.report_label_audio_files_found),
                                pluralStringResource(R.plurals.report_label_audio_files_count, data.totalAudioFilesSeen, data.totalAudioFilesSeen)
                            )
                            ReportRow(
                                stringResource(R.string.report_label_last_scan),
                                data.lastScanTimestamp?.let { PipelineDiagnosticReportFormatter.formatTimestamp(it) }
                                    ?: stringResource(R.string.report_value_never)
                            )
                        }
                    }
                }

                // 5. Backup
                item {
                    SectionHeader(title = stringResource(R.string.report_section_backup))
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReportRow(
                                stringResource(R.string.report_label_upload_over),
                                stringResource(
                                    if (data.wifiOnly) R.string.report_upload_over_wifi_only
                                    else R.string.report_upload_over_mobile_wifi
                                )
                            )
                        }
                    }
                }

                // 6. OEM Quirks & Characteristics
                item {
                    SectionHeader(title = stringResource(R.string.report_section_quirks))
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (data.activeQuirks.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.report_no_quirks),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                data.activeQuirks.forEach { quirk ->
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = quirk.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = quirk.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 7. Background Activity (Last 7 Days)
                item {
                    SectionHeader(title = stringResource(R.string.report_section_background_activity))
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReportRow(stringResource(R.string.report_label_triggers), data.backgroundActivity.totalContentTrigger.toString())
                            ReportRow(stringResource(R.string.report_label_skipped_unrelated), data.backgroundActivity.totalContentTriggerSkippedUnrelated.toString())
                            ReportRow(stringResource(R.string.report_label_scans), data.backgroundActivity.totalReconciliation.toString())
                            ReportRow(stringResource(R.string.report_label_stability), data.backgroundActivity.totalStabilityCheck.toString())
                            ReportRow(stringResource(R.string.report_label_uploads), data.backgroundActivity.totalUpload.toString())
                        }
                    }
                }

                // Share Actions
                item {
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))
                    PrimaryButton(
                        text = stringResource(R.string.report_share_button),
                        onClick = onShare,
                        icon = Icons.Default.Share,
                        fullWidth = true
                    )
                }

                item {
                    SecondaryButton(
                        text = stringResource(R.string.report_copy_button),
                        onClick = onCopy,
                        icon = Icons.Default.ContentCopy,
                        fullWidth = true
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun PrivacyGuaranteeCard() {
    CvCard(
        modifier = Modifier.fillMaxWidth()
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
                    .background(MaterialTheme.colorScheme.primaryContainer)
            ) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = stringResource(R.string.report_privacy_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.report_privacy_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ProtectedDialerWarningCard() {
    CvCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = CallVaultTheme.statusColors.waiting.color,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.report_protected_warning_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(
                text = stringResource(R.string.report_protected_warning_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = stringResource(
                    R.string.report_protected_dialer_options,
                    stringResource(R.string.app_name)
                ),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun ReportRow(label: String, value: String) {
    val stack = LocalDensity.current.fontScale >= 1.5f
    if (stack) {
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    }
}

@Composable
private fun StatusRow(label: String, isOk: Boolean) {
    val stack = LocalDensity.current.fontScale >= 1.5f
    if (stack) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isOk) Icons.Default.Check else Icons.Default.Close,
                    contentDescription = null,
                    tint = if (isOk) CallVaultTheme.statusColors.completed.color else CallVaultTheme.statusColors.failed.color,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (isOk) stringResource(R.string.report_status_active) else stringResource(R.string.report_status_inactive),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isOk) CallVaultTheme.statusColors.completed.color else CallVaultTheme.statusColors.failed.color
                )
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isOk) Icons.Default.Check else Icons.Default.Close,
                    contentDescription = null,
                    tint = if (isOk) CallVaultTheme.statusColors.completed.color else CallVaultTheme.statusColors.failed.color,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (isOk) stringResource(R.string.report_status_active) else stringResource(R.string.report_status_inactive),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isOk) CallVaultTheme.statusColors.completed.color else CallVaultTheme.statusColors.failed.color
                )
            }
        }
    }
}

@Composable
private fun CompatibilityReportPreviewContent(themePreference: ThemePreference) {
    CallVaultTheme(themePreference = themePreference) {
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
                    folderConfigured = true,
                    folderAccessMechanism = "MediaStore Relative Path",
                    folderReadable = true,
                    totalAudioFilesSeen = 18,
                    lastScanTimestamp = 1_700_000_000_000L,
                    queueCounters = DashboardCounters(
                        totalRecordings = 18,
                        uploadedCount = 15,
                        pendingCount = 2,
                        failedCount = 1
                    ),
                    protectedStorageSuspected = true,
                    activeQuirks = listOf(DeviceQuirk.PROTECTED_APP_DIALER),
                    backgroundActivity = BackgroundActivitySummary(
                        totalContentTrigger = 5,
                        totalContentTriggerSkippedUnrelated = 2,
                        totalReconciliation = 3,
                        totalStabilityCheck = 5,
                        totalUpload = 5
                    )
                ),
                isLoading = false,
                shareText = "Preview"
            ),
            onNavigateBack = {},
            onShare = {},
            onCopy = {}
        )
    }
}

@Preview(
    name = "Compatibility Report - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun CompatibilityReportLight1xPreview() {
    CompatibilityReportPreviewContent(ThemePreference.LIGHT)
}

@Preview(
    name = "Compatibility Report - Light 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun CompatibilityReportLight2xPreview() {
    CompatibilityReportPreviewContent(ThemePreference.LIGHT)
}

@Preview(
    name = "Compatibility Report - Dark 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun CompatibilityReportDark1xPreview() {
    CompatibilityReportPreviewContent(ThemePreference.DARK)
}

@Preview(
    name = "Compatibility Report - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun CompatibilityReportDark2xPreview() {
    CompatibilityReportPreviewContent(ThemePreference.DARK)
}
