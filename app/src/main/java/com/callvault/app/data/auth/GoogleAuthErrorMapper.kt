package com.callvault.app.data.auth

import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.NoCredentialException
import com.callvault.app.domain.auth.AuthErrorReason
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.util.RedactingLogger
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import java.io.IOException
import java.util.concurrent.TimeoutException

/**
 * Maps Credential Manager and Google Identity Services failures into plain-language
 * user guidance while redacting sensitive technical details.
 */
object GoogleAuthErrorMapper {

    data class MappedAuthError(
        val reason: AuthErrorReason,
        val userMessage: String,
        val technicalDetails: String
    )

    private val CODE_10_REGEX = Regex("""(?i)(?:\b(?:code|status|statusCode|error(?:\s+code)?)\s*[:=\s]+\s*10\b|\[10\]|^10:\s)""")

    fun playServicesUnavailableMessage(availabilityStatus: Int): String {
        return when (availabilityStatus) {
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED ->
                "Google Play Services needs an update on this phone before connecting Google Drive."
            ConnectionResult.SERVICE_DISABLED ->
                "Google Play Services is disabled on this phone. Enable it in Android Settings to connect Google Drive."
            else ->
                "Google Play Services is required to sign in to Google Drive, and it is unavailable on this device."
        }
    }

    fun map(
        throwable: Throwable,
        packageName: String,
        signingSha1: String?,
        clientIdSource: ClientIdSource = ClientIdSource.USER_ENTERED
    ): MappedAuthError {
        val causes = buildCauseChain(throwable)
        val combinedMessage = causes
            .mapNotNull { it.message?.takeIf { msg -> msg.isNotBlank() } }
            .joinToString(" | ")
        val lowerMsg = combinedMessage.lowercase()

        val apiStatusCode = causes.firstNotNullOfOrNull { (it as? ApiException)?.statusCode }
        val technicalDetails = buildTechnicalDetails(throwable, causes, apiStatusCode)

        // 1. Developer error / code 10 / "Cannot find a matching credential" / client-ID mismatch
        if (isDeveloperOrMismatchError(causes, apiStatusCode, lowerMsg)) {
            val shaDisplay = signingSha1?.takeIf { it.isNotBlank() } ?: "unavailable"
            val userMessage = if (clientIdSource == ClientIdSource.BUILD_DEFAULT) {
                "Google couldn't verify this app build. Make sure Google Play Services is up to date, " +
                    "or ask the app publisher for an updated build."
            } else {
                "Google doesn't recognise this app. Check that (1) the Web Client ID is correct, " +
                    "(2) an Android OAuth client exists for package $packageName and SHA-1 $shaDisplay, " +
                    "and (3) your Gmail is a test user."
            }
            return MappedAuthError(
                reason = AuthErrorReason.DEVELOPER_ERROR_APP_NOT_RECOGNIZED,
                userMessage = userMessage,
                technicalDetails = technicalDetails
            )
        }

        // 2. Network / connectivity errors (never suggest reconfiguration)
        if (isNetworkError(causes, apiStatusCode, lowerMsg)) {
            return MappedAuthError(
                reason = AuthErrorReason.NETWORK_ERROR,
                userMessage = "No internet. Try again.",
                technicalDetails = technicalDetails
            )
        }

        // 3. Access blocked / OAuth consent screen / test-user errors
        if (isConsentOrAccessBlockedError(lowerMsg)) {
            val userMessage = if (clientIdSource == ClientIdSource.BUILD_DEFAULT) {
                "Google blocked access for this account. Make sure you tap Allow when asked for Google Drive permission, " +
                    "or ask the app owner if the app is still in Testing mode."
            } else {
                "Google blocked access during sign-in. In Google Cloud Console, open your OAuth consent screen (External) and add your Gmail address as a test user, then try again."
            }
            return MappedAuthError(
                reason = AuthErrorReason.ACCESS_BLOCKED_CONSENT,
                userMessage = userMessage,
                technicalDetails = technicalDetails
            )
        }

        // 4. Missing Google account on device
        if (isNoCredentialError(causes, lowerMsg)) {
            return MappedAuthError(
                reason = AuthErrorReason.NO_ACCOUNT_ON_DEVICE,
                userMessage = "No Google account found on this phone. Add one in Settings > Accounts.",
                technicalDetails = technicalDetails
            )
        }

        // 5. Fallback
        return MappedAuthError(
            reason = AuthErrorReason.UNKNOWN,
            userMessage = "Google sign-in couldn't be completed. Try again or check Details below.",
            technicalDetails = technicalDetails
        )
    }

    private fun isDeveloperOrMismatchError(
        causes: List<Throwable>,
        apiStatusCode: Int?,
        lowerMsg: String
    ): Boolean {
        if (apiStatusCode == CommonStatusCodes.DEVELOPER_ERROR) return true
        if (causes.any { it is GetCredentialProviderConfigurationException }) return true
        if (CODE_10_REGEX.containsMatchIn(lowerMsg)) return true
        return lowerMsg.contains("cannot find a matching credential") ||
            lowerMsg.contains("developer_error") ||
            lowerMsg.contains("developer error") ||
            lowerMsg.contains("client-id mismatch") ||
            lowerMsg.contains("client id mismatch") ||
            lowerMsg.contains("invalid_client") ||
            lowerMsg.contains("server_client_id") ||
            lowerMsg.contains("invalid audience") ||
            lowerMsg.contains("sha-1") ||
            lowerMsg.contains("sha1") ||
            lowerMsg.contains("12500") ||
            (lowerMsg.contains("client id") && lowerMsg.contains("mismatch"))
    }

    private fun isNetworkError(
        causes: List<Throwable>,
        apiStatusCode: Int?,
        lowerMsg: String
    ): Boolean {
        if (causes.any { it is IOException || it is TimeoutException }) return true
        if (apiStatusCode == CommonStatusCodes.NETWORK_ERROR || apiStatusCode == CommonStatusCodes.TIMEOUT) {
            return true
        }
        return lowerMsg.contains("network error") ||
            lowerMsg.contains("network_error") ||
            lowerMsg.contains("network is unreachable") ||
            lowerMsg.contains("no internet") ||
            lowerMsg.contains("unable to resolve host") ||
            lowerMsg.contains("failed to connect") ||
            lowerMsg.contains("timeout") ||
            lowerMsg.contains("timed out") ||
            lowerMsg.contains("offline")
    }

    private fun isConsentOrAccessBlockedError(lowerMsg: String): Boolean {
        return lowerMsg.contains("access_denied") ||
            lowerMsg.contains("access blocked") ||
            lowerMsg.contains("access_blocked") ||
            lowerMsg.contains("app is currently being tested") ||
            lowerMsg.contains("has not completed the google verification") ||
            lowerMsg.contains("test user") ||
            lowerMsg.contains("consent") ||
            lowerMsg.contains("org_internal") ||
            lowerMsg.contains("unverified") ||
            lowerMsg.contains("403")
    }

    private fun isNoCredentialError(
        causes: List<Throwable>,
        lowerMsg: String
    ): Boolean {
        if (causes.any { it is NoCredentialException }) return true
        return lowerMsg.contains("no credentials available") ||
            lowerMsg.contains("no credential available") ||
            lowerMsg.contains("no google account")
    }

    private fun buildCauseChain(throwable: Throwable): List<Throwable> {
        val list = mutableListOf<Throwable>()
        var current: Throwable? = throwable
        while (current != null && !list.contains(current) && list.size < 8) {
            list.add(current)
            current = current.cause
        }
        return list
    }

    private fun buildTechnicalDetails(
        root: Throwable,
        causes: List<Throwable>,
        apiStatusCode: Int?
    ): String {
        val raw = buildString {
            append("Exception: ${root::class.java.simpleName}")
            if (apiStatusCode != null) {
                append("\nStatus code: $apiStatusCode (${CommonStatusCodes.getStatusCodeString(apiStatusCode)})")
            }
            causes.forEachIndexed { index, ex ->
                val prefix = if (index == 0) "Message" else "Cause ($index, ${ex::class.java.simpleName})"
                val msg = ex.message?.takeIf { it.isNotBlank() }
                if (msg != null) {
                    append("\n$prefix: $msg")
                }
            }
        }
        return RedactingLogger.redact(raw)
    }
}
