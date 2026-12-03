package com.callvault.app.domain.auth

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import com.callvault.app.domain.model.AuthState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class AuthFailureCategory(val label: String) {
    TRANSIENT("transient"),
    CONSENT("consent"),
    REVOKED("revoked")
}

data class AuthDiagnostics(
    val authState: AuthState = AuthState.DISCONNECTED,
    val lastSuccessfulTokenTimestamp: Long? = null,
    val lastFailureCategory: AuthFailureCategory? = null
)

enum class AuthErrorReason {
    NOT_CONFIGURED,
    PLAY_SERVICES_UNAVAILABLE,
    NO_ACCOUNT_ON_DEVICE,
    DEVELOPER_ERROR_APP_NOT_RECOGNIZED,
    NETWORK_ERROR,
    ACCESS_BLOCKED_CONSENT,
    UNKNOWN
}

sealed interface SignInResult {
    data class Success(val email: String, val idToken: String?) : SignInResult
    data class Cancelled(val message: String? = null) : SignInResult
    data object NotConfigured : SignInResult
    data class Error(
        val message: String,
        val cause: Throwable? = null,
        val reason: AuthErrorReason = AuthErrorReason.UNKNOWN,
        val technicalDetails: String? = null
    ) : SignInResult
}

sealed interface AuthorizationResult {
    data class Authorized(val accessToken: String) : AuthorizationResult
    data class RequiresConsent(val pendingIntent: PendingIntent) : AuthorizationResult
    data class Cancelled(val message: String? = null) : AuthorizationResult
    data class Error(
        val message: String,
        val cause: Throwable? = null,
        val reason: AuthErrorReason = AuthErrorReason.UNKNOWN,
        val technicalDetails: String? = null
    ) : AuthorizationResult
}

sealed interface SilentTokenResult {
    data class Token(val token: String) : SilentTokenResult
    data class NeedsConsent(val message: String = "User consent or re-authentication required") : SilentTokenResult
    data class NetworkError(val message: String, val cause: Throwable? = null) : SilentTokenResult
}

typealias NetworkUnavailable = SilentTokenResult.NetworkError

interface GoogleAuthManager {
    val authState: StateFlow<AuthState>

    val diagnostics: StateFlow<AuthDiagnostics>
        get() = MutableStateFlow(AuthDiagnostics(authState = authState.value))

    /**
     * Suspends until persisted account state initialization finishes so cold-start
     * background workers never observe a transient [AuthState.DISCONNECTED] race.
     */
    suspend fun awaitInitialized(): AuthState = authState.value

    suspend fun signInWithGoogle(activity: Activity): SignInResult

    suspend fun requestDriveAuthorization(
        activity: Activity,
        accountEmail: String
    ): AuthorizationResult

    suspend fun getSilentAccessToken(context: Context): SilentTokenResult

    fun invalidateCachedToken()

    fun setAuthState(state: AuthState)

    suspend fun disconnect(context: Context)
}
