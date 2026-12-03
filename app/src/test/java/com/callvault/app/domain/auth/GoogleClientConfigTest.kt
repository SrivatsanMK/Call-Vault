package com.callvault.app.domain.auth

import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Test

class GoogleClientConfigTest {

    // -------------------------------------------------------------------------
    // GoogleClientIdValidator tests
    // -------------------------------------------------------------------------

    @Test
    fun `validator accepts valid Google Web Client IDs`() {
        assertThat(GoogleClientIdValidator.isValid("123456789012-abcdef1234567890.apps.googleusercontent.com")).isTrue()
        assertThat(GoogleClientIdValidator.isValid("1-a.apps.googleusercontent.com")).isTrue()
        assertThat(GoogleClientIdValidator.isValid("9876543210-0123456789abcdef.apps.googleusercontent.com")).isTrue()
    }

    @Test
    fun `validator trims leading and trailing spaces before validating`() {
        assertThat(GoogleClientIdValidator.isValid("  123456789012-abc123def.apps.googleusercontent.com  ")).isTrue()
        assertThat(GoogleClientIdValidator.isValid("\t12345-xyz789.apps.googleusercontent.com\n")).isTrue()
    }

    @Test
    fun `validator rejects spaces inside client ID`() {
        assertThat(GoogleClientIdValidator.isValid("12345 678-abc123.apps.googleusercontent.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("12345-abc 123.apps.googleusercontent.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("12345-abc123 .apps.googleusercontent.com")).isFalse()
    }

    @Test
    fun `validator rejects wrong domain`() {
        assertThat(GoogleClientIdValidator.isValid("123456-abc123.apps.example.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("123456-abc123.googleusercontent.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("123456-abc123.apps.googleusercontent.org")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("123456-abc123")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("https://123456-abc123.apps.googleusercontent.com")).isFalse()
    }

    @Test
    fun `validator rejects empty and whitespace-only strings`() {
        assertThat(GoogleClientIdValidator.isValid("")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("   ")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("\t\n")).isFalse()
    }

    @Test
    fun `validator rejects uppercase letters`() {
        assertThat(GoogleClientIdValidator.isValid("123456-ABC123.apps.googleusercontent.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("123456-abc123.APPS.GOOGLEUSERCONTENT.COM")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("123456-abcDEF.apps.googleusercontent.com")).isFalse()
    }

    @Test
    fun `validator rejects an email pasted by mistake`() {
        assertThat(GoogleClientIdValidator.isValid("user@gmail.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("123456-abc123@apps.googleusercontent.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("service-account@project.iam.gserviceaccount.com")).isFalse()
    }

    @Test
    fun `validator rejects non-numeric prefix or missing hyphen`() {
        assertThat(GoogleClientIdValidator.isValid("abc-def123.apps.googleusercontent.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("123456abcdef.apps.googleusercontent.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("-abcdef.apps.googleusercontent.com")).isFalse()
        assertThat(GoogleClientIdValidator.isValid("123456-.apps.googleusercontent.com")).isFalse()
    }

    @Test
    fun `mask formats client ID showing prefix and suffix`() {
        assertThat(GoogleClientIdValidator.mask("123456789012-abc123.apps.googleusercontent.com"))
            .isEqualTo("1234…com")
        assertThat(GoogleClientIdValidator.mask("  123456789012-abc123.apps.googleusercontent.com  "))
            .isEqualTo("1234…com")
        assertThat(GoogleClientIdValidator.mask("short")).isEqualTo("••••")
    }

    // -------------------------------------------------------------------------
    // GoogleClientConfigProvider resolution order tests (user > build > none)
    // -------------------------------------------------------------------------

    @Test
    fun `provider prefers valid user-entered ID over build default`() = runTest {
        val userId = "111222333444-userentered123.apps.googleusercontent.com"
        val buildId = "999888777666-builddefault456.apps.googleusercontent.com"
        val repo = FakeSettingsRepository(AppSettings(googleWebClientId = "  $userId  "))
        val provider = GoogleClientConfigProviderImpl(repo, buildDefaultClientId = buildId)

        assertThat(provider.getWebClientId()).isEqualTo(userId)
        assertThat(provider.webClientIdFlow.first()).isEqualTo(userId)
        assertThat(provider.source()).isEqualTo(ClientIdSource.USER_ENTERED)
    }

    @Test
    fun `provider falls back to build default when user ID is null or blank`() = runTest {
        val buildId = "999888777666-builddefault456.apps.googleusercontent.com"
        val repo = FakeSettingsRepository(AppSettings(googleWebClientId = null))
        val provider = GoogleClientConfigProviderImpl(repo, buildDefaultClientId = buildId)

        assertThat(provider.getWebClientId()).isEqualTo(buildId)
        assertThat(provider.webClientIdFlow.first()).isEqualTo(buildId)
        assertThat(provider.source()).isEqualTo(ClientIdSource.BUILD_DEFAULT)

        repo.setGoogleWebClientId("   ")
        assertThat(provider.getWebClientId()).isEqualTo(buildId)
        assertThat(provider.source()).isEqualTo(ClientIdSource.BUILD_DEFAULT)
    }

    @Test
    fun `provider falls back to build default when user ID is invalid`() = runTest {
        val buildId = "999888777666-builddefault456.apps.googleusercontent.com"
        val repo = FakeSettingsRepository(AppSettings(googleWebClientId = "user@gmail.com"))
        val provider = GoogleClientConfigProviderImpl(repo, buildDefaultClientId = buildId)

        assertThat(provider.getWebClientId()).isEqualTo(buildId)
        assertThat(provider.webClientIdFlow.first()).isEqualTo(buildId)
        assertThat(provider.source()).isEqualTo(ClientIdSource.BUILD_DEFAULT)
    }

    @Test
    fun `provider returns null and NONE when both user ID and build default are missing`() = runTest {
        val repo = FakeSettingsRepository(AppSettings(googleWebClientId = null))
        val provider = GoogleClientConfigProviderImpl(repo, buildDefaultClientId = "   ")

        assertThat(provider.getWebClientId()).isNull()
        assertThat(provider.webClientIdFlow.first()).isNull()
        assertThat(provider.source()).isEqualTo(ClientIdSource.NONE)
    }

    @Test
    fun `provider returns null and NONE when user ID is invalid and build default is empty`() = runTest {
        val repo = FakeSettingsRepository(AppSettings(googleWebClientId = "invalid-client-id"))
        val provider = GoogleClientConfigProviderImpl(repo, buildDefaultClientId = "")

        assertThat(provider.getWebClientId()).isNull()
        assertThat(provider.webClientIdFlow.first()).isNull()
        assertThat(provider.source()).isEqualTo(ClientIdSource.NONE)
    }

    @Test
    fun `provider updates dynamically when user Web Client ID is set and cleared`() = runTest {
        val buildId = "999888777666-builddefault456.apps.googleusercontent.com"
        val userId = "111222333444-dynamic789.apps.googleusercontent.com"
        val repo = FakeSettingsRepository(AppSettings())
        val provider = GoogleClientConfigProviderImpl(repo, buildDefaultClientId = buildId)

        assertThat(provider.source()).isEqualTo(ClientIdSource.BUILD_DEFAULT)
        assertThat(provider.getWebClientId()).isEqualTo(buildId)

        repo.setGoogleWebClientId(userId)
        assertThat(provider.source()).isEqualTo(ClientIdSource.USER_ENTERED)
        assertThat(provider.getWebClientId()).isEqualTo(userId)
        assertThat(provider.webClientIdFlow.first()).isEqualTo(userId)

        repo.setGoogleWebClientId(null)
        assertThat(provider.source()).isEqualTo(ClientIdSource.BUILD_DEFAULT)
        assertThat(provider.getWebClientId()).isEqualTo(buildId)
        assertThat(provider.webClientIdFlow.first()).isEqualTo(buildId)
    }

    @Test
    fun `resolveSource resolves USER_ENTERED, BUILD_DEFAULT, and NONE asynchronously`() = runTest {
        val buildId = "999888777666-builddefault456.apps.googleusercontent.com"
        val userId = "111222333444-suspendcheck.apps.googleusercontent.com"
        val repo = FakeSettingsRepository(AppSettings(googleWebClientId = null))

        val withBuild = GoogleClientConfigProviderImpl(repo, buildDefaultClientId = buildId)
        assertThat(withBuild.resolveSource()).isEqualTo(ClientIdSource.BUILD_DEFAULT)

        repo.setGoogleWebClientId(userId)
        assertThat(withBuild.resolveSource()).isEqualTo(ClientIdSource.USER_ENTERED)

        val noBuild = GoogleClientConfigProviderImpl(FakeSettingsRepository(AppSettings()), buildDefaultClientId = "")
        assertThat(noBuild.resolveSource()).isEqualTo(ClientIdSource.NONE)
    }

    @Test
    fun `source reflects cached updates from cold non-StateFlow settings flow`() = runTest {
        val buildId = "999888777666-builddefault456.apps.googleusercontent.com"
        val userId = "111222333444-coldflow789.apps.googleusercontent.com"
        val upstream = MutableSharedFlow<AppSettings>(replay = 1)
        upstream.tryEmit(AppSettings(googleWebClientId = null))

        val coldRepo = object : SettingsRepository by FakeSettingsRepository(AppSettings()) {
            override val settings: Flow<AppSettings> = upstream.map { it }
        }
        val provider = GoogleClientConfigProviderImpl(coldRepo, buildDefaultClientId = buildId)

        assertThat(provider.source()).isEqualTo(ClientIdSource.BUILD_DEFAULT)

        upstream.tryEmit(AppSettings(googleWebClientId = userId))
        assertThat(provider.source()).isEqualTo(ClientIdSource.USER_ENTERED)
        assertThat(provider.resolveSource()).isEqualTo(ClientIdSource.USER_ENTERED)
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
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {}
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {
            _flow.value = _flow.value.copy(googleWebClientId = id)
        }
    }
}
