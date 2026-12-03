package com.callvault.app.data.auth

import android.accounts.Account
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.work.WorkManager
import com.callvault.app.data.security.CryptoManager
import com.callvault.app.domain.auth.AuthDiagnostics
import com.callvault.app.domain.auth.AuthErrorReason
import com.callvault.app.domain.auth.AuthFailureCategory
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProvider
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import com.callvault.app.util.SigningInfo
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GoogleAuthManagerImpl @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val settingsRepository: SettingsRepository,
    private val cryptoManager: CryptoManager,
    private val notificationHelper: NotificationHelper,
    private val googleClientConfigProvider: GoogleClientConfigProvider
) : GoogleAuthManager {

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val TAG = "GoogleAuthManager"
        const val TASK_AWAIT_TIMEOUT_SECONDS = 10L
        const val TOKEN_CACHE_TTL_MS = 3000L * 1000L // 50 minutes
        const val NEEDS_CONSENT_CONFIRMATION_WINDOW_MS = 30_000L
    }

    private val _authState = MutableStateFlow(AuthState.DISCONNECTED)
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val _diagnostics = MutableStateFlow(AuthDiagnostics())
    override val diagnostics: StateFlow<AuthDiagnostics> = _diagnostics.asStateFlow()

    private val tokenMutex = Mutex()
    private val fetchMutex = Mutex()
    private val cacheLock = Any()
    private val stateLock = Any()
    private val inFlightLock = Any()
    private val cacheGeneration = AtomicLong(0L)
    private val authInitDeferred = CompletableDeferred<Unit>()
    private var explicitAuthStateApplied = false

    @Volatile
    private var inFlightTokenRequest: CompletableDeferred<SilentTokenResult>? = null

    // Encrypted token cache in memory using Keystore
    @Volatile
    private var encryptedCachedToken: ByteArray? = null

    @Volatile
    private var tokenExpiryTimestamp: Long = 0L

    @Volatile
    private var hasShownAuthExpiredNotification = false

    @Volatile
    private var firstNeedsConsentTimestamp: Long? = null

    @VisibleForTesting
    internal var authorizationClientProvider: (Context) -> AuthorizationClient = { ctx ->
        Identity.getAuthorizationClient(ctx)
    }

    @VisibleForTesting
    internal var playServicesAvailabilityChecker: (Context) -> Int = { ctx ->
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx)
    }

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    @VisibleForTesting
    internal var taskAwaitTimeoutSeconds: Long = TASK_AWAIT_TIMEOUT_SECONDS

    init {
        // Initialize authState from settings
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val email = settingsRepository.settings.first().googleAccountEmail
                synchronized(stateLock) {
                    if (!explicitAuthStateApplied &&
                        _authState.value == AuthState.DISCONNECTED &&
                        !email.isNullOrBlank()
                    ) {
                        _authState.value = AuthState.CONNECTED
                        _diagnostics.update { it.copy(authState = AuthState.CONNECTED) }
                    }
                }
            } catch (e: Exception) {
                RedactingLogger.w(TAG, "Failed initializing authState from settings", e)
            } finally {
                authInitDeferred.complete(Unit)
            }
        }
    }

    override suspend fun awaitInitialized(): AuthState {
        authInitDeferred.await()
        return _authState.value
    }

    override fun setAuthState(state: AuthState) {
        synchronized(stateLock) {
            setAuthStateLocked(state)
        }
    }

    private fun setAuthStateLocked(state: AuthState) {
        explicitAuthStateApplied = true
        _authState.value = state
        when (state) {
            AuthState.CONNECTED -> {
                hasShownAuthExpiredNotification = false
                firstNeedsConsentTimestamp = null
                notificationHelper.cancelAuthRequired()
                _diagnostics.update { it.copy(authState = AuthState.CONNECTED) }
            }
            AuthState.DISCONNECTED -> {
                hasShownAuthExpiredNotification = false
                firstNeedsConsentTimestamp = null
                notificationHelper.cancelAuthRequired()
                _diagnostics.value = AuthDiagnostics(authState = AuthState.DISCONNECTED)
            }
            AuthState.EXPIRED -> {
                _diagnostics.update { it.copy(authState = AuthState.EXPIRED) }
                if (!hasShownAuthExpiredNotification) {
                    hasShownAuthExpiredNotification = true
                    notificationHelper.showAuthRequired()
                }
            }
        }
    }

    override fun invalidateCachedToken() {
        RedactingLogger.i(TAG, "Invalidating cached Google access token")
        synchronized(cacheLock) {
            cacheGeneration.incrementAndGet()
            encryptedCachedToken = null
            tokenExpiryTimestamp = 0L
        }
        synchronized(inFlightLock) {
            inFlightTokenRequest = null
        }
    }

    /**
     * Sign in with Credential Manager + GetGoogleIdOption to obtain account email.
     */
    override suspend fun signInWithGoogle(activity: Activity): SignInResult = withContext(Dispatchers.IO) {
        val serverClientId = googleClientConfigProvider.getWebClientId()
        if (serverClientId.isNullOrBlank()) {
            RedactingLogger.w(TAG, "Google Web Client ID is not configured")
            return@withContext SignInResult.NotConfigured
        }

        val playServicesStatus = playServicesAvailabilityChecker(appContext)
        if (playServicesStatus != ConnectionResult.SUCCESS) {
            RedactingLogger.w(TAG, "Google Play Services unavailable for sign-in (status=$playServicesStatus)")
            return@withContext SignInResult.Error(
                message = GoogleAuthErrorMapper.playServicesUnavailableMessage(playServicesStatus),
                reason = AuthErrorReason.PLAY_SERVICES_UNAVAILABLE,
                technicalDetails = "GooglePlayServices status=$playServicesStatus"
            )
        }

        try {
            val credentialManager = CredentialManager.create(activity)
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(serverClientId)
                .setAutoSelectEnabled(false)
                .build()

            val request = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()

            val response = credentialManager.getCredential(activity, request)
            val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(response.credential.data)
            val email = googleIdTokenCredential.id

            RedactingLogger.i(TAG, "Successfully authenticated with Google account")
            settingsRepository.setGoogleAccountEmail(email)
            SignInResult.Success(email = email, idToken = googleIdTokenCredential.idToken)
        } catch (e: GetCredentialCancellationException) {
            RedactingLogger.i(TAG, "Google Sign-In was cancelled by user")
            SignInResult.Cancelled("Sign-in cancelled")
        } catch (e: Exception) {
            val mapped = mapAuthFailure(e)
            RedactingLogger.e(TAG, "Credential Manager sign-in failed (${mapped.reason})", e)
            SignInResult.Error(
                message = mapped.userMessage,
                cause = e,
                reason = mapped.reason,
                technicalDetails = mapped.technicalDetails
            )
        }
    }

    /**
     * Authorize Drive scope via Google Identity Services AuthorizationClient.
     * Only requests https://www.googleapis.com/auth/drive.file scope.
     */
    override suspend fun requestDriveAuthorization(
        activity: Activity,
        accountEmail: String
    ): AuthorizationResult = withContext(ioDispatcher) {
        val playServicesStatus = playServicesAvailabilityChecker(appContext)
        if (playServicesStatus != ConnectionResult.SUCCESS) {
            RedactingLogger.w(TAG, "Google Play Services unavailable for Drive auth (status=$playServicesStatus)")
            return@withContext AuthorizationResult.Error(
                message = GoogleAuthErrorMapper.playServicesUnavailableMessage(playServicesStatus),
                reason = AuthErrorReason.PLAY_SERVICES_UNAVAILABLE,
                technicalDetails = "GooglePlayServices status=$playServicesStatus"
            )
        }

        try {
            val authClient = authorizationClientProvider(activity)
            val authRequest = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
                .setAccount(Account(accountEmail, "com.google"))
                .build()

            val task = authClient.authorize(authRequest)
            val result = awaitTask(task)

            if (result.hasResolution()) {
                RedactingLogger.i(TAG, "Drive authorization requires user consent (PendingIntent)")
                synchronized(stateLock) {
                    _diagnostics.update { it.copy(lastFailureCategory = AuthFailureCategory.CONSENT) }
                }
                AuthorizationResult.RequiresConsent(result.pendingIntent!!)
            } else if (result.accessToken != null) {
                RedactingLogger.i(TAG, "Drive scope authorized successfully")
                val token = result.accessToken!!
                val generation = cacheGeneration.get()
                cacheAccessToken(token, generation)
                synchronized(stateLock) {
                    val now = currentTimeMillisProvider()
                    _diagnostics.update {
                        it.copy(
                            authState = AuthState.CONNECTED,
                            lastSuccessfulTokenTimestamp = now
                        )
                    }
                    setAuthStateLocked(AuthState.CONNECTED)
                }
                AuthorizationResult.Authorized(token)
            } else {
                RedactingLogger.w(TAG, "Authorization returned no token and no resolution")
                synchronized(stateLock) {
                    _diagnostics.update { it.copy(lastFailureCategory = AuthFailureCategory.TRANSIENT) }
                }
                AuthorizationResult.Error("Authorization failed: no access token returned")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            RedactingLogger.e(TAG, "AuthorizationClient ApiException: status=${e.statusCode}")
            if (e.statusCode == CommonStatusCodes.CANCELED) {
                AuthorizationResult.Cancelled("Authorization cancelled")
            } else {
                val mapped = mapAuthFailure(e)
                val category = classifyThrowableCategory(e)
                synchronized(stateLock) {
                    _diagnostics.update { it.copy(lastFailureCategory = category) }
                    if ((category == AuthFailureCategory.CONSENT || category == AuthFailureCategory.REVOKED) &&
                        _authState.value != AuthState.DISCONNECTED
                    ) {
                        setAuthStateLocked(AuthState.EXPIRED)
                    }
                }
                AuthorizationResult.Error(
                    message = mapped.userMessage,
                    cause = e,
                    reason = mapped.reason,
                    technicalDetails = mapped.technicalDetails
                )
            }
        } catch (e: Exception) {
            val mapped = mapAuthFailure(e)
            val category = classifyThrowableCategory(e)
            synchronized(stateLock) {
                _diagnostics.update { it.copy(lastFailureCategory = category) }
            }
            RedactingLogger.e(TAG, "Drive authorization exception (${mapped.reason})", e)
            AuthorizationResult.Error(
                message = mapped.userMessage,
                cause = e,
                reason = mapped.reason,
                technicalDetails = mapped.technicalDetails
            )
        }
    }

    private suspend fun mapAuthFailure(throwable: Throwable): GoogleAuthErrorMapper.MappedAuthError {
        return GoogleAuthErrorMapper.map(
            throwable = throwable,
            packageName = SigningInfo.getPackageName(appContext),
            signingSha1 = SigningInfo.getSigningSha1(appContext),
            clientIdSource = googleClientConfigProvider.resolveSource()
        )
    }

    /**
     * Silently retrieves a valid access token for background workers or network operations.
     * Serializes token requests with a Mutex and shares a single in-flight Deferred so
     * concurrent callers never invoke authorize() simultaneously.
     * Unwraps ExecutionException from Tasks.await and classifies only true consent/revoked
     * states as NeedsConsent (requiring 2 consecutive >= 30s apart before setting EXPIRED).
     */
    override suspend fun getSilentAccessToken(context: Context): SilentTokenResult {
        val email = withContext(ioDispatcher) {
            settingsRepository.settings.first().googleAccountEmail
        } ?: run {
            setAuthState(AuthState.DISCONNECTED)
            return SilentTokenResult.NeedsConsent("No Google account configured")
        }

        if (email.isBlank()) {
            setAuthState(AuthState.DISCONNECTED)
            return SilentTokenResult.NeedsConsent("No Google account configured")
        }

        val deferred: CompletableDeferred<SilentTokenResult> = tokenMutex.withLock {
            getFreshCachedTokenLocked()?.let { cached ->
                return SilentTokenResult.Token(cached)
            }

            synchronized(inFlightLock) {
                val existing = inFlightTokenRequest
                if (existing != null && existing.isActive) {
                    existing
                } else {
                    val created = CompletableDeferred<SilentTokenResult>()
                    inFlightTokenRequest = created
                    val generationAtStart = cacheGeneration.get()
                    CoroutineScope(SupervisorJob() + ioDispatcher).launch {
                        val result = try {
                            fetchMutex.withLock {
                                performSerializedSilentTokenFetch(
                                    context = context,
                                    email = email,
                                    generationAtStart = generationAtStart
                                )
                            }
                        } catch (e: CancellationException) {
                            created.cancel(e)
                            throw e
                        } catch (t: Throwable) {
                            RedactingLogger.w(TAG, "Silent authorization failed: ${t::class.java.simpleName}")
                            SilentTokenResult.NetworkError("Transient failure (${t::class.java.simpleName})", t)
                        } finally {
                            synchronized(inFlightLock) {
                                if (inFlightTokenRequest === created) {
                                    inFlightTokenRequest = null
                                }
                            }
                        }
                        created.complete(result)
                    }
                    created
                }
            }
        }

        return deferred.await()
    }

    private suspend fun performSerializedSilentTokenFetch(
        context: Context,
        email: String,
        generationAtStart: Long
    ): SilentTokenResult {
        // Re-check cache in case another serialized fetch just populated it cleanly
        if (generationAtStart == cacheGeneration.get()) {
            getFreshCachedTokenLocked()?.let { cached ->
                return SilentTokenResult.Token(cached)
            }
        }

        val outcome = executeSilentAuthorize(context, email)
        val now = currentTimeMillisProvider()

        return when (outcome) {
            is SilentAuthOutcome.Token -> {
                cacheAccessToken(outcome.accessToken, generationAtStart)
                synchronized(stateLock) {
                    firstNeedsConsentTimestamp = null
                    _diagnostics.update {
                        it.copy(
                            authState = AuthState.CONNECTED,
                            lastSuccessfulTokenTimestamp = now
                        )
                    }
                    setAuthStateLocked(AuthState.CONNECTED)
                }
                SilentTokenResult.Token(outcome.accessToken)
            }

            is SilentAuthOutcome.TransientFailure -> {
                synchronized(stateLock) {
                    firstNeedsConsentTimestamp = null
                    _diagnostics.update {
                        it.copy(lastFailureCategory = AuthFailureCategory.TRANSIENT)
                    }
                }
                SilentTokenResult.NetworkError(outcome.logSummary, outcome.cause)
            }

            is SilentAuthOutcome.DefinitiveNeedsConsent -> {
                synchronized(stateLock) {
                    _diagnostics.update {
                        it.copy(lastFailureCategory = outcome.category)
                    }
                    if (_authState.value == AuthState.EXPIRED) {
                        return@synchronized SilentTokenResult.NeedsConsent(outcome.reasonSummary)
                    }
                    val firstTs = firstNeedsConsentTimestamp
                    when {
                        firstTs == null -> {
                            firstNeedsConsentTimestamp = now
                            RedactingLogger.w(
                                TAG,
                                "First silent NeedsConsent (${outcome.category.label}); awaiting 30s confirmation before marking EXPIRED"
                            )
                            SilentTokenResult.NetworkError(
                                "Pending consent confirmation (${outcome.category.label})"
                            )
                        }
                        now - firstTs < NEEDS_CONSENT_CONFIRMATION_WINDOW_MS -> {
                            RedactingLogger.w(
                                TAG,
                                "Silent NeedsConsent (${outcome.category.label}) within 30s guard window; keeping AuthState unchanged"
                            )
                            SilentTokenResult.NetworkError(
                                "Pending consent confirmation (${outcome.category.label})"
                            )
                        }
                        else -> {
                            firstNeedsConsentTimestamp = null
                            RedactingLogger.w(
                                TAG,
                                "Confirmed consecutive silent NeedsConsent (${outcome.category.label}); marking AuthState.EXPIRED"
                            )
                            setAuthStateLocked(AuthState.EXPIRED)
                            SilentTokenResult.NeedsConsent(outcome.reasonSummary)
                        }
                    }
                }
            }
        }
    }

    private suspend fun executeSilentAuthorize(
        context: Context,
        email: String
    ): SilentAuthOutcome {
        return try {
            val authClient = authorizationClientProvider(context)
            val authRequest = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
                .setAccount(Account(email, "com.google"))
                .build()

            val task = authClient.authorize(authRequest)
            val result = awaitTask(task)

            when {
                result.hasResolution() -> {
                    RedactingLogger.w(TAG, "Silent authorization requires consent resolution")
                    SilentAuthOutcome.DefinitiveNeedsConsent(
                        category = AuthFailureCategory.CONSENT,
                        reasonSummary = "User consent required"
                    )
                }
                !result.accessToken.isNullOrBlank() -> {
                    SilentAuthOutcome.Token(result.accessToken!!)
                }
                else -> {
                    RedactingLogger.w(TAG, "Silent authorization failed: NoAccessTokenReturned")
                    SilentAuthOutcome.TransientFailure("NoAccessTokenReturned")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (t is InterruptedException && !currentCoroutineContext().isActive) {
                throw CancellationException("Coroutine cancelled during silent authorization", t)
            }
            classifySilentAuthThrowable(t)
        }
    }

    private fun classifySilentAuthThrowable(throwable: Throwable): SilentAuthOutcome {
        val causes = buildCauseChain(throwable)
        val apiException = causes.firstNotNullOfOrNull { it as? ApiException }
        val statusCode = apiException?.statusCode

        // Log class name and status code only (never email, token, or exception message text)
        if (statusCode != null) {
            RedactingLogger.w(
                TAG,
                "Silent authorization failed: ${throwable::class.java.simpleName} status=$statusCode"
            )
        } else {
            RedactingLogger.w(
                TAG,
                "Silent authorization failed: ${throwable::class.java.simpleName}"
            )
        }

        if (causes.any { isExplicitRevokedAccess(it) }) {
            return SilentAuthOutcome.DefinitiveNeedsConsent(
                category = AuthFailureCategory.REVOKED,
                reasonSummary = "Access revoked (invalid_grant)"
            )
        }

        if (apiException != null &&
            (statusCode == CommonStatusCodes.SIGN_IN_REQUIRED ||
                statusCode == CommonStatusCodes.RESOLUTION_REQUIRED)
        ) {
            return SilentAuthOutcome.DefinitiveNeedsConsent(
                category = AuthFailureCategory.CONSENT,
                reasonSummary = "Sign-in or consent required ($statusCode)"
            )
        }

        val summary = if (statusCode != null) {
            "${throwable::class.java.simpleName} status=$statusCode"
        } else {
            throwable::class.java.simpleName
        }
        return SilentAuthOutcome.TransientFailure(summary, throwable)
    }

    private fun classifyThrowableCategory(throwable: Throwable): AuthFailureCategory {
        val causes = buildCauseChain(throwable)
        if (causes.any { isExplicitRevokedAccess(it) }) {
            return AuthFailureCategory.REVOKED
        }
        val apiStatus = causes.firstNotNullOfOrNull { (it as? ApiException)?.statusCode }
        if (apiStatus == CommonStatusCodes.SIGN_IN_REQUIRED ||
            apiStatus == CommonStatusCodes.RESOLUTION_REQUIRED
        ) {
            return AuthFailureCategory.CONSENT
        }
        return AuthFailureCategory.TRANSIENT
    }

    private fun isExplicitRevokedAccess(throwable: Throwable): Boolean {
        val msg = buildString {
            throwable.message?.let { append(it).append(' ') }
            if (throwable is ApiException) {
                throwable.status.statusMessage?.let { append(it) }
            }
        }.lowercase()
        return msg.contains("invalid_grant") ||
            msg.contains("access_revoked") ||
            msg.contains("token has been expired or revoked")
    }

    private fun buildCauseChain(throwable: Throwable): List<Throwable> {
        val chain = mutableListOf<Throwable>()
        var current: Throwable? = throwable
        while (current != null && chain.none { it === current } && chain.size < 8) {
            chain.add(current)
            current = current.cause
        }
        return chain
    }

    private fun <T> awaitTask(
        task: Task<T>,
        timeoutSeconds: Long = taskAwaitTimeoutSeconds
    ): T {
        try {
            return Tasks.await(task, timeoutSeconds, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw unwrapExecutionException(e)
        }
    }

    private fun unwrapExecutionException(throwable: ExecutionException): Throwable {
        var current: Throwable = throwable
        val visited = mutableListOf<Throwable>()
        while ((current is ExecutionException || current is CompletionException) &&
            current.cause != null &&
            visited.none { it === current }
        ) {
            visited.add(current)
            current = current.cause!!
        }
        return current
    }

    private sealed interface SilentAuthOutcome {
        data class Token(val accessToken: String) : SilentAuthOutcome
        data class DefinitiveNeedsConsent(
            val category: AuthFailureCategory,
            val reasonSummary: String
        ) : SilentAuthOutcome
        data class TransientFailure(
            val logSummary: String,
            val cause: Throwable? = null
        ) : SilentAuthOutcome
    }

    override suspend fun disconnect(context: Context): Unit = withContext(ioDispatcher) {
        RedactingLogger.i(TAG, "Disconnecting Google account and revoking state")
        invalidateCachedToken()

        // 1. Cancel backup-related WorkManager work (preserving passive ContentUriTriggerWorker)
        try {
            WorkScheduler.cancelUploadWork(context)
            WorkScheduler.cancelReconciliationWorker(context)
            WorkScheduler.cancelExistingBackfillScan(context)
            RetryScheduler.cancelWakeup(context)
        } catch (e: Exception) {
            RedactingLogger.e(TAG, "Error cancelling WorkManager work", e)
        }

        // 2. Remove pending foreground notification
        try {
            NotificationManagerCompat.from(context).cancel(NotificationHelper.NOTIFICATION_ID_FOREGROUND_UPLOAD)
        } catch (e: Exception) {
            RedactingLogger.e(TAG, "Error cancelling foreground notification", e)
        }

        // 3. Clear Credential Manager state
        try {
            val credentialManager = CredentialManager.create(context)
            credentialManager.clearCredentialState(ClearCredentialStateRequest())
        } catch (e: Exception) {
            RedactingLogger.e(TAG, "Error clearing credential state", e)
        }

        // 4. Clear stored tokens / Keystore key
        cryptoManager.deleteKey()

        // 5. Update settings (keep history in Room)
        settingsRepository.setGoogleAccountEmail(null)
        settingsRepository.setDriveFolderId(null)
        settingsRepository.setBackupEnabled(false)
        setAuthState(AuthState.DISCONNECTED)
    }

    private fun getFreshCachedTokenLocked(): String? {
        val encrypted: ByteArray?
        val expiry: Long
        synchronized(cacheLock) {
            encrypted = encryptedCachedToken
            expiry = tokenExpiryTimestamp
        }
        if (encrypted == null || currentTimeMillisProvider() >= expiry) {
            return null
        }
        return try {
            val decryptedBytes = cryptoManager.decrypt(encrypted)
            String(decryptedBytes, Charsets.UTF_8)
        } catch (e: Exception) {
            RedactingLogger.e(TAG, "Failed to decrypt cached token", e)
            null
        }
    }

    private fun cacheAccessToken(token: String, expectedGeneration: Long) {
        try {
            val encrypted = cryptoManager.encrypt(token.toByteArray(Charsets.UTF_8))
            val expiry = currentTimeMillisProvider() + TOKEN_CACHE_TTL_MS
            synchronized(cacheLock) {
                if (cacheGeneration.get() == expectedGeneration) {
                    encryptedCachedToken = encrypted
                    tokenExpiryTimestamp = expiry
                }
            }
        } catch (e: Exception) {
            RedactingLogger.e(TAG, "Failed to encrypt token in keystore", e)
            synchronized(cacheLock) {
                encryptedCachedToken = null
                tokenExpiryTimestamp = 0L
            }
        }
    }
}
