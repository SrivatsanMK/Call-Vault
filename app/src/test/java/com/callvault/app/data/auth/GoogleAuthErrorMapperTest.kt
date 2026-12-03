package com.callvault.app.data.auth

import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.NoCredentialException
import com.callvault.app.domain.auth.AuthErrorReason
import com.callvault.app.domain.auth.ClientIdSource
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.IOException

class GoogleAuthErrorMapperTest {

    private val pkg = "com.callvault.app"
    private val sha1 = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD"

    @Test
    fun `maps NoCredentialException without mismatch text to no Google account on phone`() {
        val mapped = GoogleAuthErrorMapper.map(
            throwable = NoCredentialException("No credentials available on device"),
            packageName = pkg,
            signingSha1 = sha1
        )

        assertThat(mapped.reason).isEqualTo(AuthErrorReason.NO_ACCOUNT_ON_DEVICE)
        assertThat(mapped.userMessage).isEqualTo(
            "No Google account found on this phone. Add one in Settings > Accounts."
        )
    }

    @Test
    fun `maps Cannot find a matching credential inside NoCredentialException to developer error`() {
        val mapped = GoogleAuthErrorMapper.map(
            throwable = NoCredentialException("Cannot find a matching credential."),
            packageName = pkg,
            signingSha1 = sha1
        )

        assertThat(mapped.reason).isEqualTo(AuthErrorReason.DEVELOPER_ERROR_APP_NOT_RECOGNIZED)
        assertThat(mapped.userMessage).contains("Google doesn't recognise this app.")
        assertThat(mapped.userMessage).contains(pkg)
        assertThat(mapped.userMessage).contains(sha1)
    }

    @Test
    fun `maps ApiException DEVELOPER_ERROR code 10 and GetCredentialProviderConfigurationException`() {
        val apiMapped = GoogleAuthErrorMapper.map(
            throwable = ApiException(Status(CommonStatusCodes.DEVELOPER_ERROR, "10: Developer error")),
            packageName = pkg,
            signingSha1 = sha1
        )
        assertThat(apiMapped.reason).isEqualTo(AuthErrorReason.DEVELOPER_ERROR_APP_NOT_RECOGNIZED)
        assertThat(apiMapped.userMessage).contains(pkg)
        assertThat(apiMapped.userMessage).contains(sha1)

        val configMapped = GoogleAuthErrorMapper.map(
            throwable = GetCredentialProviderConfigurationException("client-id mismatch"),
            packageName = pkg,
            signingSha1 = null
        )
        assertThat(configMapped.reason).isEqualTo(AuthErrorReason.DEVELOPER_ERROR_APP_NOT_RECOGNIZED)
        assertThat(configMapped.userMessage).contains(pkg)
    }

    @Test
    fun `maps network errors to plain retry message without suggesting reconfiguration`() {
        val ioMapped = GoogleAuthErrorMapper.map(
            throwable = IOException("Unable to resolve host"),
            packageName = pkg,
            signingSha1 = sha1
        )
        assertThat(ioMapped.reason).isEqualTo(AuthErrorReason.NETWORK_ERROR)
        assertThat(ioMapped.userMessage).isEqualTo("No internet. Try again.")
        assertThat(ioMapped.userMessage).doesNotContain("Client ID")

        val apiMapped = GoogleAuthErrorMapper.map(
            throwable = ApiException(Status(CommonStatusCodes.NETWORK_ERROR)),
            packageName = pkg,
            signingSha1 = sha1
        )
        assertThat(apiMapped.reason).isEqualTo(AuthErrorReason.NETWORK_ERROR)
        assertThat(apiMapped.userMessage).isEqualTo("No internet. Try again.")

        val timeoutMapped = GoogleAuthErrorMapper.map(
            throwable = ApiException(Status(CommonStatusCodes.TIMEOUT)),
            packageName = pkg,
            signingSha1 = sha1
        )
        assertThat(timeoutMapped.reason).isEqualTo(AuthErrorReason.NETWORK_ERROR)
        assertThat(timeoutMapped.userMessage).isEqualTo("No internet. Try again.")
    }

    @Test
    fun `maps plain no credentials available string and unknown fallback`() {
        val noCredMsgMapped = GoogleAuthErrorMapper.map(
            throwable = IllegalStateException("No credentials available"),
            packageName = pkg,
            signingSha1 = sha1
        )
        assertThat(noCredMsgMapped.reason).isEqualTo(AuthErrorReason.NO_ACCOUNT_ON_DEVICE)
        assertThat(noCredMsgMapped.userMessage).isEqualTo(
            "No Google account found on this phone. Add one in Settings > Accounts."
        )

        val unknownMapped = GoogleAuthErrorMapper.map(
            throwable = IllegalStateException("Unexpected internal glitch"),
            packageName = pkg,
            signingSha1 = sha1
        )
        assertThat(unknownMapped.reason).isEqualTo(AuthErrorReason.UNKNOWN)
        assertThat(unknownMapped.userMessage).contains("couldn't be completed")
    }

    @Test
    fun `maps access blocked and consent screen errors to test user guidance`() {
        val mapped = GoogleAuthErrorMapper.map(
            throwable = IllegalStateException("Access blocked: CallVault has not completed the Google verification process. App is currently being tested."),
            packageName = pkg,
            signingSha1 = sha1
        )

        assertThat(mapped.reason).isEqualTo(AuthErrorReason.ACCESS_BLOCKED_CONSENT)
        assertThat(mapped.userMessage).contains("test user")
    }

    @Test
    fun `technicalDetails redacts tokens emails and full client IDs`() {
        val sensitiveClientId = "123456789012-abc123def456.apps.googleusercontent.com"
        val sensitiveEmail = "alice@gmail.com"
        val sensitiveToken = "ya29.secretToken12345"
        val mapped = GoogleAuthErrorMapper.map(
            throwable = RuntimeException("client=$sensitiveClientId user=$sensitiveEmail token=$sensitiveToken"),
            packageName = pkg,
            signingSha1 = sha1
        )

        assertThat(mapped.technicalDetails).doesNotContain(sensitiveClientId)
        assertThat(mapped.technicalDetails).doesNotContain(sensitiveEmail)
        assertThat(mapped.technicalDetails).doesNotContain(sensitiveToken)
        assertThat(mapped.technicalDetails).contains("[REDACTED_CLIENT_ID]")
        assertThat(mapped.technicalDetails).contains("[REDACTED_EMAIL]")
        assertThat(mapped.technicalDetails).contains("[REDACTED_TOKEN]")
    }

    @Test
    fun `BUILD_DEFAULT source emits consumer-friendly messages without Cloud Console instructions`() {
        val devMapped = GoogleAuthErrorMapper.map(
            throwable = ApiException(Status(CommonStatusCodes.DEVELOPER_ERROR, "10: Developer error")),
            packageName = pkg,
            signingSha1 = sha1,
            clientIdSource = ClientIdSource.BUILD_DEFAULT
        )
        assertThat(devMapped.reason).isEqualTo(AuthErrorReason.DEVELOPER_ERROR_APP_NOT_RECOGNIZED)
        assertThat(devMapped.userMessage).doesNotContain("SHA-1")
        assertThat(devMapped.userMessage).doesNotContain("Android OAuth client")
        assertThat(devMapped.userMessage).contains("app publisher")

        val consentMapped = GoogleAuthErrorMapper.map(
            throwable = IllegalStateException("Access blocked: app is currently being tested"),
            packageName = pkg,
            signingSha1 = sha1,
            clientIdSource = ClientIdSource.BUILD_DEFAULT
        )
        assertThat(consentMapped.reason).isEqualTo(AuthErrorReason.ACCESS_BLOCKED_CONSENT)
        assertThat(consentMapped.userMessage).doesNotContain("Google Cloud Console")
        assertThat(consentMapped.userMessage).contains("Allow")
    }

    @Test
    fun `playServicesUnavailableMessage tailors copy to connection result`() {
        assertThat(
            GoogleAuthErrorMapper.playServicesUnavailableMessage(ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED)
        ).contains("update")
        assertThat(
            GoogleAuthErrorMapper.playServicesUnavailableMessage(ConnectionResult.SERVICE_DISABLED)
        ).contains("disabled")
        assertThat(
            GoogleAuthErrorMapper.playServicesUnavailableMessage(ConnectionResult.SERVICE_MISSING)
        ).contains("unavailable")
    }
}
