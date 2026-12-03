package com.callvault.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.callvault.app.R
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.auth.GoogleClientConfigProvider
import com.callvault.app.domain.auth.GoogleClientIdValidator
import com.callvault.app.domain.model.BackupStatus
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.cvOutlinedTextFieldColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Pending Web Client ID mutation that requires user confirmation because Google Drive is connected.
 */
sealed interface PendingClientIdAction {
    data class Save(val clientId: String) : PendingClientIdAction
    data object Reset : PendingClientIdAction
}

/**
 * Shared UI state for runtime Google Cloud Web Client ID configuration.
 */
data class GoogleCloudConfigState(
    val webClientId: String? = null,
    val clientIdSource: ClientIdSource = ClientIdSource.NONE,
    val inputText: String = "",
    val inputError: String? = null,
    val isSaved: Boolean = false,
    val isEditing: Boolean = false,
    val pendingAction: PendingClientIdAction? = null
) {
    val hasValidClientId: Boolean
        get() = !webClientId.isNullOrBlank() && GoogleClientIdValidator.isValid(webClientId)

    val isInputValid: Boolean
        get() = GoogleClientIdValidator.isValid(inputText)

    val showSetupForm: Boolean
        get() = !hasValidClientId || isEditing || isSaved
}

/**
 * Shared form controller used by both ConnectDriveViewModel and SettingsViewModel
 * to validate, sanitize clipboard pastes, save, edit, and reset the runtime Google Web Client ID.
 * Validates format locally only; never contacts Google during entry/save.
 */
class GoogleCloudConfigFormController(
    private val settingsRepository: SettingsRepository,
    private val googleClientConfigProvider: GoogleClientConfigProvider
) {
    companion object {
        const val INVALID_CLIENT_ID_ERROR =
            "This doesn't look like a Web Client ID. It should end with .apps.googleusercontent.com"
        const val CLIENT_SECRET_ERROR =
            "That's a client secret. You need the Client ID instead."
        const val SAVED_FEEDBACK_DURATION_MS = 1000L

        private const val CLIENT_SECRET_PREFIX = "GOCSPX-"

        /**
         * Strips whitespace/newlines, surrounding or inline quotes, and trailing punctuation characters.
         */
        fun sanitizePastedClientId(rawText: String): String {
            return rawText
                .replace(Regex("\\s+"), "")
                .replace("\"", "")
                .replace("'", "")
                .replace("`", "")
                .trimEnd(',', ';', '.', ':', ')', ']', '}', '>', '/', '\\', '!', '?')
        }
    }

    private val inputTextFlow = MutableStateFlow("")
    private val inputErrorFlow = MutableStateFlow<String?>(null)
    private val isSavedFlow = MutableStateFlow(false)
    private val isEditingFlow = MutableStateFlow(false)
    private val pendingActionFlow = MutableStateFlow<PendingClientIdAction?>(null)
    private var savedTimerJob: Job? = null

    private val formEditStateFlow = combine(
        inputTextFlow,
        inputErrorFlow,
        isSavedFlow,
        isEditingFlow,
        pendingActionFlow
    ) { inputText, inputError, isSaved, isEditing, pendingAction ->
        FormEditState(
            inputText = inputText,
            inputError = inputError,
            isSaved = isSaved,
            isEditing = isEditing,
            pendingAction = pendingAction
        )
    }

    val state: Flow<GoogleCloudConfigState> = combine(
        googleClientConfigProvider.webClientIdFlow,
        googleClientConfigProvider.sourceFlow,
        formEditStateFlow
    ) { webClientId, source, editState ->
        GoogleCloudConfigState(
            webClientId = webClientId,
            clientIdSource = source,
            inputText = editState.inputText,
            inputError = editState.inputError,
            isSaved = editState.isSaved,
            isEditing = editState.isEditing,
            pendingAction = editState.pendingAction
        )
    }

    fun onInputChange(newText: String) {
        savedTimerJob?.cancel()
        isSavedFlow.value = false
        inputTextFlow.value = newText
        inputErrorFlow.value = validateInput(newText)
    }

    fun onPaste(rawText: String) {
        val cleaned = sanitizePastedClientId(rawText)
        onInputChange(cleaned)
    }

    fun openSetupCard(currentWebClientId: String?) {
        startEditing(currentWebClientId)
    }

    fun startEditing(currentWebClientId: String?) {
        savedTimerJob?.cancel()
        isSavedFlow.value = false
        isEditingFlow.value = true
        pendingActionFlow.value = null
        val initial = currentWebClientId?.trim().orEmpty()
        inputTextFlow.value = initial
        inputErrorFlow.value = if (initial.isEmpty()) null else validateInput(initial)
    }

    fun cancelEditing() {
        savedTimerJob?.cancel()
        isSavedFlow.value = false
        isEditingFlow.value = false
        pendingActionFlow.value = null
        inputTextFlow.value = ""
        inputErrorFlow.value = null
    }

    fun saveClientId(
        scope: CoroutineScope,
        isConnectedCheck: suspend () -> Boolean = { !settingsRepository.settings.first().googleAccountEmail.isNullOrBlank() },
        onSaved: (() -> Unit)? = null
    ) {
        val trimmed = inputTextFlow.value.trim()
        val error = validateForSave(trimmed)
        if (error != null) {
            inputErrorFlow.value = error
            return
        }

        savedTimerJob?.cancel()
        savedTimerJob = scope.launch {
            val currentActive = googleClientConfigProvider.getWebClientId()?.trim()
            val currentSource = googleClientConfigProvider.resolveSource()
            val unchangedUserId = trimmed == currentActive && currentSource == ClientIdSource.USER_ENTERED

            if (unchangedUserId) {
                isEditingFlow.value = false
                inputTextFlow.value = ""
                inputErrorFlow.value = null
                onSaved?.invoke()
                return@launch
            }

            if (isConnectedCheck() && trimmed != currentActive) {
                pendingActionFlow.value = PendingClientIdAction.Save(trimmed)
                return@launch
            }

            performSave(trimmed, onSaved)
        }
    }

    fun resetClientId(
        scope: CoroutineScope,
        isConnectedCheck: suspend () -> Boolean = { !settingsRepository.settings.first().googleAccountEmail.isNullOrBlank() }
    ) {
        savedTimerJob?.cancel()
        scope.launch {
            if (isConnectedCheck()) {
                pendingActionFlow.value = PendingClientIdAction.Reset
                return@launch
            }
            performReset()
        }
    }

    fun confirmPendingAction(
        scope: CoroutineScope,
        disconnectFlow: suspend () -> Unit,
        onSaved: (() -> Unit)? = null
    ) {
        val action = pendingActionFlow.value ?: return
        pendingActionFlow.value = null
        savedTimerJob?.cancel()
        savedTimerJob = scope.launch {
            disconnectFlow()
            when (action) {
                is PendingClientIdAction.Save -> performSave(action.clientId, onSaved)
                PendingClientIdAction.Reset -> performReset()
            }
        }
    }

    fun dismissPendingAction() {
        pendingActionFlow.value = null
    }

    private suspend fun performSave(trimmedId: String, onSaved: (() -> Unit)?) {
        settingsRepository.setGoogleWebClientId(trimmedId)
        inputErrorFlow.value = null
        isSavedFlow.value = true
        onSaved?.invoke()
        delay(SAVED_FEEDBACK_DURATION_MS)
        isSavedFlow.value = false
        isEditingFlow.value = false
        inputTextFlow.value = ""
        inputErrorFlow.value = null
    }

    private suspend fun performReset() {
        settingsRepository.setGoogleWebClientId(null)
        isSavedFlow.value = false
        isEditingFlow.value = false
        inputTextFlow.value = ""
        inputErrorFlow.value = null
    }

    private fun validateInput(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith(CLIENT_SECRET_PREFIX, ignoreCase = true)) {
            return CLIENT_SECRET_ERROR
        }
        return if (GoogleClientIdValidator.isValid(trimmed)) null else INVALID_CLIENT_ID_ERROR
    }

    private fun validateForSave(trimmed: String): String? {
        if (trimmed.startsWith(CLIENT_SECRET_PREFIX, ignoreCase = true)) {
            return CLIENT_SECRET_ERROR
        }
        return if (GoogleClientIdValidator.isValid(trimmed)) null else INVALID_CLIENT_ID_ERROR
    }

    private data class FormEditState(
        val inputText: String,
        val inputError: String?,
        val isSaved: Boolean,
        val isEditing: Boolean,
        val pendingAction: PendingClientIdAction?
    )
}

private const val GOOGLE_CLOUD_CREDENTIALS_URL = "https://console.cloud.google.com/apis/credentials"

/**
 * Confirmation dialog shown when changing or resetting the Web Client ID while Google Drive is connected.
 */
@Composable
fun ConfirmClientIdChangeDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.google_cloud_change_dialog_title)) },
        text = { Text(stringResource(R.string.google_cloud_change_dialog_msg)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
            ) {
                Text(
                    text = stringResource(R.string.google_cloud_change_dialog_confirm),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

/**
 * Compact configured row showing masked Client ID (e.g. `1234…com`), optional source label,
 * and accessible Edit / Reset actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GoogleCloudConfiguredRow(
    webClientId: String,
    source: ClientIdSource,
    onEdit: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.google_cloud_configured_label),
    showSource: Boolean = false
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xxs)
                ) {
                    Text(
                        text = GoogleClientIdValidator.mask(webClientId),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (showSource && source != ClientIdSource.NONE) {
                        val sourceLabel = when (source) {
                            ClientIdSource.USER_ENTERED -> stringResource(R.string.google_cloud_source_user)
                            ClientIdSource.BUILD_DEFAULT -> stringResource(R.string.google_cloud_source_build)
                            ClientIdSource.NONE -> ""
                        }
                        Text(
                            text = "• $sourceLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            StatusChip(
                status = BackupStatus.COMPLETED,
                customLabel = stringResource(R.string.google_cloud_configured_chip)
            )
        }

        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth()
        ) {
            TextButton(
                onClick = onEdit,
                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
            ) {
                Text(stringResource(R.string.google_cloud_edit))
            }
            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.xs))
            TextButton(
                onClick = onReset,
                enabled = source == ClientIdSource.USER_ENTERED,
                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
            ) {
                Text(stringResource(R.string.google_cloud_reset))
            }
        }
    }
}

/**
 * Step card for entering, pasting, validating, and saving the Google OAuth Web Client ID,
 * with the collapsed-by-default "How do I get this?" guide and "Your app details" section.
 */
@Composable
fun GoogleCloudSetupCard(
    inputText: String,
    inputError: String?,
    isSaved: Boolean,
    isEditingExisting: Boolean,
    packageName: String,
    signingSha1: String?,
    onInputChange: (String) -> Unit,
    onPaste: (String) -> Unit,
    onSaveAndContinue: () -> Unit,
    onCancelEdit: (() -> Unit)?,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var guideExpanded by rememberSaveable { mutableStateOf(false) }

    val copiedText = stringResource(R.string.google_cloud_copied_snackbar)
    val clipboardEmptyText = stringResource(R.string.google_cloud_clipboard_empty)
    val openConsoleErrorText = stringResource(R.string.google_cloud_open_console_error)
    val isInputValid = GoogleClientIdValidator.isValid(inputText)

    CvCard(modifier = modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md),
            modifier = Modifier.fillMaxWidth()
        ) {
            // Card header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSaved) {
                                CallVaultTheme.statusColors.completed.containerColor
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            }
                        )
                ) {
                    Icon(
                        imageVector = if (isSaved) Icons.Default.Check else Icons.Default.VpnKey,
                        contentDescription = null,
                        tint = if (isSaved) {
                            CallVaultTheme.statusColors.completed.color
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.google_cloud_setup_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = stringResource(R.string.google_cloud_setup_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (isSaved) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    StatusChip(
                        status = BackupStatus.COMPLETED,
                        customLabel = stringResource(R.string.google_cloud_setup_saved_badge)
                    )
                    Text(
                        text = stringResource(R.string.google_cloud_setup_saved_message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = CallVaultTheme.statusColors.completed.onContainerColor
                    )
                }
            } else {
                // a) OutlinedTextField "Web Client ID"
                OutlinedTextField(
                    value = inputText,
                    onValueChange = onInputChange,
                    label = { Text(stringResource(R.string.google_cloud_client_id_label)) },
                    placeholder = { Text(stringResource(R.string.google_cloud_client_id_placeholder)) },
                    singleLine = true,
                    isError = inputError != null,
                    colors = cvOutlinedTextFieldColors(),
                    supportingText = {
                        Text(
                            text = inputError ?: stringResource(R.string.google_cloud_client_id_supporting)
                        )
                    },
                    trailingIcon = if (inputText.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = { onInputChange("") },
                                modifier = Modifier.sizeIn(
                                    minWidth = CallVaultTheme.spacing.minTouchTarget,
                                    minHeight = CallVaultTheme.spacing.minTouchTarget
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = stringResource(R.string.google_cloud_clear_cd)
                                )
                            }
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (isInputValid) {
                                onSaveAndContinue()
                            }
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                // b) Paste button + d) Save and continue button (stack at >= 1.5x font scale to avoid squeezing)
                val stackActions = LocalDensity.current.fontScale >= 1.5f
                if (stackActions) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SecondaryButton(
                            text = stringResource(R.string.google_cloud_paste),
                            icon = Icons.Default.ContentPaste,
                            fullWidth = true,
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clipText = clipboard?.primaryClip
                                    ?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)
                                    ?.coerceToText(context)
                                    ?.toString()
                                if (!clipText.isNullOrBlank()) {
                                    onPaste(clipText)
                                } else {
                                    onShowMessage(clipboardEmptyText)
                                }
                            }
                        )
                        PrimaryButton(
                            text = stringResource(R.string.google_cloud_save_continue),
                            enabled = isInputValid,
                            fullWidth = true,
                            onClick = onSaveAndContinue
                        )
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SecondaryButton(
                            text = stringResource(R.string.google_cloud_paste),
                            icon = Icons.Default.ContentPaste,
                            fullWidth = false,
                            modifier = Modifier.weight(1f, fill = false),
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clipText = clipboard?.primaryClip
                                    ?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)
                                    ?.coerceToText(context)
                                    ?.toString()
                                if (!clipText.isNullOrBlank()) {
                                    onPaste(clipText)
                                } else {
                                    onShowMessage(clipboardEmptyText)
                                }
                            }
                        )

                        PrimaryButton(
                            text = stringResource(R.string.google_cloud_save_continue),
                            enabled = isInputValid,
                            fullWidth = false,
                            onClick = onSaveAndContinue,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (isEditingExisting && onCancelEdit != null) {
                    SecondaryButton(
                        text = stringResource(R.string.action_cancel),
                        onClick = onCancelEdit,
                        fullWidth = true
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // 2. "How do I get this?" expandable guide (collapsed by default)
            ExpandableGoogleCloudGuide(
                expanded = guideExpanded,
                onToggle = { guideExpanded = !guideExpanded },
                onOpenConsole = {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, GOOGLE_CLOUD_CREDENTIALS_URL.toUri())
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        Toast.makeText(context, openConsoleErrorText, Toast.LENGTH_SHORT).show()
                    }
                }
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // 3. "Your app details" section
            AppSigningDetailsSection(
                packageName = packageName,
                signingSha1 = signingSha1,
                onCopy = { label, value ->
                    copyToClipboard(context, label, value)
                    onShowMessage(copiedText)
                }
            )
        }
    }
}

@Composable
fun ExpandableGoogleCloudGuide(
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenConsole: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stateText = stringResource(if (expanded) R.string.state_expanded else R.string.state_collapsed)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = stateText }
                .padding(horizontal = CallVaultTheme.spacing.xs, vertical = CallVaultTheme.spacing.xs)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(CallVaultTheme.spacing.sm))
            Text(
                text = stringResource(R.string.google_cloud_guide_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = CallVaultTheme.spacing.sm)
            ) {
                val steps = listOf(
                    stringResource(R.string.google_cloud_guide_step_1),
                    stringResource(R.string.google_cloud_guide_step_2),
                    stringResource(R.string.google_cloud_guide_step_3),
                    stringResource(R.string.google_cloud_guide_step_4),
                    stringResource(R.string.google_cloud_guide_step_5)
                )
                steps.forEach { step ->
                    Text(
                        text = step,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))

                SecondaryButton(
                    text = stringResource(R.string.google_cloud_open_console),
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    onClick = onOpenConsole,
                    fullWidth = true
                )
            }
        }
    }
}

@Composable
fun AppSigningDetailsSection(
    packageName: String,
    signingSha1: String?,
    onCopy: (label: String, value: String) -> Unit,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    showNote: Boolean = true
) {
    val pkgLabel = stringResource(R.string.google_cloud_package_name_label)
    val sha1Label = stringResource(R.string.google_cloud_sha1_label)

    Column(
        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
        modifier = modifier.fillMaxWidth()
    ) {
        if (showHeader) {
            Text(
                text = stringResource(R.string.google_cloud_app_details_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
        }

        AppDetailCopyRow(
            label = pkgLabel,
            value = packageName,
            copyContentDescription = stringResource(R.string.google_cloud_copy_package_cd),
            enabled = packageName.isNotBlank(),
            onCopy = { onCopy(pkgLabel, packageName) }
        )

        AppDetailCopyRow(
            label = sha1Label,
            value = signingSha1 ?: stringResource(R.string.google_cloud_sha1_unavailable),
            copyContentDescription = stringResource(R.string.google_cloud_copy_sha1_cd),
            enabled = !signingSha1.isNullOrBlank(),
            onCopy = {
                if (!signingSha1.isNullOrBlank()) {
                    onCopy(sha1Label, signingSha1)
                }
            }
        )

        if (showNote) {
            Text(
                text = stringResource(R.string.google_cloud_app_details_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AppDetailCopyRow(
    label: String,
    value: String,
    copyContentDescription: String,
    enabled: Boolean,
    onCopy: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(
                start = CallVaultTheme.spacing.md,
                top = CallVaultTheme.spacing.xs,
                bottom = CallVaultTheme.spacing.xs,
                end = CallVaultTheme.spacing.xs
            )
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = CallVaultTheme.spacing.xs)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        IconButton(
            onClick = onCopy,
            enabled = enabled,
            modifier = Modifier.sizeIn(
                minWidth = CallVaultTheme.spacing.minTouchTarget,
                minHeight = CallVaultTheme.spacing.minTouchTarget
            )
        ) {
            Icon(
                imageVector = Icons.Default.ContentCopy,
                contentDescription = copyContentDescription,
                tint = if (enabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                },
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
}
