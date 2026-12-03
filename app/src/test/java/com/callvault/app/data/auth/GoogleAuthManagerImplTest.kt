package com.callvault.app.data.auth

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import com.callvault.app.data.security.CryptoManager
import com.callvault.app.domain.auth.AuthErrorReason
import com.callvault.app.domain.auth.AuthFailureCategory
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.auth.GoogleClientConfigProvider
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GoogleAuthManagerImplTest {

    private lateinit var dummyContext: Context
    private lateinit var settingsRepo: FakeSettingsRepository
    private lateinit var cryptoManager: CryptoManager
    private lateinit var notificationHelper: NotificationHelper
    private lateinit var configProvider: GoogleClientConfigProvider
    private lateinit var authClient: AuthorizationClient
    private var nowMillis = 1_700_000_000_000L

    @Before
    fun setUp() {
        dummyContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
        }
        settingsRepo = FakeSettingsRepository(
            AppSettings(googleAccountEmail = "secret.user@gmail.com")
        )
        cryptoManager = mockk(relaxed = true) {
            every { encrypt(any()) } answers { firstArg() }
            every { decrypt(any()) } answers { firstArg() }
        }
        notificationHelper = mockk(relaxed = true)
        configProvider = object : GoogleClientConfigProvider {
            override suspend fun getWebClientId(): String? = null
            override val webClientIdFlow: Flow<String?> = flowOf(null)
            override fun source(): ClientIdSource = ClientIdSource.NONE
        }
        authClient = mockk()
        nowMillis = 1_700_000_000_000L
    }

    private fun createManager(initialAuthState: AuthState = AuthState.CONNECTED): GoogleAuthManagerImpl {
        return GoogleAuthManagerImpl(
            appContext = dummyContext,
            settingsRepository = settingsRepo,
            cryptoManager = cryptoManager,
            notificationHelper = notificationHelper,
            googleClientConfigProvider = configProvider
        ).apply {
            authorizationClientProvider = { authClient }
            currentTimeMillisProvider = { nowMillis }
            setAuthState(initialAuthState)
        }
    }

    @Test
    fun `signInWithGoogle returns NotConfigured when client config provider returns null`() = runTest {
        val authManager = GoogleAuthManagerImpl(
            appContext = dummyContext,
            settingsRepository = settingsRepo,
            cryptoManager = cryptoManager,
            notificationHelper = notificationHelper,
            googleClientConfigProvider = configProvider
        )

        val result = authManager.signInWithGoogle(Activity())

        assertThat(result).isEqualTo(SignInResult.NotConfigured)
    }

    @Test
    fun `signInWithGoogle returns NotConfigured when client config provider returns blank`() = runTest {
        val blankConfigProvider = object : GoogleClientConfigProvider {
            override suspend fun getWebClientId(): String? = "   "
            override val webClientIdFlow: Flow<String?> = flowOf("   ")
            override fun source(): ClientIdSource = ClientIdSource.NONE
        }

        val authManager = GoogleAuthManagerImpl(
            appContext = dummyContext,
            settingsRepository = settingsRepo,
            cryptoManager = cryptoManager,
            notificationHelper = notificationHelper,
            googleClientConfigProvider = blankConfigProvider
        )

        val result = authManager.signInWithGoogle(Activity())

        assertThat(result).isEqualTo(SignInResult.NotConfigured)
    }

    @Test
    fun `signInWithGoogle and requestDriveAuthorization return PLAY_SERVICES_UNAVAILABLE when GMS missing`() = runTest {
        val validConfigProvider = object : GoogleClientConfigProvider {
            override suspend fun getWebClientId(): String? =
                "123456789012-valid123.apps.googleusercontent.com"
            override val webClientIdFlow: Flow<String?> = flowOf(
                "123456789012-valid123.apps.googleusercontent.com"
            )
            override fun source(): ClientIdSource = ClientIdSource.BUILD_DEFAULT
        }
        val authManager = GoogleAuthManagerImpl(
            appContext = dummyContext,
            settingsRepository = settingsRepo,
            cryptoManager = cryptoManager,
            notificationHelper = notificationHelper,
            googleClientConfigProvider = validConfigProvider
        ).apply {
            playServicesAvailabilityChecker = { ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED }
        }

        val signInRes = authManager.signInWithGoogle(Activity())
        assertThat(signInRes).isInstanceOf(SignInResult.Error::class.java)
        val signInErr = signInRes as SignInResult.Error
        assertThat(signInErr.reason).isEqualTo(AuthErrorReason.PLAY_SERVICES_UNAVAILABLE)
        assertThat(signInErr.message).contains("update")

        val authRes = authManager.requestDriveAuthorization(Activity(), "user@example.com")
        assertThat(authRes).isInstanceOf(com.callvault.app.domain.auth.AuthorizationResult.Error::class.java)
        val authErr = authRes as com.callvault.app.domain.auth.AuthorizationResult.Error
        assertThat(authErr.reason).isEqualTo(AuthErrorReason.PLAY_SERVICES_UNAVAILABLE)
    }

    @Test
    fun `requestDriveAuthorization uses BUILD_DEFAULT consumer error messaging when DEVELOPER_ERROR occurs`() = runTest {
        val buildDefaultProvider = object : GoogleClientConfigProvider {
            override suspend fun getWebClientId(): String? =
                "123456789012-valid123.apps.googleusercontent.com"
            override val webClientIdFlow: Flow<String?> = flowOf(
                "123456789012-valid123.apps.googleusercontent.com"
            )
            override fun source(): ClientIdSource = ClientIdSource.BUILD_DEFAULT
        }
        every { authClient.authorize(any<AuthorizationRequest>()) } returns
            Tasks.forException(ApiException(Status(CommonStatusCodes.DEVELOPER_ERROR, "10: mismatch")))

        val authManager = GoogleAuthManagerImpl(
            appContext = dummyContext,
            settingsRepository = settingsRepo,
            cryptoManager = cryptoManager,
            notificationHelper = notificationHelper,
            googleClientConfigProvider = buildDefaultProvider
        ).apply {
            authorizationClientProvider = { authClient }
            playServicesAvailabilityChecker = { ConnectionResult.SUCCESS }
        }

        val res = authManager.requestDriveAuthorization(Activity(), "user@example.com")
        assertThat(res).isInstanceOf(com.callvault.app.domain.auth.AuthorizationResult.Error::class.java)
        val err = res as com.callvault.app.domain.auth.AuthorizationResult.Error
        assertThat(err.reason).isEqualTo(AuthErrorReason.DEVELOPER_ERROR_APP_NOT_RECOGNIZED)
        assertThat(err.message).doesNotContain("Android OAuth client")
        assertThat(err.message).contains("app publisher")
    }

    @Test
    fun `ExecutionException wrapping ApiException NETWORK_ERROR leaves AuthState unchanged and does not notify`() = runTest {
        val authManager = createManager(AuthState.CONNECTED)
        val apiException = ApiException(Status(CommonStatusCodes.NETWORK_ERROR, "secret.user@gmail.com failed"))
        val wrapped = ExecutionException("outer", apiException)
        every { authClient.authorize(any<AuthorizationRequest>()) } returns Tasks.forException(wrapped)

        val result = authManager.getSilentAccessToken(dummyContext)

        assertThat(result).isInstanceOf(SilentTokenResult.NetworkError::class.java)
        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)
        assertThat(authManager.diagnostics.value.lastFailureCategory).isEqualTo(AuthFailureCategory.TRANSIENT)
        verify(exactly = 0) { notificationHelper.showAuthRequired() }
        verify(exactly = 0) { notificationHelper.showAttentionNeeded(any(), any()) }
    }

    @Test
    fun `ExecutionException wrapping TimeoutException leaves AuthState unchanged and does not notify`() = runTest {
        val authManager = createManager(AuthState.CONNECTED)
        val nested = ExecutionException(ExecutionException(TimeoutException("timed out")))
        every { authClient.authorize(any<AuthorizationRequest>()) } returns Tasks.forException(nested)

        val result = authManager.getSilentAccessToken(dummyContext)

        assertThat(result).isInstanceOf(SilentTokenResult.NetworkError::class.java)
        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)
        assertThat(authManager.diagnostics.value.lastFailureCategory).isEqualTo(AuthFailureCategory.TRANSIENT)
        verify(exactly = 0) { notificationHelper.showAuthRequired() }
        verify(exactly = 0) { notificationHelper.showAttentionNeeded(any(), any()) }
    }

    @Test
    fun `other transient errors and unknown exceptions leave AuthState unchanged and log without message text or PII`() = runTest {
        val authManager = createManager(AuthState.CONNECTED)
        val transientThrowables = listOf(
            InterruptedException("user=secret.user@gmail.com"),
            IOException("ya29.secret_token_value socket closed"),
            SecurityException("Play Services busy token=abc"),
            ApiException(Status(CommonStatusCodes.TIMEOUT, "sensitive message")),
            ApiException(Status(CommonStatusCodes.INTERNAL_ERROR, "sensitive message")),
            ApiException(Status(CommonStatusCodes.API_NOT_CONNECTED, "sensitive message")),
            ApiException(Status(CommonStatusCodes.DEVELOPER_ERROR, "sensitive message")),
            IllegalStateException("unexpected message text secret.user@gmail.com")
        )

        val capturedLogs = mutableListOf<String>()
        val previousPrinter = RedactingLogger.printer
        RedactingLogger.printer = object : RedactingLogger.LogPrinter {
            override fun print(priority: Int, tag: String, message: String, throwable: Throwable?) {
                if (tag == "GoogleAuthManager") capturedLogs.add(message)
            }
        }

        try {
            for (t in transientThrowables) {
                every { authClient.authorize(any<AuthorizationRequest>()) } returns Tasks.forException(t)
                val result = authManager.getSilentAccessToken(dummyContext)
                assertThat(result).isInstanceOf(SilentTokenResult.NetworkError::class.java)
                assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)
            }
        } finally {
            RedactingLogger.printer = previousPrinter
        }

        assertThat(capturedLogs).isNotEmpty()
        for (log in capturedLogs) {
            assertThat(log).doesNotContain("secret.user@gmail.com")
            assertThat(log).doesNotContain("ya29.")
            assertThat(log).doesNotContain("sensitive message")
            assertThat(log).doesNotContain("unexpected message text")
            assertThat(log).doesNotContain("socket closed")
            assertThat(log).doesNotContain("Play Services busy")
        }
        verify(exactly = 0) { notificationHelper.showAuthRequired() }
    }

    @Test
    fun `hasResolution twice at least 30s apart sets EXPIRED and shows one notification`() = runTest {
        val authManager = createManager(AuthState.CONNECTED)
        val pendingIntent = PendingIntent.getActivity(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            0,
            Intent("com.callvault.test"),
            PendingIntent.FLAG_IMMUTABLE
        )
        val resolutionResult = mockk<AuthorizationResult> {
            every { hasResolution() } returns true
            every { accessToken } returns null
            every { getPendingIntent() } returns pendingIntent
        }
        every { authClient.authorize(any<AuthorizationRequest>()) } returns Tasks.forResult(resolutionResult)

        // 1st hasResolution() at t0 -> guarded, stays CONNECTED
        val first = authManager.getSilentAccessToken(dummyContext)
        assertThat(first).isInstanceOf(SilentTokenResult.NetworkError::class.java)
        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)
        assertThat(authManager.diagnostics.value.lastFailureCategory).isEqualTo(AuthFailureCategory.CONSENT)
        verify(exactly = 0) { notificationHelper.showAuthRequired() }

        // Within 30s (t0 + 15s) -> still stays CONNECTED
        nowMillis += 15_000L
        val tooSoon = authManager.getSilentAccessToken(dummyContext)
        assertThat(tooSoon).isInstanceOf(SilentTokenResult.NetworkError::class.java)
        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)
        verify(exactly = 0) { notificationHelper.showAuthRequired() }

        // At t0 + 30s -> 2nd consecutive definitive NeedsConsent >= 30s apart -> sets EXPIRED once
        nowMillis += 15_000L
        val confirmed = authManager.getSilentAccessToken(dummyContext)
        assertThat(confirmed).isInstanceOf(SilentTokenResult.NeedsConsent::class.java)
        assertThat(authManager.authState.value).isEqualTo(AuthState.EXPIRED)
        verify(exactly = 1) { notificationHelper.showAuthRequired() }

        // Subsequent call while EXPIRED -> stays EXPIRED and does NOT notify again
        nowMillis += 35_000L
        val subsequent = authManager.getSilentAccessToken(dummyContext)
        assertThat(subsequent).isInstanceOf(SilentTokenResult.NeedsConsent::class.java)
        verify(exactly = 1) { notificationHelper.showAuthRequired() }
    }

    @Test
    fun `intervening transient error resets consecutive NeedsConsent counter`() = runTest {
        val authManager = createManager(AuthState.CONNECTED)
        val pendingIntent = PendingIntent.getActivity(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            0,
            Intent("com.callvault.test"),
            PendingIntent.FLAG_IMMUTABLE
        )
        val resolutionResult = mockk<AuthorizationResult> {
            every { hasResolution() } returns true
            every { accessToken } returns null
            every { getPendingIntent() } returns pendingIntent
        }

        // 1st hasResolution() at t0
        every { authClient.authorize(any<AuthorizationRequest>()) } returns Tasks.forResult(resolutionResult)
        authManager.getSilentAccessToken(dummyContext)
        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)

        // Intervening transient error at t0 + 10s resets the consecutive guard
        nowMillis += 10_000L
        every { authClient.authorize(any<AuthorizationRequest>()) } returns Tasks.forException(IOException("transient"))
        authManager.getSilentAccessToken(dummyContext)
        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)

        // Single hasResolution() at t0 + 40s starts a fresh window instead of immediately expiring
        nowMillis += 30_000L
        every { authClient.authorize(any<AuthorizationRequest>()) } returns Tasks.forResult(resolutionResult)
        val afterReset = authManager.getSilentAccessToken(dummyContext)
        assertThat(afterReset).isInstanceOf(SilentTokenResult.NetworkError::class.java)
        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)
        verify(exactly = 0) { notificationHelper.showAuthRequired() }
    }

    @Test
    fun `explicit invalid_grant twice sets EXPIRED with REVOKED category`() = runTest {
        val authManager = createManager(AuthState.CONNECTED)
        val revoked = ExecutionException(ApiException(Status(CommonStatusCodes.ERROR, "invalid_grant")))
        every { authClient.authorize(any<AuthorizationRequest>()) } returns Tasks.forException(revoked)

        val first = authManager.getSilentAccessToken(dummyContext)
        assertThat(first).isInstanceOf(SilentTokenResult.NetworkError::class.java)
        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)

        nowMillis += 30_000L
        val second = authManager.getSilentAccessToken(dummyContext)
        assertThat(second).isInstanceOf(SilentTokenResult.NeedsConsent::class.java)
        assertThat(authManager.authState.value).isEqualTo(AuthState.EXPIRED)
        assertThat(authManager.diagnostics.value.lastFailureCategory).isEqualTo(AuthFailureCategory.REVOKED)
    }

    @Test
    fun `concurrent callers cause a single authorize call and share cached token for 50 minutes`() = runTest {
        val authManager = createManager(AuthState.CONNECTED)
        val authorizeStarted = CountDownLatch(1)
        val taskCompletion = TaskCompletionSource<AuthorizationResult>()
        val successResult = mockk<AuthorizationResult> {
            every { hasResolution() } returns false
            every { accessToken } returns "fresh_shared_token"
        }

        every { authClient.authorize(any<AuthorizationRequest>()) } answers {
            authorizeStarted.countDown()
            taskCompletion.task
        }

        val callers = (1..6).map {
            async(Dispatchers.IO) {
                authManager.getSilentAccessToken(dummyContext)
            }
        }

        assertThat(authorizeStarted.await(5, TimeUnit.SECONDS)).isTrue()
        Thread.sleep(60)
        taskCompletion.setResult(successResult)

        val results = callers.awaitAll()
        assertThat(results).hasSize(6)
        for (res in results) {
            assertThat(res).isEqualTo(SilentTokenResult.Token("fresh_shared_token"))
        }
        verify(exactly = 1) { authClient.authorize(any<AuthorizationRequest>()) }

        // Within 50 minutes -> uses cached token without another authorize() call
        nowMillis += 49 * 60_000L
        val cached = authManager.getSilentAccessToken(dummyContext)
        assertThat(cached).isEqualTo(SilentTokenResult.Token("fresh_shared_token"))
        verify(exactly = 1) { authClient.authorize(any<AuthorizationRequest>()) }

        // Invalidate on 401 -> forces a new authorize() call
        authManager.invalidateCachedToken()
        val refreshedResult = mockk<AuthorizationResult> {
            every { hasResolution() } returns false
            every { accessToken } returns "refreshed_after_401"
        }
        every { authClient.authorize(any<AuthorizationRequest>()) } returns Tasks.forResult(refreshedResult)
        val refreshed = authManager.getSilentAccessToken(dummyContext)
        assertThat(refreshed).isEqualTo(SilentTokenResult.Token("refreshed_after_401"))
        verify(exactly = 2) { authClient.authorize(any<AuthorizationRequest>()) }
    }

    @Test
    fun `awaitInitialized suspends through cold-start settings delay before returning CONNECTED`() = runTest {
        val delayedRepo = object : SettingsRepository by FakeSettingsRepository() {
            override val settings: Flow<AppSettings> = flow {
                delay(50)
                emit(AppSettings(googleAccountEmail = "coldstart.user@gmail.com"))
            }
        }
        val manager = GoogleAuthManagerImpl(
            appContext = dummyContext,
            settingsRepository = delayedRepo,
            cryptoManager = cryptoManager,
            notificationHelper = notificationHelper,
            googleClientConfigProvider = configProvider
        )

        // Immediately after construction, init coroutine has not emitted yet
        assertThat(manager.authState.value).isEqualTo(AuthState.DISCONNECTED)

        val resolvedState = manager.awaitInitialized()
        assertThat(resolvedState).isEqualTo(AuthState.CONNECTED)
        assertThat(manager.authState.value).isEqualTo(AuthState.CONNECTED)
    }

    private class FakeSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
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
        override suspend fun setGoogleWebClientId(id: String?) {}
    }
}
