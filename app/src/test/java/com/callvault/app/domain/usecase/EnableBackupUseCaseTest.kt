package com.callvault.app.domain.usecase

import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

class EnableBackupUseCaseTest {

    private lateinit var fakeSettingsRepo: FakeSettingsRepository
    private lateinit var useCase: EnableBackupUseCase

    @Before
    fun setUp() {
        fakeSettingsRepo = FakeSettingsRepository()
        useCase = EnableBackupUseCase(fakeSettingsRepo)
    }

    @Test
    fun `cannot enable backup when Drive is not connected`() = runTest {
        fakeSettingsRepo.updateSettings {
            it.copy(
                googleAccountEmail = null,
                selectedFolderUri = "content://folder"
            )
        }

        val result = useCase()

        assertThat(result).isFalse()
        assertThat(fakeSettingsRepo.currentSettings.backupEnabled).isFalse()
    }

    @Test
    fun `cannot enable backup when folder is not selected`() = runTest {
        fakeSettingsRepo.updateSettings {
            it.copy(
                googleAccountEmail = "user@example.com",
                selectedFolderUri = null
            )
        }

        val result = useCase()

        assertThat(result).isFalse()
        assertThat(fakeSettingsRepo.currentSettings.backupEnabled).isFalse()
    }

    @Test
    fun `cannot enable backup when neither Drive nor folder are configured`() = runTest {
        fakeSettingsRepo.updateSettings {
            it.copy(
                googleAccountEmail = null,
                selectedFolderUri = null
            )
        }

        val result = useCase()

        assertThat(result).isFalse()
        assertThat(fakeSettingsRepo.currentSettings.backupEnabled).isFalse()
    }

    @Test
    fun `successfully enables backup when both Drive connected and folder selected`() = runTest {
        fakeSettingsRepo.updateSettings {
            it.copy(
                googleAccountEmail = "user@example.com",
                selectedFolderUri = "content://folder",
                backupEnabled = false,
                backupFirstEnabledTimestamp = 0L
            )
        }

        val testTimestamp = 1_700_000_000_000L
        val result = useCase(testTimestamp)

        assertThat(result).isTrue()
        assertThat(fakeSettingsRepo.currentSettings.backupEnabled).isTrue()
        assertThat(fakeSettingsRepo.currentSettings.backupFirstEnabledTimestamp).isEqualTo(testTimestamp)
    }

    @Test
    fun `does not overwrite existing backupFirstEnabledTimestamp when re-enabling`() = runTest {
        val initialTimestamp = 1_650_000_000_000L
        fakeSettingsRepo.updateSettings {
            it.copy(
                googleAccountEmail = "user@example.com",
                selectedFolderUri = "content://folder",
                backupEnabled = false,
                backupFirstEnabledTimestamp = initialTimestamp
            )
        }

        val laterTimestamp = 1_700_000_000_000L
        val result = useCase(laterTimestamp)

        assertThat(result).isTrue()
        assertThat(fakeSettingsRepo.currentSettings.backupEnabled).isTrue()
        // Must preserve the original timestamp
        assertThat(fakeSettingsRepo.currentSettings.backupFirstEnabledTimestamp).isEqualTo(initialTimestamp)
    }

    private class FakeSettingsRepository : SettingsRepository {
        private val _settingsFlow = MutableStateFlow(
            AppSettings(
                googleAccountEmail = null,
                backupEnabled = false,
                selectedFolderUri = null,
                selectedFolderDisplayName = null,
                wifiOnly = true,
                notificationsEnabled = true,
                themeMode = ThemePreference.SYSTEM,
                onboardingCompleted = false,
                driveFolderId = null,
                maskFilenames = true,
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = 0L,
                notifyNewRecordings = false
            )
        )

        override val settings: Flow<AppSettings> = _settingsFlow.asStateFlow()
        val currentSettings: AppSettings get() = _settingsFlow.value

        fun updateSettings(transform: (AppSettings) -> AppSettings) {
            _settingsFlow.value = transform(_settingsFlow.value)
        }

        override suspend fun setGoogleAccountEmail(email: String?) {
            updateSettings { it.copy(googleAccountEmail = email) }
        }

        override suspend fun setBackupEnabled(enabled: Boolean) {
            updateSettings { it.copy(backupEnabled = enabled) }
        }

        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {
            updateSettings { it.copy(selectedFolderUri = uri, selectedFolderDisplayName = displayName) }
        }

        override suspend fun setWifiOnly(wifiOnly: Boolean) {
            updateSettings { it.copy(wifiOnly = wifiOnly) }
        }

        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setDriveFolderId(folderId: String?) {}
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {
            updateSettings { it.copy(backupExistingRecordings = includeExisting) }
        }
        override suspend fun setNotifyNewRecordings(notify: Boolean) {}
        override suspend fun setNotifyDetected(notify: Boolean) {}
        override suspend fun setNotifyStarted(notify: Boolean) {}
        override suspend fun setNotifyCompleted(notify: Boolean) {}
        override suspend fun setNotifyFailed(notify: Boolean) {}
        override suspend fun setFlagSecureEnabled(enabled: Boolean) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}

        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {
            updateSettings {
                if (it.backupFirstEnabledTimestamp == 0L) {
                    it.copy(backupFirstEnabledTimestamp = timestamp)
                } else {
                    it
                }
            }
        }

        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {}
    }
}
