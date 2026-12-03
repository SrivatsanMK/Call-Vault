package com.callvault.app.ui.screens.connectdrive

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.callvault.app.R
import com.callvault.app.domain.auth.AuthErrorReason
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProvider
import com.callvault.app.domain.auth.GoogleClientIdValidator
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.usecase.EnableBackupUseCase
import com.callvault.app.ui.components.GoogleCloudConfigFormController
import com.callvault.app.ui.components.PendingClientIdAction
import com.callvault.app.util.RedactingLogger
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ConnectDriveUiState(
    val authState: AuthState = AuthState.DISCONNECTED,
    val connectedEmail: String? = null,
    val isConnecting: Boolean = false,
    val isNotConfigured: Boolean = false,
    val authErrorReason: AuthErrorReason? = null,
    val errorMessage: String? = null,
    val errorDetails: String? = null,
    val pendingConsentIntent: PendingIntent? = null,
    val webClientId: String? = null,
    val clientIdSource: ClientIdSource = ClientIdSource.NONE,
    val inputText: String = "",
    val inputError: String? = null,
    val isSaved: Boolean = false,
    val isEditingClientId: Boolean = false,
    val pendingClientIdAction: PendingClientIdAction? = null
) {
    val hasValidClientId: Boolean
        get() = !webClientId.isNullOrBlank() && GoogleClientIdValidator.isValid(webClientId)

    val showCloudSetupCard: Boolean
        get() = !hasValidClientId || isEditingClientId || isSaved
}

private data class ConnectDriveTransientState(
    val isConnecting: Boolean,
    val isNotConfigured: Boolean,
    val authErrorReason: AuthErrorReason?,
    val errorMessage: String?,
    val errorDetails: String?,
    val pendingConsentIntent: PendingIntent?
)

@HiltViewModel
class ConnectDriveViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val googleAuthManager: GoogleAuthManager,
    private val driveRepository: DriveRepository,
    private val settingsRepository: SettingsRepository,
    private val enableBackupUseCase: EnableBackupUseCase,
    googleClientConfigProvider: GoogleClientConfigProvider
) : ViewModel() {

    companion object {
        private const val TAG = "ConnectDriveViewModel"
    }

    private val isConnectingFlow = MutableStateFlow(false)
    private val isNotConfiguredFlow = MutableStateFlow(false)
    private val authErrorReasonFlow = MutableStateFlow<AuthErrorReason?>(null)
    private val errorMessageFlow = MutableStateFlow<String?>(null)
    private val errorDetailsFlow = MutableStateFlow<String?>(null)
    private val pendingConsentIntentFlow = MutableStateFlow<PendingIntent?>(null)

    @VisibleForTesting
    internal var uploadQueueEnqueuer: suspend () -> Unit = {
        WorkScheduler.scheduleUploadWork(context, settingsRepository, isExpedited = true)
    }

    private val cloudConfigController = GoogleCloudConfigFormController(
        settingsRepository = settingsRepository,
        googleClientConfigProvider = googleClientConfigProvider
    )

    private val errorStateFlow = combine(
        isNotConfiguredFlow,
        authErrorReasonFlow,
        errorMessageFlow,
        errorDetailsFlow
    ) { isNotConfigured, reason, error, details ->
        ErrorPresentation(
            isNotConfigured = isNotConfigured,
            authErrorReason = reason,
            errorMessage = error,
            errorDetails = details
        )
    }

    private val transientStateFlow = combine(
        isConnectingFlow,
        errorStateFlow,
        pendingConsentIntentFlow
    ) { isConnecting, errorState, pendingConsent ->
        ConnectDriveTransientState(
            isConnecting = isConnecting,
            isNotConfigured = errorState.isNotConfigured,
            authErrorReason = errorState.authErrorReason,
            errorMessage = errorState.errorMessage,
            errorDetails = errorState.errorDetails,
            pendingConsentIntent = pendingConsent
        )
    }

    val uiState: StateFlow<ConnectDriveUiState> = combine(
        googleAuthManager.authState,
        settingsRepository.settings,
        transientStateFlow,
        cloudConfigController.state
    ) { authState, settings, transient, cloudConfig ->
        ConnectDriveUiState(
            authState = authState,
            connectedEmail = settings.googleAccountEmail,
            isConnecting = transient.isConnecting,
            isNotConfigured = transient.isNotConfigured,
            authErrorReason = transient.authErrorReason,
            errorMessage = transient.errorMessage,
            errorDetails = transient.errorDetails,
            pendingConsentIntent = transient.pendingConsentIntent,
            webClientId = cloudConfig.webClientId,
            clientIdSource = cloudConfig.clientIdSource,
            inputText = cloudConfig.inputText,
            inputError = cloudConfig.inputError,
            isSaved = cloudConfig.isSaved,
            isEditingClientId = cloudConfig.isEditing,
            pendingClientIdAction = cloudConfig.pendingAction
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ConnectDriveUiState()
    )

    fun onClientIdInputChange(newText: String) {
        cloudConfigController.onInputChange(newText)
    }

    fun pasteClientId(rawText: String) {
        cloudConfigController.onPaste(rawText)
    }

    fun startEditingClientId() {
        cloudConfigController.startEditing(uiState.value.webClientId)
    }

    fun cancelEditingClientId() {
        cloudConfigController.cancelEditing()
    }

    fun saveGoogleWebClientId() {
        cloudConfigController.saveClientId(
            scope = viewModelScope,
            isConnectedCheck = ::isDriveCurrentlyConnected,
            onSaved = ::clearErrors
        )
    }

    fun resetGoogleWebClientId() {
        clearErrors()
        cloudConfigController.resetClientId(
            scope = viewModelScope,
            isConnectedCheck = ::isDriveCurrentlyConnected
        )
    }

    fun confirmPendingClientIdAction() {
        cloudConfigController.confirmPendingAction(
            scope = viewModelScope,
            disconnectFlow = { googleAuthManager.disconnect(context) },
            onSaved = ::clearErrors
        )
    }

    fun dismissPendingClientIdAction() {
        cloudConfigController.dismissPendingAction()
    }

    private suspend fun isDriveCurrentlyConnected(): Boolean {
        return googleAuthManager.authState.value == AuthState.CONNECTED ||
            !settingsRepository.settings.first().googleAccountEmail.isNullOrBlank()
    }

    private fun clearErrors() {
        isNotConfiguredFlow.value = false
        authErrorReasonFlow.value = null
        errorMessageFlow.value = null
        errorDetailsFlow.value = null
    }

    fun startConnectFlow(activity: Activity, forceAccountPicker: Boolean = false) {
        viewModelScope.launch {
            isConnectingFlow.value = true
            clearErrors()

            // When re-authenticating an expired account, try silent re-authorization first unless switching accounts
            val existingEmail = settingsRepository.settings.first().googleAccountEmail
            if (!forceAccountPicker && !existingEmail.isNullOrBlank() && googleAuthManager.authState.value == AuthState.EXPIRED) {
                when (val silentResult = googleAuthManager.getSilentAccessToken(context)) {
                    is SilentTokenResult.Token -> {
                        onAuthorizationSuccess(silentResult.token)
                        return@launch
                    }
                    is SilentTokenResult.NetworkError -> {
                        isConnectingFlow.value = false
                        authErrorReasonFlow.value = AuthErrorReason.NETWORK_ERROR
                        errorMessageFlow.value = str(R.string.connect_drive_error_no_internet, "No internet. Try again.")
                        errorDetailsFlow.value = silentResult.message
                        return@launch
                    }
                    is SilentTokenResult.NeedsConsent -> {
                        proceedToAuthorizationInternal(activity, existingEmail)
                        return@launch
                    }
                }
            }

            // Step 1: Credential Manager Sign-In
            val signInResult = googleAuthManager.signInWithGoogle(activity)
            when (signInResult) {
                is SignInResult.Success -> {
                    proceedToAuthorization(activity, signInResult.email)
                }
                is SignInResult.Cancelled -> {
                    isConnectingFlow.value = false
                }
                is SignInResult.NotConfigured -> {
                    isConnectingFlow.value = false
                    isNotConfiguredFlow.value = true
                    authErrorReasonFlow.value = AuthErrorReason.NOT_CONFIGURED
                    errorMessageFlow.value = str(R.string.connect_drive_error_no_client_id, "Add your Web Client ID first.")
                    errorDetailsFlow.value = null
                    cloudConfigController.openSetupCard(uiState.value.webClientId)
                }
                is SignInResult.Error -> {
                    isConnectingFlow.value = false
                    isNotConfiguredFlow.value = signInResult.reason == AuthErrorReason.NOT_CONFIGURED
                    authErrorReasonFlow.value = signInResult.reason
                    errorMessageFlow.value = signInResult.message
                    errorDetailsFlow.value = signInResult.technicalDetails
                }
            }
        }
    }

    fun proceedToAuthorization(activity: Activity, email: String) {
        viewModelScope.launch {
            proceedToAuthorizationInternal(activity, email)
        }
    }

    private suspend fun proceedToAuthorizationInternal(activity: Activity, email: String) {
        isConnectingFlow.value = true
        clearErrors()

        val authResult = googleAuthManager.requestDriveAuthorization(activity, email)
        when (authResult) {
            is AuthorizationResult.Authorized -> {
                onAuthorizationSuccess(authResult.accessToken)
            }
            is AuthorizationResult.RequiresConsent -> {
                isConnectingFlow.value = false
                pendingConsentIntentFlow.value = authResult.pendingIntent
            }
            is AuthorizationResult.Cancelled -> {
                isConnectingFlow.value = false
            }
            is AuthorizationResult.Error -> {
                isConnectingFlow.value = false
                authErrorReasonFlow.value = authResult.reason
                errorMessageFlow.value = authResult.message
                errorDetailsFlow.value = authResult.technicalDetails
            }
        }
    }

    fun onConsentResult(success: Boolean, activity: Activity) {
        pendingConsentIntentFlow.value = null
        if (!success) {
            isConnectingFlow.value = false
            authErrorReasonFlow.value = AuthErrorReason.ACCESS_BLOCKED_CONSENT
            errorMessageFlow.value = str(
                R.string.connect_drive_permission_denied,
                "Google Drive permission was denied. Call Vault needs access to create its backup folder.",
                str(R.string.app_name, "Call Vault")
            )
            errorDetailsFlow.value = null
            return
        }

        viewModelScope.launch {
            val email = settingsRepository.settings.first().googleAccountEmail ?: return@launch
            proceedToAuthorization(activity, email)
        }
    }

    /**
     * Bug-3 fix: connecting Google Drive must NOT auto-enable backup.
     */
    private suspend fun onAuthorizationSuccess(accessToken: String) {
        try {
            val folderResult = driveRepository.ensureBackupFolder(accessToken)
            if (folderResult.isSuccess) {
                googleAuthManager.setAuthState(AuthState.CONNECTED)
                val currentSettings = settingsRepository.settings.first()
                WorkScheduler.scheduleReconciliationWorker(context, settingsRepository)
                if (currentSettings.backupEnabled) {
                    uploadQueueEnqueuer()
                }
            } else {
                val ex = folderResult.exceptionOrNull()
                authErrorReasonFlow.value = AuthErrorReason.UNKNOWN
                errorMessageFlow.value = ex?.localizedMessage ?: str(
                    R.string.connect_drive_folder_create_failed,
                    "Could not create ${DriveRepository.DRIVE_FOLDER_NAME} folder on Google Drive",
                    DriveRepository.DRIVE_FOLDER_NAME
                )
                errorDetailsFlow.value = ex?.message?.let { RedactingLogger.redact(it) }
            }
        } catch (e: Exception) {
            RedactingLogger.e(TAG, "Error in onAuthorizationSuccess", e)
            authErrorReasonFlow.value = AuthErrorReason.UNKNOWN
            errorMessageFlow.value = str(R.string.connect_drive_error_failed, "Could not connect to Google Drive.")
            errorDetailsFlow.value = e.message?.let { RedactingLogger.redact(it) }
        } finally {
            isConnectingFlow.value = false
        }
    }

    private fun str(@StringRes resId: Int, fallback: String, vararg args: Any): String {
        return try {
            if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
        } catch (_: Exception) {
            fallback
        }
    }

    fun enableBackupIfReady() {
        viewModelScope.launch {
            if (enableBackupUseCase()) {
                WorkScheduler.scheduleAllWork(context, settingsRepository)
            }
        }
    }

    fun clearConsentIntent() {
        pendingConsentIntentFlow.value = null
    }

    fun checkExistingConnection() {
        viewModelScope.launch {
            val currentSettings = settingsRepository.settings.first()
            val email = currentSettings.googleAccountEmail
            if (!email.isNullOrBlank()) {
                when (val result = googleAuthManager.getSilentAccessToken(context)) {
                    is SilentTokenResult.Token -> {
                        val wasExpired = googleAuthManager.authState.value == AuthState.EXPIRED
                        googleAuthManager.setAuthState(AuthState.CONNECTED)
                        if (wasExpired && currentSettings.backupEnabled) {
                            uploadQueueEnqueuer()
                        }
                    }
                    is SilentTokenResult.NeedsConsent -> {
                        if (googleAuthManager.authState.value == AuthState.EXPIRED) {
                            googleAuthManager.setAuthState(AuthState.EXPIRED)
                        }
                    }
                    is SilentTokenResult.NetworkError -> {
                        RedactingLogger.w(TAG, "Network unavailable during silent auth check: ${result.message}")
                    }
                }
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            isConnectingFlow.value = true
            try {
                googleAuthManager.disconnect(context)
                WorkScheduler.cancelReconciliationWorker(context)
            } finally {
                isConnectingFlow.value = false
            }
        }
    }

    private data class ErrorPresentation(
        val isNotConfigured: Boolean,
        val authErrorReason: AuthErrorReason?,
        val errorMessage: String?,
        val errorDetails: String?
    )
}
