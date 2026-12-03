package com.callvault.app.ui.screens.connectdrive

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.callvault.app.domain.auth.AuthErrorReason
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProviderImpl
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.usecase.EnableBackupUseCase
import com.callvault.app.ui.components.GoogleCloudConfigFormController
import com.callvault.app.ui.components.PendingClientIdAction
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectDriveViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var dummyContext: Context
    private lateinit var authManager: FakeGoogleAuthManager
    private lateinit var settingsRepository: FakeSettingsRepository
    private lateinit var configProvider: GoogleClientConfigProviderImpl
    private lateinit var viewModel: ConnectDriveViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        dummyContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
        }
        authManager = FakeGoogleAuthManager()
        settingsRepository = FakeSettingsRepository()
        configProvider = GoogleClientConfigProviderImpl(settingsRepository, buildDefaultClientId = "")
        viewModel = ConnectDriveViewModel(
            context = dummyContext,
            googleAuthManager = authManager,
            driveRepository = FakeDriveRepository(),
            settingsRepository = settingsRepository,
            enableBackupUseCase = EnableBackupUseCase(settingsRepository),
            googleClientConfigProvider = configProvider
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state with no Client ID shows setup card without pre-existing errors`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }

        val state = viewModel.uiState.value
        assertThat(state.webClientId).isNull()
        assertThat(state.clientIdSource).isEqualTo(ClientIdSource.NONE)
        assertThat(state.inputText).isEmpty()
        assertThat(state.inputError).isNull()
        assertThat(state.errorMessage).isNull()
        assertThat(state.isSaved).isFalse()
        assertThat(state.hasValidClientId).isFalse()
        assertThat(state.showCloudSetupCard).isTrue()
    }

    @Test
    fun `live validation flags invalid input and clears on empty or valid input`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }

        viewModel.onClientIdInputChange("user@gmail.com")
        assertThat(viewModel.uiState.value.inputError).isEqualTo(GoogleCloudConfigFormController.INVALID_CLIENT_ID_ERROR)

        viewModel.onClientIdInputChange("")
        assertThat(viewModel.uiState.value.inputError).isNull()

        val validId = "123456789012-abc123def.apps.googleusercontent.com"
        viewModel.onClientIdInputChange(validId)
        assertThat(viewModel.uiState.value.inputError).isNull()
    }

    @Test
    fun `pasteClientId strips spaces quotes newlines and trailing characters`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }

        val validId = "123456789012-abc123def.apps.googleusercontent.com"
        viewModel.pasteClientId("  \"123456789012-\r\nabc123def.apps.googleusercontent.com\",; \n ")

        val state = viewModel.uiState.value
        assertThat(state.inputText).isEqualTo(validId)
        assertThat(state.inputError).isNull()
    }

    @Test
    fun `pasting client secret starting with GOCSPX shows secret error and does not save`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }

        viewModel.pasteClientId("  \"GOCSPX-myClientSecretValue123\", ")
        assertThat(viewModel.uiState.value.inputError)
            .isEqualTo(GoogleCloudConfigFormController.CLIENT_SECRET_ERROR)

        viewModel.saveGoogleWebClientId()
        assertThat(settingsRepository.settings.first().googleWebClientId).isNull()
        assertThat(viewModel.uiState.value.isSaved).isFalse()
        assertThat(viewModel.uiState.value.inputError)
            .isEqualTo(GoogleCloudConfigFormController.CLIENT_SECRET_ERROR)
    }

    @Test
    fun `saveGoogleWebClientId persists ID shows saved state then reveals connect flow`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }

        val validId = "123456789012-abc123def.apps.googleusercontent.com"
        viewModel.onClientIdInputChange("  $validId  ")
        viewModel.saveGoogleWebClientId()

        val duringSavedState = viewModel.uiState.value
        assertThat(duringSavedState.isSaved).isTrue()
        assertThat(duringSavedState.webClientId).isEqualTo(validId)
        assertThat(duringSavedState.clientIdSource).isEqualTo(ClientIdSource.USER_ENTERED)
        assertThat(duringSavedState.showCloudSetupCard).isTrue()

        advanceTimeBy(GoogleCloudConfigFormController.SAVED_FEEDBACK_DURATION_MS + 1)
        runCurrent()

        val afterSavedState = viewModel.uiState.value
        assertThat(afterSavedState.isSaved).isFalse()
        assertThat(afterSavedState.hasValidClientId).isTrue()
        assertThat(afterSavedState.showCloudSetupCard).isFalse()
    }

    @Test
    fun `changing ID while connected requires confirmation and runs disconnect before saving`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        val oldId = "111111111111-old123.apps.googleusercontent.com"
        val newId = "222222222222-new456.apps.googleusercontent.com"
        settingsRepository.setGoogleWebClientId(oldId)
        settingsRepository.setGoogleAccountEmail("user@example.com")
        authManager.setAuthState(AuthState.CONNECTED)
        authManager.events.clear()

        viewModel.startEditingClientId()
        viewModel.onClientIdInputChange(newId)
        viewModel.saveGoogleWebClientId()

        assertThat(viewModel.uiState.value.pendingClientIdAction)
            .isEqualTo(PendingClientIdAction.Save(newId))
        assertThat(authManager.disconnectCallCount).isEqualTo(0)
        assertThat(viewModel.uiState.value.webClientId).isEqualTo(oldId)

        viewModel.confirmPendingClientIdAction()
        assertThat(authManager.disconnectCallCount).isEqualTo(1)
        assertThat(authManager.events).containsExactly("disconnect", "setGoogleWebClientId:$newId").inOrder()
        assertThat(viewModel.uiState.value.webClientId).isEqualTo(newId)
        assertThat(viewModel.uiState.value.authState).isEqualTo(AuthState.DISCONNECTED)
        assertThat(viewModel.uiState.value.pendingClientIdAction).isNull()
    }

    @Test
    fun `resetting ID while connected requires confirmation and disconnects before resetting`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        val oldId = "111111111111-old123.apps.googleusercontent.com"
        settingsRepository.setGoogleWebClientId(oldId)
        settingsRepository.setGoogleAccountEmail("user@example.com")
        authManager.setAuthState(AuthState.CONNECTED)
        authManager.events.clear()

        viewModel.resetGoogleWebClientId()
        assertThat(viewModel.uiState.value.pendingClientIdAction).isEqualTo(PendingClientIdAction.Reset)
        assertThat(authManager.disconnectCallCount).isEqualTo(0)

        viewModel.dismissPendingClientIdAction()
        assertThat(viewModel.uiState.value.pendingClientIdAction).isNull()
        assertThat(viewModel.uiState.value.webClientId).isEqualTo(oldId)

        viewModel.resetGoogleWebClientId()
        viewModel.confirmPendingClientIdAction()
        assertThat(authManager.disconnectCallCount).isEqualTo(1)
        assertThat(authManager.events).containsExactly("disconnect", "setGoogleWebClientId:null").inOrder()
        assertThat(viewModel.uiState.value.webClientId).isNull()
        assertThat(viewModel.uiState.value.showCloudSetupCard).isTrue()
    }

    @Test
    fun `edit and reset client ID transitions state cleanly when disconnected`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        val validId = "123456789012-abc123def.apps.googleusercontent.com"
        settingsRepository.setGoogleWebClientId(validId)

        assertThat(viewModel.uiState.value.showCloudSetupCard).isFalse()

        viewModel.startEditingClientId()
        assertThat(viewModel.uiState.value.isEditingClientId).isTrue()
        assertThat(viewModel.uiState.value.inputText).isEqualTo(validId)
        assertThat(viewModel.uiState.value.showCloudSetupCard).isTrue()

        viewModel.cancelEditingClientId()
        assertThat(viewModel.uiState.value.isEditingClientId).isFalse()
        assertThat(viewModel.uiState.value.showCloudSetupCard).isFalse()

        viewModel.resetGoogleWebClientId()
        assertThat(viewModel.uiState.value.webClientId).isNull()
        assertThat(viewModel.uiState.value.clientIdSource).isEqualTo(ClientIdSource.NONE)
        assertThat(viewModel.uiState.value.showCloudSetupCard).isTrue()
    }

    @Test
    fun `startConnectFlow handles SignInResult NotConfigured with friendly text and opens setup card`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        authManager.nextSignInResult = SignInResult.NotConfigured

        viewModel.startConnectFlow(Activity())

        val state = viewModel.uiState.value
        assertThat(state.isConnecting).isFalse()
        assertThat(state.isNotConfigured).isTrue()
        assertThat(state.authErrorReason).isEqualTo(AuthErrorReason.NOT_CONFIGURED)
        assertThat(state.errorMessage).isEqualTo("Add your Web Client ID first.")
        assertThat(state.errorMessage).doesNotContain("local.properties")
        assertThat(state.showCloudSetupCard).isTrue()
    }

    @Test
    fun `full ViewModel state transition empty to invalid to valid to saved to edit to reset`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }

        // 1. Empty initial state
        assertThat(viewModel.uiState.value.inputText).isEmpty()
        assertThat(viewModel.uiState.value.inputError).isNull()
        assertThat(viewModel.uiState.value.hasValidClientId).isFalse()
        assertThat(viewModel.uiState.value.isSaved).isFalse()
        assertThat(viewModel.uiState.value.showCloudSetupCard).isTrue()

        // 2. Typing invalid ID
        viewModel.onClientIdInputChange("not-a-valid-id")
        assertThat(viewModel.uiState.value.inputError).isEqualTo(GoogleCloudConfigFormController.INVALID_CLIENT_ID_ERROR)
        viewModel.saveGoogleWebClientId()
        assertThat(viewModel.uiState.value.isSaved).isFalse()
        assertThat(viewModel.uiState.value.webClientId).isNull()

        // 3. Typing valid ID
        val firstId = "123456789012-first123.apps.googleusercontent.com"
        viewModel.onClientIdInputChange(firstId)
        assertThat(viewModel.uiState.value.inputError).isNull()

        // 4. Saved state -> collapses to configured
        viewModel.saveGoogleWebClientId()
        assertThat(viewModel.uiState.value.isSaved).isTrue()
        assertThat(viewModel.uiState.value.webClientId).isEqualTo(firstId)
        assertThat(viewModel.uiState.value.clientIdSource).isEqualTo(ClientIdSource.USER_ENTERED)
        advanceTimeBy(GoogleCloudConfigFormController.SAVED_FEEDBACK_DURATION_MS + 1)
        runCurrent()
        assertThat(viewModel.uiState.value.isSaved).isFalse()
        assertThat(viewModel.uiState.value.showCloudSetupCard).isFalse()

        // 5. Edit -> save updated ID
        val secondId = "987654321098-second456.apps.googleusercontent.com"
        viewModel.startEditingClientId()
        assertThat(viewModel.uiState.value.isEditingClientId).isTrue()
        assertThat(viewModel.uiState.value.inputText).isEqualTo(firstId)
        viewModel.onClientIdInputChange(secondId)
        viewModel.saveGoogleWebClientId()
        advanceTimeBy(GoogleCloudConfigFormController.SAVED_FEEDBACK_DURATION_MS + 1)
        runCurrent()
        assertThat(viewModel.uiState.value.webClientId).isEqualTo(secondId)
        assertThat(viewModel.uiState.value.isEditingClientId).isFalse()

        // 6. Reset -> back to unconfigured setup card
        viewModel.resetGoogleWebClientId()
        assertThat(viewModel.uiState.value.webClientId).isNull()
        assertThat(viewModel.uiState.value.clientIdSource).isEqualTo(ClientIdSource.NONE)
        assertThat(viewModel.uiState.value.showCloudSetupCard).isTrue()
    }

    @Test
    fun `typing GOCSPX client secret directly triggers secret error and blocks save`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }

        viewModel.onClientIdInputChange("GOCSPX-typedSecret999")
        assertThat(viewModel.uiState.value.inputError)
            .isEqualTo(GoogleCloudConfigFormController.CLIENT_SECRET_ERROR)

        viewModel.saveGoogleWebClientId()
        assertThat(viewModel.uiState.value.webClientId).isNull()
        assertThat(viewModel.uiState.value.isSaved).isFalse()
    }

    @Test
    fun `startConnectFlow exposes mapped reason and redacted details for sign-in error`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        settingsRepository.setGoogleWebClientId("123456789012-abc123def.apps.googleusercontent.com")
        authManager.nextSignInResult = SignInResult.Error(
            message = "No internet. Try again.",
            reason = AuthErrorReason.NETWORK_ERROR,
            technicalDetails = "Exception: IOException"
        )

        viewModel.startConnectFlow(Activity())

        val state = viewModel.uiState.value
        assertThat(state.authErrorReason).isEqualTo(AuthErrorReason.NETWORK_ERROR)
        assertThat(state.errorMessage).isEqualTo("No internet. Try again.")
        assertThat(state.errorDetails).isEqualTo("Exception: IOException")
        assertThat(state.showCloudSetupCard).isFalse()
    }

    @Test
    fun `startConnectFlow exposes developer error and authorization error reasons`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        settingsRepository.setGoogleWebClientId("123456789012-abc123def.apps.googleusercontent.com")
        authManager.nextSignInResult = SignInResult.Error(
            message = "Google doesn't recognise this app.",
            reason = AuthErrorReason.DEVELOPER_ERROR_APP_NOT_RECOGNIZED,
            technicalDetails = "Status code: 10"
        )

        viewModel.startConnectFlow(Activity())
        assertThat(viewModel.uiState.value.authErrorReason)
            .isEqualTo(AuthErrorReason.DEVELOPER_ERROR_APP_NOT_RECOGNIZED)
        assertThat(viewModel.uiState.value.errorDetails).isEqualTo("Status code: 10")

        authManager.nextSignInResult = SignInResult.Success("user@example.com", "token")
        authManager.nextAuthorizationResult = AuthorizationResult.Error(
            message = "Access blocked",
            reason = AuthErrorReason.ACCESS_BLOCKED_CONSENT,
            technicalDetails = "access_denied"
        )

        viewModel.startConnectFlow(Activity())
        assertThat(viewModel.uiState.value.authErrorReason)
            .isEqualTo(AuthErrorReason.ACCESS_BLOCKED_CONSENT)
        assertThat(viewModel.uiState.value.errorMessage).isEqualTo("Access blocked")
    }

    @Test
    fun `startConnectFlow handles SignInResult Cancelled cleanly`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        authManager.nextSignInResult = SignInResult.Cancelled()

        viewModel.startConnectFlow(Activity())

        val state = viewModel.uiState.value
        assertThat(state.isConnecting).isFalse()
        assertThat(state.isNotConfigured).isFalse()
        assertThat(state.errorMessage).isNull()
    }

    @Test
    fun `startConnectFlow handles SignInResult Success and connects Drive and re-enqueues queue when backup enabled`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        settingsRepository.setBackupEnabled(true)
        var enqueueCount = 0
        viewModel.uploadQueueEnqueuer = { enqueueCount++ }
        authManager.nextSignInResult = SignInResult.Success("user@example.com", "token")

        viewModel.startConnectFlow(Activity())

        val state = viewModel.uiState.value
        assertThat(state.isConnecting).isFalse()
        assertThat(state.isNotConfigured).isFalse()
        assertThat(state.errorMessage).isNull()
        assertThat(state.authState).isEqualTo(AuthState.CONNECTED)
        assertThat(enqueueCount).isEqualTo(1)
    }

    @Test
    fun `startConnectFlow when backupDisabled connects Drive without prematurely enqueuing uploads`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        settingsRepository.setBackupEnabled(false)
        var enqueueCount = 0
        viewModel.uploadQueueEnqueuer = { enqueueCount++ }
        authManager.nextSignInResult = SignInResult.Success("user@example.com", "token")

        viewModel.startConnectFlow(Activity())

        assertThat(viewModel.uiState.value.authState).isEqualTo(AuthState.CONNECTED)
        assertThat(enqueueCount).isEqualTo(0)
    }

    @Test
    fun `startConnectFlow when EXPIRED tries silent re-auth first before interactive sign-in`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.uiState.collect {} }
        var enqueueCount = 0
        viewModel.uploadQueueEnqueuer = { enqueueCount++ }
        settingsRepository.setGoogleAccountEmail("user@example.com")
        settingsRepository.setBackupEnabled(true)
        authManager.setAuthState(AuthState.EXPIRED)
        authManager.nextSilentTokenResult = SilentTokenResult.Token("silent_tok")

        viewModel.startConnectFlow(Activity())

        assertThat(viewModel.uiState.value.authState).isEqualTo(AuthState.CONNECTED)
        assertThat(enqueueCount).isEqualTo(1)
        assertThat(authManager.signInCalls).isEqualTo(0)
    }

    private inner class FakeGoogleAuthManager : GoogleAuthManager {
        private val _authState = MutableStateFlow(AuthState.DISCONNECTED)
        override val authState: StateFlow<AuthState> = _authState.asStateFlow()
        var nextSignInResult: SignInResult = SignInResult.Cancelled()
        var nextAuthorizationResult: AuthorizationResult = AuthorizationResult.Authorized("access_token")
        var nextSilentTokenResult: SilentTokenResult = SilentTokenResult.NeedsConsent()
        var signInCalls = 0
        var disconnectCallCount = 0
        val events = mutableListOf<String>()

        override suspend fun signInWithGoogle(activity: Activity): SignInResult {
            signInCalls++
            return nextSignInResult
        }
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult =
            nextAuthorizationResult
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = nextSilentTokenResult
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _authState.value = state }
        override suspend fun disconnect(context: Context) {
            disconnectCallCount++
            events.add("disconnect")
            settingsRepository.setGoogleAccountEmail(null)
            settingsRepository.setBackupEnabled(false)
            _authState.value = AuthState.DISCONNECTED
        }
    }

    private class FakeDriveRepository : DriveRepository {
        override suspend fun ensureBackupFolder(accessToken: String): Result<String> = Result.success("folder_id")
        override suspend fun findFileByName(accessToken: String, folderId: String, filename: String): Result<DriveFileMetadata?> =
            Result.success(null)
        override suspend fun uploadFileMultipart(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("id", filename, fileSize))
        override suspend fun uploadFileResumable(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            existingSessionUri: String?,
            onSessionInitiated: suspend (sessionUri: String) -> Unit,
            onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("id", filename, fileSize))
    }

    private inner class FakeSettingsRepository : SettingsRepository {
        private val _flow = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = _flow.asStateFlow()

        override suspend fun setGoogleAccountEmail(email: String?) { _flow.value = _flow.value.copy(googleAccountEmail = email) }
        override suspend fun setBackupEnabled(enabled: Boolean) { _flow.value = _flow.value.copy(backupEnabled = enabled) }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) {}
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setDriveFolderId(folderId: String?) {}
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {}
        override suspend fun setNotifyNewRecordings(notify: Boolean) {}
        override suspend fun setNotifyDetected(notify: Boolean) {}
        override suspend fun setNotifyStarted(notify: Boolean) {}
        override suspend fun setNotifyCompleted(notify: Boolean) {}
        override suspend fun setNotifyFailed(notify: Boolean) {}
        override suspend fun setFlagSecureEnabled(enabled: Boolean) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {}
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {
            val cleaned = id?.trim()?.takeIf { it.isNotEmpty() }
            authManager.events.add("setGoogleWebClientId:$cleaned")
            _flow.value = _flow.value.copy(googleWebClientId = cleaned)
        }
    }
}
