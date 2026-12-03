package com.callvault.app

import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `cold start with biometric lock enabled starts locked and blocks screenshots`() = runTest {
        val repo = FakeSettingsRepository(AppSettings(biometricLockEnabled = true, flagSecureEnabled = false))
        val vm = MainViewModel(repo)
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        val state = vm.uiState.value
        assertThat(state.isLocked).isTrue()
        assertThat(state.shouldBlockScreenshots).isTrue()
        assertThat(state.shouldAutoPrompt).isTrue()
    }

    @Test
    fun `cold start with biometric lock disabled remains unlocked`() = runTest {
        val repo = FakeSettingsRepository(AppSettings(biometricLockEnabled = false))
        val vm = MainViewModel(repo)
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        val state = vm.uiState.value
        assertThat(state.isLocked).isFalse()
        assertThat(state.shouldBlockScreenshots).isFalse()
        assertThat(state.shouldAutoPrompt).isFalse()
    }

    @Test
    fun `cancelling biometric prompt does not loop auto prompt while staying locked`() = runTest {
        val repo = FakeSettingsRepository(AppSettings(biometricLockEnabled = true))
        val vm = MainViewModel(repo)
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        assertThat(vm.uiState.value.shouldAutoPrompt).isTrue()
        vm.onBiometricPromptLaunched()

        assertThat(vm.uiState.value.isLocked).isTrue()
        assertThat(vm.uiState.value.shouldAutoPrompt).isFalse()
        assertThat(vm.uiState.value.shouldBlockScreenshots).isTrue()
    }

    @Test
    fun `app returning from background within 30s stays unlocked`() = runTest {
        var now = 1_000L
        val repo = FakeSettingsRepository(AppSettings(biometricLockEnabled = true))
        val vm = MainViewModel(repo).apply { elapsedRealtimeProvider = { now } }
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        vm.setBiometricAuthenticated(true)
        assertThat(vm.uiState.value.isLocked).isFalse()

        vm.onAppBackgrounded()
        now += MainViewModel.RELOCK_BACKGROUND_TIMEOUT_MS
        vm.onAppForegrounded()

        assertThat(vm.uiState.value.isLocked).isFalse()
        assertThat(vm.uiState.value.shouldBlockScreenshots).isFalse()
    }

    @Test
    fun `app returning from background after more than 30s re-locks and blocks screenshots`() = runTest {
        var now = 1_000L
        val repo = FakeSettingsRepository(AppSettings(biometricLockEnabled = true, flagSecureEnabled = false))
        val vm = MainViewModel(repo).apply { elapsedRealtimeProvider = { now } }
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        vm.setBiometricAuthenticated(true)
        assertThat(vm.uiState.value.isLocked).isFalse()
        assertThat(vm.uiState.value.shouldBlockScreenshots).isFalse()

        vm.onAppBackgrounded()
        now += MainViewModel.RELOCK_BACKGROUND_TIMEOUT_MS + 1L
        vm.onAppForegrounded()

        assertThat(vm.uiState.value.isLocked).isTrue()
        assertThat(vm.uiState.value.shouldBlockScreenshots).isTrue()
        assertThat(vm.uiState.value.shouldAutoPrompt).isTrue()
    }

    @Test
    fun `unloaded MainUiState blocks screenshots and OS credential removal unlocks safely`() = runTest {
        val unloaded = MainUiState()
        assertThat(unloaded.isSettingsLoaded).isFalse()
        assertThat(unloaded.shouldBlockScreenshots).isTrue()

        val repo = FakeSettingsRepository(AppSettings(biometricLockEnabled = true, flagSecureEnabled = false))
        val vm = MainViewModel(repo)
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        assertThat(vm.uiState.value.isSettingsLoaded).isTrue()
        assertThat(vm.uiState.value.isLocked).isTrue()

        vm.unlockAfterOsCredentialRemoval()
        assertThat(vm.uiState.value.isLocked).isFalse()
        assertThat(vm.uiState.value.biometricLockEnabled).isFalse()
        assertThat(vm.uiState.value.shouldBlockScreenshots).isFalse()
    }

    private class FakeSettingsRepository(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()

        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) {}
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
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {
            _flow.value = _flow.value.copy(biometricLockEnabled = enabled)
        }
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {}
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {}
    }
}
