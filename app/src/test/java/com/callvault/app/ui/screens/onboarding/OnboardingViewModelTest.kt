package com.callvault.app.ui.screens.onboarding

import com.callvault.app.domain.auth.GoogleClientConfigProviderImpl
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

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
    fun `hasValidClientId is false when missing and true when configured`() = runTest {
        val repo = FakeSettingsRepository(AppSettings())
        val provider = GoogleClientConfigProviderImpl(repo, buildDefaultClientId = "")
        val vm = OnboardingViewModel(repo, provider)

        assertThat(vm.hasValidClientId.value).isFalse()

        repo.setGoogleWebClientId("123456789012-abc123.apps.googleusercontent.com")
        assertThat(vm.hasValidClientId.value).isTrue()
    }

    @Test
    fun `hasValidClientId is true when build default is configured`() = runTest {
        val repo = FakeSettingsRepository(AppSettings())
        val provider = GoogleClientConfigProviderImpl(
            repo,
            buildDefaultClientId = "999888777666-default123.apps.googleusercontent.com"
        )
        val vm = OnboardingViewModel(repo, provider)

        assertThat(vm.hasValidClientId.value).isTrue()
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
        override suspend fun setOnboardingCompleted(completed: Boolean) {
            _flow.value = _flow.value.copy(onboardingCompleted = completed)
        }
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
            _flow.value = _flow.value.copy(googleWebClientId = id)
        }
    }
}
