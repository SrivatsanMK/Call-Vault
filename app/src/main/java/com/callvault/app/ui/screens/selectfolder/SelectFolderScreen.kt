package com.callvault.app.ui.screens.selectfolder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.material3.AlertDialog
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.callvault.app.R
import com.callvault.app.domain.model.BackupStatus
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.CandidateFolder
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.CvTopBar
import com.callvault.app.ui.components.EmptyState
import com.callvault.app.ui.components.ErrorBanner
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.SectionHeader
import com.callvault.app.ui.components.StatusChip
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SelectFolderScreen(
    onFolderSelected: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSkipToDashboard: (() -> Unit)? = null,
    viewModel: SelectFolderViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? Activity
    var showMediaRationaleDialog by remember { mutableStateOf(false) }
    var hasRequestedMediaPermission by rememberSaveable { mutableStateOf(false) }

    val openAppSettings: () -> Unit = {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        context.startActivity(intent)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshAccess()
    }

    // SAF Open Document Tree Launcher
    val safPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        viewModel.onSafUriPicked(uri)
    }

    // MediaStore Permission Launcher
    val requiredPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasRequestedMediaPermission = true
        if (isGranted) {
            viewModel.startAutoDetect()
        } else {
            viewModel.onPermissionDenied()
        }
    }

    SelectFolderContent(
        uiState = uiState,
        onFolderSelected = onFolderSelected,
        onNavigateBack = onNavigateBack,
        onSkipToDashboard = onSkipToDashboard,
        onAutoDetectClick = {
            val isGranted = ContextCompat.checkSelfPermission(
                context,
                requiredPermission
            ) == PackageManager.PERMISSION_GRANTED
            if (isGranted) {
                viewModel.startAutoDetect()
            } else {
                val shouldShowRationale = activity != null &&
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, requiredPermission)
                if (hasRequestedMediaPermission && !shouldShowRationale) {
                    viewModel.onPermissionDenied()
                    openAppSettings()
                } else {
                    showMediaRationaleDialog = true
                }
            }
        },
        onChooseManuallyClick = { safPickerLauncher.launch(null) },
        onSelectCandidate = { viewModel.selectCandidateFolder(it) },
        onTestAccess = { viewModel.runAccessTest() },
        onOpenAppSettings = openAppSettings,
        onDismissPermissionRationale = { viewModel.dismissPermissionRationale() },
        modifier = modifier
    )

    if (showMediaRationaleDialog) {
        AlertDialog(
            onDismissRequest = { showMediaRationaleDialog = false },
            title = { Text(stringResource(R.string.select_folder_rationale_title)) },
            text = {
                Text(
                    text = stringResource(R.string.select_folder_rationale_msg, stringResource(R.string.app_name)),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showMediaRationaleDialog = false
                        permissionLauncher.launch(requiredPermission)
                    },
                    modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                ) {
                    Text(stringResource(R.string.action_continue))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showMediaRationaleDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                ) {
                    Text(stringResource(R.string.action_not_now))
                }
            }
        )
    }
}

@Composable
fun SelectFolderContent(
    uiState: SelectFolderUiState,
    onFolderSelected: () -> Unit,
    onNavigateBack: () -> Unit,
    onSkipToDashboard: (() -> Unit)?,
    onAutoDetectClick: () -> Unit,
    onChooseManuallyClick: () -> Unit,
    onSelectCandidate: (CandidateFolder) -> Unit,
    onTestAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onDismissPermissionRationale: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stackActionButtons = LocalDensity.current.fontScale >= 1.5f
    val glass = CallVaultTheme.liquidGlass
    val backdropHaze = LocalBackdropHazeState.current

    Box(modifier = modifier.fillMaxSize()) {
        if (backdropHaze == null) {
            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        }
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                CvTopBar(
                    title = stringResource(R.string.select_folder_title),
                    onNavigateBack = onNavigateBack
                )
            },
            bottomBar = {
                if (uiState.selectedUri != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(glass.topBarBrush)
                            .navigationBarsPadding()
                            .padding(CallVaultTheme.spacing.default)
                    ) {
                        PrimaryButton(
                            text = stringResource(R.string.select_folder_confirm),
                            onClick = onFolderSelected,
                            enabled = uiState.accessState == AccessState.OK,
                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                            fullWidth = true
                        )
                    }
                } else if (onSkipToDashboard != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(glass.topBarBrush)
                            .navigationBarsPadding()
                            .padding(CallVaultTheme.spacing.default)
                    ) {
                        SecondaryButton(
                            text = stringResource(R.string.action_skip_for_now),
                            onClick = onSkipToDashboard,
                            fullWidth = true
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxSize()
        ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = CallVaultTheme.spacing.default,
                end = CallVaultTheme.spacing.default,
                top = CallVaultTheme.spacing.xs,
                bottom = CallVaultTheme.spacing.xxl
            ),
            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)
        ) {
            // Step Card Explanation in plain language
            item {
                CvCard {
                    Row(verticalAlignment = Alignment.Top) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.select_folder_how_to_find_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.select_folder_how_to_find_desc),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Permission Denied Rationale Banner with App Settings Deep Link (only emitted when visible)
            if (uiState.permissionDeniedRationale) {
                item {
                    ErrorBanner(
                        title = stringResource(R.string.select_folder_perm_title),
                        message = stringResource(R.string.select_folder_perm_desc, stringResource(R.string.app_name)),
                        onRetry = onOpenAppSettings,
                        retryLabel = stringResource(R.string.select_folder_open_settings),
                        onDismiss = onDismissPermissionRationale
                    )
                }
            }

            // Auto-Detect & Manual Action Buttons
            item {
                if (stackActionButtons) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        PrimaryButton(
                            text = stringResource(R.string.select_folder_auto_detect),
                            isLoading = uiState.isAutoDetecting,
                            onClick = onAutoDetectClick,
                            icon = Icons.Default.AutoAwesome,
                            fullWidth = true
                        )
                        SecondaryButton(
                            text = stringResource(R.string.select_folder_choose_manually),
                            onClick = onChooseManuallyClick,
                            icon = Icons.Default.FolderOpen,
                            fullWidth = true
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)
                    ) {
                        PrimaryButton(
                            text = stringResource(R.string.select_folder_auto_detect),
                            isLoading = uiState.isAutoDetecting,
                            onClick = onAutoDetectClick,
                            icon = Icons.Default.AutoAwesome,
                            fullWidth = false,
                            modifier = Modifier.weight(1f)
                        )

                        SecondaryButton(
                            text = stringResource(R.string.select_folder_choose_manually),
                            onClick = onChooseManuallyClick,
                            icon = Icons.Default.FolderOpen,
                            fullWidth = false,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Auto-Detected Call Recording Folder (at most 1 verified folder)
            if (uiState.candidateFolders.isNotEmpty()) {
                item {
                    SectionHeader(title = stringResource(R.string.select_folder_detected_header))
                }

                items(
                    items = uiState.candidateFolders,
                    key = { it.safTreeUri ?: it.relativePath }
                ) { candidate ->
                    CandidateFolderItem(
                        candidate = candidate,
                        isSelected = uiState.selectedUri == (candidate.safTreeUri ?: candidate.relativePath),
                        onSelect = { onSelectCandidate(candidate) }
                    )
                }
            } else if (uiState.hasAttemptedAutoDetect && !uiState.isAutoDetecting) {
                item {
                    EmptyState(
                        title = stringResource(R.string.select_folder_not_found_title),
                        body = stringResource(
                            if (uiState.isProtectedDialerDevice) {
                                R.string.select_folder_not_found_protected_desc
                            } else {
                                R.string.select_folder_not_found_desc
                            }
                        ),
                        icon = Icons.Default.FolderOpen
                    )
                }
            } else if (!uiState.isAutoDetecting && uiState.selectedUri == null) {
                item {
                    EmptyState(
                        title = stringResource(R.string.select_folder_empty_title),
                        body = stringResource(R.string.select_folder_empty_desc),
                        icon = Icons.Default.FolderOpen
                    )
                }
            }

            // Current Selected Folder Card & Access State
            if (uiState.selectedUri != null) {
                item {
                    SectionHeader(title = stringResource(R.string.select_folder_selected_header))
                }

                item {
                    SelectedFolderSummaryCard(
                        displayName = uiState.selectedDisplayName ?: stringResource(R.string.select_folder_default_name),
                        path = uiState.selectedUri,
                        accessState = uiState.accessState,
                        isTesting = uiState.isTesting,
                        onTestAccess = onTestAccess
                    )
                }

                // Test Access Result Card
                if (uiState.testResult != null) {
                    item {
                        TestAccessResultCard(result = uiState.testResult)
                    }
                }
            }
        }
        }
    }
}

@Composable
fun CandidateFolderItem(
    candidate: CandidateFolder,
    isSelected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    CvCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onSelect,
        contentPadding = CallVaultTheme.spacing.md
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) {
                            CallVaultTheme.statusColors.completed.containerColor
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
            ) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.Folder,
                    contentDescription = null,
                    tint = if (isSelected) {
                        CallVaultTheme.statusColors.completed.color
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))

            Column(modifier = Modifier.weight(1f)) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = candidate.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (candidate.isRecommended) {
                        Text(
                            text = stringResource(R.string.select_folder_recommended),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = CallVaultTheme.statusColors.completed.color,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(CallVaultTheme.statusColors.completed.containerColor)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                val locales = LocalConfiguration.current.locales
                val locale = if (locales.isEmpty) Locale.ROOT else locales[0]
                val dateText = if (candidate.latestFileTimestamp > 0) {
                    SimpleDateFormat("MMM d, yyyy", locale).format(Date(candidate.latestFileTimestamp))
                } else {
                    stringResource(R.string.select_folder_empty)
                }
                Text(
                    text = pluralStringResource(
                        R.plurals.select_folder_candidate_meta,
                        candidate.fileCount,
                        candidate.relativePath,
                        candidate.fileCount,
                        dateText
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun SelectedFolderSummaryCard(
    displayName: String,
    path: String,
    accessState: AccessState,
    isTesting: Boolean,
    onTestAccess: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stackStatus = LocalDensity.current.fontScale >= 1.5f
    val (badgeStatus, statusLabel) = when (accessState) {
        AccessState.OK -> Pair(BackupStatus.COMPLETED, stringResource(R.string.select_folder_status_ok))
        AccessState.PERMISSION_REVOKED -> Pair(BackupStatus.FAILED, stringResource(R.string.select_folder_status_revoked))
        AccessState.FOLDER_MISSING -> Pair(BackupStatus.WAITING, stringResource(R.string.select_folder_status_missing))
        AccessState.NO_PERMISSION -> Pair(BackupStatus.FAILED, stringResource(R.string.select_folder_status_no_access))
    }

    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = path,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (!stackStatus) {
                    StatusChip(
                        status = badgeStatus,
                        customLabel = statusLabel
                    )
                }
            }

            if (stackStatus) {
                StatusChip(
                    status = badgeStatus,
                    customLabel = statusLabel
                )
            }

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

            SecondaryButton(
                text = if (isTesting) stringResource(R.string.select_folder_testing) else stringResource(R.string.select_folder_test_button),
                onClick = onTestAccess,
                enabled = !isTesting,
                icon = Icons.Default.Search,
                fullWidth = true
            )
        }
    }
}

@Composable
fun TestAccessResultCard(
    result: com.callvault.app.domain.source.TestAccessResult,
    modifier: Modifier = Modifier
) {
    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (result.isSuccess) Icons.Default.CheckCircle else Icons.Default.Error,
                    contentDescription = null,
                    tint = if (result.isSuccess) CallVaultTheme.statusColors.completed.color else CallVaultTheme.statusColors.failed.color,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (result.isSuccess) stringResource(R.string.select_folder_test_passed) else stringResource(R.string.select_folder_test_failed),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (result.isSuccess) CallVaultTheme.statusColors.completed.color else CallVaultTheme.statusColors.failed.color
                )
            }

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))

            if (result.isSuccess) {
                Text(
                    text = pluralStringResource(R.plurals.select_folder_test_found, result.totalFound, result.totalFound),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                val stackSamples = LocalDensity.current.fontScale >= 1.5f
                result.sampleFiles.forEach { file ->
                    val metaText = stringResource(
                        R.string.select_folder_test_meta,
                        file.extension,
                        "${file.sizeBytes / 1024} KB"
                    )
                    if (stackSamples) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        ) {
                            Text(
                                text = file.maskedName,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = metaText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = file.maskedName,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = metaText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = result.errorMessage ?: stringResource(R.string.select_folder_test_error),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun SelectFolderPreviewContent(
    themePreference: ThemePreference
) {
    CallVaultTheme(themePreference = themePreference) {
        SelectFolderContent(
            uiState = SelectFolderUiState(
                selectedUri = "Recordings/Call",
                selectedDisplayName = "Call Recordings",
                accessState = AccessState.OK,
                candidateFolders = listOf(
                    CandidateFolder(
                        relativePath = "Recordings/Call",
                        displayName = "Call Recordings",
                        fileCount = 12,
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

@Preview(
    name = "Select Folder - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SelectFolderLight1xPreview() {
    SelectFolderPreviewContent(ThemePreference.LIGHT)
}

@Preview(
    name = "Select Folder - Light 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun SelectFolderLight2xPreview() {
    SelectFolderPreviewContent(ThemePreference.LIGHT)
}

@Preview(
    name = "Select Folder - Dark 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SelectFolderDark1xPreview() {
    SelectFolderPreviewContent(ThemePreference.DARK)
}

@Preview(
    name = "Select Folder - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun SelectFolderDark2xPreview() {
    SelectFolderPreviewContent(ThemePreference.DARK)
}
