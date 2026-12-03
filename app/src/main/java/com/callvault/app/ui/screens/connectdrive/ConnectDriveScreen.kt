package com.callvault.app.ui.screens.connectdrive

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import com.callvault.app.domain.auth.AuthErrorReason
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.ui.components.AppSigningDetailsSection
import com.callvault.app.ui.components.ConfirmClientIdChangeDialog
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.CvTopBar
import com.callvault.app.ui.components.ErrorBanner
import com.callvault.app.ui.components.GoogleCloudConfiguredRow
import com.callvault.app.ui.components.GoogleCloudSetupCard
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.copyToClipboard
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import com.callvault.app.util.SigningInfo
import kotlinx.coroutines.launch

@Composable
fun ConnectDriveScreen(
    onConnected: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onSkip: () -> Unit = onNavigateBack,
    viewModel: ConnectDriveViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? Activity
    val packageName = remember(context) { SigningInfo.getPackageName(context) }
    val signingSha1 = remember(context) { SigningInfo.getSigningSha1(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.checkExistingConnection()
    }

    // ActivityResultLauncher for the Google Identity AuthorizationClient PendingIntent
    val consentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (activity != null) {
            viewModel.onConsentResult(result.resultCode == Activity.RESULT_OK, activity)
        }
    }

    // Launch pending consent intent if emitted
    LaunchedEffect(uiState.pendingConsentIntent) {
        val pendingIntent = uiState.pendingConsentIntent
        if (pendingIntent != null) {
            consentLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        }
    }

    ConnectDriveContent(
        uiState = uiState,
        packageName = packageName,
        signingSha1 = signingSha1,
        snackbarHostState = snackbarHostState,
        onConnected = onConnected,
        onSkip = onSkip,
        onNavigateBack = onNavigateBack,
        onStartConnectFlow = {
            if (activity != null) {
                viewModel.startConnectFlow(activity)
            }
        },
        onUseDifferentAccount = {
            if (activity != null) {
                viewModel.startConnectFlow(activity, forceAccountPicker = true)
            }
        },
        onDisconnect = { viewModel.disconnect() },
        onInputChange = viewModel::onClientIdInputChange,
        onPaste = viewModel::pasteClientId,
        onSaveClientId = viewModel::saveGoogleWebClientId,
        onEditClientId = viewModel::startEditingClientId,
        onCancelEditClientId = viewModel::cancelEditingClientId,
        onResetClientId = viewModel::resetGoogleWebClientId,
        onConfirmClientIdChange = viewModel::confirmPendingClientIdAction,
        onDismissClientIdChange = viewModel::dismissPendingClientIdAction,
        onShowMessage = { msg ->
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(msg)
            }
        },
        modifier = modifier
    )
}

@Composable
internal fun ConnectDriveContent(
    uiState: ConnectDriveUiState,
    packageName: String,
    signingSha1: String?,
    snackbarHostState: SnackbarHostState,
    onConnected: () -> Unit,
    onNavigateBack: () -> Unit,
    onStartConnectFlow: () -> Unit,
    onDisconnect: () -> Unit,
    onInputChange: (String) -> Unit,
    onPaste: (String) -> Unit,
    onSaveClientId: () -> Unit,
    onEditClientId: () -> Unit,
    onCancelEditClientId: () -> Unit,
    onResetClientId: () -> Unit,
    onConfirmClientIdChange: () -> Unit,
    onDismissClientIdChange: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    onSkip: () -> Unit = onNavigateBack,
    onUseDifferentAccount: () -> Unit = onStartConnectFlow
) {
    val context = LocalContext.current
    val copiedText = stringResource(R.string.google_cloud_copied_snackbar)
    val isConnected = uiState.authState == AuthState.CONNECTED && !uiState.connectedEmail.isNullOrBlank()
    val showConnectButton = !isConnected && !uiState.showCloudSetupCard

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
                    title = stringResource(R.string.connect_drive_title),
                    onNavigateBack = onNavigateBack
                )
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(glass.topBarBrush)
                        .navigationBarsPadding()
                        .padding(CallVaultTheme.spacing.default)
                ) {
                if (isConnected) {
                    PrimaryButton(
                        text = stringResource(R.string.action_continue),
                        onClick = onConnected,
                        fullWidth = true
                    )
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))
                    SecondaryButton(
                        text = stringResource(R.string.connect_drive_disconnect),
                        onClick = onDisconnect,
                        fullWidth = true
                    )
                } else {
                    if (showConnectButton) {
                        PrimaryButton(
                            text = stringResource(R.string.connect_drive_title),
                            isLoading = uiState.isConnecting,
                            onClick = onStartConnectFlow,
                            icon = Icons.Default.Cloud,
                            fullWidth = true
                        )
                        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))
                        if (uiState.authState == AuthState.EXPIRED && !uiState.connectedEmail.isNullOrBlank()) {
                            SecondaryButton(
                                text = stringResource(R.string.connect_drive_use_different_account),
                                onClick = onUseDifferentAccount,
                                fullWidth = true
                            )
                            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))
                        }
                    }
                    SecondaryButton(
                        text = stringResource(R.string.action_skip_for_now),
                        onClick = onSkip,
                        fullWidth = true
                    )
                }
            }
        },
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CallVaultTheme.spacing.default)
        ) {
            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

            // Error Banner only rendered when there is non-blank message content
            if (!uiState.errorMessage.isNullOrBlank()) {
                ErrorBanner(
                    title = if (uiState.isNotConfigured) {
                        stringResource(R.string.connect_drive_not_configured_title)
                    } else {
                        stringResource(R.string.connect_drive_error_title)
                    },
                    message = uiState.errorMessage,
                    details = uiState.errorDetails,
                    extraContent = when (uiState.authErrorReason) {
                        AuthErrorReason.DEVELOPER_ERROR_APP_NOT_RECOGNIZED -> {
                            if (uiState.clientIdSource == ClientIdSource.BUILD_DEFAULT) {
                                null
                            } else {
                                {
                                    AppSigningDetailsSection(
                                        packageName = packageName,
                                        signingSha1 = signingSha1,
                                        showHeader = false,
                                        showNote = false,
                                        onCopy = { label, value ->
                                            copyToClipboard(context, label, value)
                                            onShowMessage(copiedText)
                                        }
                                    )
                                }
                            }
                        }
                        AuthErrorReason.NO_ACCOUNT_ON_DEVICE -> {
                            {
                                SecondaryButton(
                                    text = stringResource(R.string.connect_drive_open_accounts),
                                    onClick = {
                                        try {
                                            context.startActivity(Intent(Settings.ACTION_ADD_ACCOUNT))
                                        } catch (_: Exception) {
                                            try {
                                                context.startActivity(Intent(Settings.ACTION_SYNC_SETTINGS))
                                            } catch (_: Exception) {
                                                context.startActivity(Intent(Settings.ACTION_SETTINGS))
                                            }
                                        }
                                    },
                                    fullWidth = true
                                )
                            }
                        }
                        else -> null
                    },
                    onRetry = if (uiState.isNotConfigured) null else onStartConnectFlow
                )
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))
            }

            if (isConnected) {
                ConnectedDriveContent(
                    email = uiState.connectedEmail,
                    onChangeAccount = onStartConnectFlow
                )
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))
            } else {
                DisconnectedDriveContent(isConnecting = uiState.isConnecting)
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))
            }

            // Google Cloud Web Client ID setup card or compact configured status row
            // Hide developer config row on consumer/release builds.
            if (BuildConfig.DEBUG) {
                if (uiState.showCloudSetupCard) {
                    GoogleCloudSetupCard(
                        inputText = uiState.inputText,
                        inputError = uiState.inputError,
                        isSaved = uiState.isSaved,
                        isEditingExisting = uiState.isEditingClientId && uiState.hasValidClientId,
                        packageName = packageName,
                        signingSha1 = signingSha1,
                        onInputChange = onInputChange,
                        onPaste = onPaste,
                        onSaveAndContinue = onSaveClientId,
                        onCancelEdit = onCancelEditClientId,
                        onShowMessage = onShowMessage
                    )
                } else if (uiState.hasValidClientId &&
                    !uiState.webClientId.isNullOrBlank() &&
                    uiState.clientIdSource == ClientIdSource.USER_ENTERED
                ) {
                    CvCard(modifier = Modifier.fillMaxWidth()) {
                        GoogleCloudConfiguredRow(
                            webClientId = uiState.webClientId,
                            source = uiState.clientIdSource,
                            onEdit = onEditClientId,
                            onReset = onResetClientId
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.lg))
        }
        }
    }

    if (uiState.pendingClientIdAction != null) {
        ConfirmClientIdChangeDialog(
            onConfirm = onConfirmClientIdChange,
            onDismiss = onDismissClientIdChange
        )
    }
}

@Composable
private fun ConnectedDriveContent(
    email: String,
    onChangeAccount: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth()
    ) {
        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.lg))

        // Animated Success Checkmark in Compose Canvas
        AnimatedSuccessCheckmark()

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

        Text(
            text = stringResource(R.string.connect_drive_connected_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))

        Text(
            text = stringResource(R.string.connect_drive_connected_desc, DriveRepository.DRIVE_FOLDER_NAME),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.lg))

        // Account Details Card
        CvCard(modifier = Modifier.fillMaxWidth()) {
            Column {
                val stackChangeAction = LocalDensity.current.fontScale >= 1.5f
                Column(
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val initial = email.firstOrNull()?.uppercaseChar()?.toString() ?: "V"
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer)
                        ) {
                            Text(
                                text = initial,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }

                        Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = email,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = if (stackChangeAction) 2 else 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.connect_drive_dedicated_folder, DriveRepository.DRIVE_FOLDER_NAME),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (!stackChangeAction) {
                            TextButton(
                                onClick = onChangeAccount,
                                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                            ) {
                                Text(
                                    text = stringResource(R.string.connect_drive_change_account),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    if (stackChangeAction) {
                        Row(
                            horizontalArrangement = Arrangement.End,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TextButton(
                                onClick = onChangeAccount,
                                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                            ) {
                                Text(
                                    text = stringResource(R.string.connect_drive_change_account),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

        // Scope explanation card
        DriveScopeNoticeCard()
    }
}

@Composable
private fun DisconnectedDriveContent(
    isConnecting: Boolean
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        CvCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = CallVaultTheme.spacing.md)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                ) {
                    if (isConnecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(32.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 3.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Cloud,
                            contentDescription = stringResource(R.string.connect_drive_logo_cd),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

                Text(
                    text = if (isConnecting) stringResource(R.string.connect_drive_connecting) else stringResource(R.string.connect_drive_secure_vault),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))

                Text(
                    text = stringResource(R.string.connect_drive_secure_vault_desc, stringResource(R.string.app_name)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

        // Privacy & Scope Explanation Card
        DriveScopeNoticeCard()
    }
}

@Composable
private fun DriveScopeNoticeCard() {
    CvCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(CallVaultTheme.spacing.sm))
                Text(
                    text = stringResource(R.string.connect_drive_scope_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))

            Text(
                text = stringResource(R.string.connect_drive_scope_desc, stringResource(R.string.app_name)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.sm))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = CallVaultTheme.statusColors.completed.color,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(CallVaultTheme.spacing.xs))
                Text(
                    text = stringResource(R.string.connect_drive_zero_servers),
                    style = MaterialTheme.typography.labelMedium,
                    color = CallVaultTheme.statusColors.completed.color,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

/**
 * Lottie-free Compose Canvas success checkmark animation.
 */
@Composable
private fun AnimatedSuccessCheckmark(
    modifier: Modifier = Modifier
) {
    val progress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing)
        )
    }

    val tealColor = CallVaultTheme.statusColors.completed.color
    val tealContainer = CallVaultTheme.statusColors.completed.containerColor

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(tealContainer)
    ) {
        Canvas(modifier = Modifier.size(40.dp)) {
            val strokeWidth = 4.dp.toPx()
            val p = progress.value

            val path = Path()
            val start = Offset(size.width * 0.22f, size.height * 0.52f)
            val mid = Offset(size.width * 0.44f, size.height * 0.74f)
            val end = Offset(size.width * 0.80f, size.height * 0.30f)

            if (p <= 0.4f) {
                val segmentP = p / 0.4f
                path.moveTo(start.x, start.y)
                path.lineTo(
                    start.x + (mid.x - start.x) * segmentP,
                    start.y + (mid.y - start.y) * segmentP
                )
            } else {
                val segmentP = (p - 0.4f) / 0.6f
                path.moveTo(start.x, start.y)
                path.lineTo(mid.x, mid.y)
                path.lineTo(
                    mid.x + (end.x - mid.x) * segmentP,
                    mid.y + (end.y - mid.y) * segmentP
                )
            }

            drawPath(
                path = path,
                color = tealColor,
                style = Stroke(
                    width = strokeWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}

private const val PREVIEW_PACKAGE_NAME = "com.callvault.app"
private const val PREVIEW_SHA1 = "A1:B2:C3:D4:E5:F6:07:18:29:3A:4B:5C:6D:7E:8F:90:11:22:33:44"
private const val PREVIEW_CLIENT_ID = "123456789012-abc123def456.apps.googleusercontent.com"

@Composable
private fun ConnectDrivePreviewWrapper(
    uiState: ConnectDriveUiState,
    themePreference: ThemePreference = ThemePreference.LIGHT
) {
    CallVaultTheme(themePreference = themePreference) {
        ConnectDriveContent(
            uiState = uiState,
            packageName = PREVIEW_PACKAGE_NAME,
            signingSha1 = PREVIEW_SHA1,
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

@Preview(name = "No Client ID", showBackground = true)
@Composable
private fun ConnectDriveNoIdPreview() {
    ConnectDrivePreviewWrapper(
        uiState = ConnectDriveUiState(
            webClientId = null,
            clientIdSource = ClientIdSource.NONE,
            inputText = "",
            inputError = null
        )
    )
}

@Preview(name = "Invalid Input", showBackground = true)
@Composable
private fun ConnectDriveInvalidInputPreview() {
    ConnectDrivePreviewWrapper(
        uiState = ConnectDriveUiState(
            webClientId = null,
            clientIdSource = ClientIdSource.NONE,
            inputText = "user@gmail.com",
            inputError = "This doesn't look like a Web Client ID. It should end with .apps.googleusercontent.com"
        )
    )
}

@Preview(name = "Valid Input", showBackground = true)
@Composable
private fun ConnectDriveValidInputPreview() {
    ConnectDrivePreviewWrapper(
        uiState = ConnectDriveUiState(
            webClientId = null,
            clientIdSource = ClientIdSource.NONE,
            inputText = PREVIEW_CLIENT_ID,
            inputError = null
        )
    )
}

@Preview(name = "Configured", showBackground = true)
@Composable
private fun ConnectDriveConfiguredPreview() {
    ConnectDrivePreviewWrapper(
        uiState = ConnectDriveUiState(
            webClientId = PREVIEW_CLIENT_ID,
            clientIdSource = ClientIdSource.USER_ENTERED
        )
    )
}

@Preview(
    name = "Connect Drive - Dark 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun ConnectDriveDarkThemePreview() {
    ConnectDrivePreviewWrapper(
        uiState = ConnectDriveUiState(
            authState = AuthState.CONNECTED,
            connectedEmail = "backup.user@gmail.com",
            webClientId = PREVIEW_CLIENT_ID,
            clientIdSource = ClientIdSource.USER_ENTERED
        ),
        themePreference = ThemePreference.DARK
    )
}

@Preview(
    name = "Connect Drive - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun ConnectDriveLight1xPreview() {
    ConnectDrivePreviewWrapper(
        uiState = ConnectDriveUiState(
            authState = AuthState.CONNECTED,
            connectedEmail = "backup.user@gmail.com",
            webClientId = PREVIEW_CLIENT_ID,
            clientIdSource = ClientIdSource.USER_ENTERED
        ),
        themePreference = ThemePreference.LIGHT
    )
}

@Preview(
    name = "Connect Drive - Light 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun ConnectDriveLight2xPreview() {
    ConnectDrivePreviewWrapper(
        uiState = ConnectDriveUiState(
            authState = AuthState.CONNECTED,
            connectedEmail = "very.long.backup.account@gmail.com",
            webClientId = PREVIEW_CLIENT_ID,
            clientIdSource = ClientIdSource.USER_ENTERED
        ),
        themePreference = ThemePreference.LIGHT
    )
}

@Preview(
    name = "Connect Drive - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun ConnectDriveDark2xPreview() {
    ConnectDrivePreviewWrapper(
        uiState = ConnectDriveUiState(
            webClientId = null,
            clientIdSource = ClientIdSource.NONE,
            inputText = PREVIEW_CLIENT_ID,
            inputError = null
        ),
        themePreference = ThemePreference.DARK
    )
}
