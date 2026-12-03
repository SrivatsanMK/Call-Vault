package com.callvault.app.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.Modifier
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.auth.GoogleClientIdValidator
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.theme.CallVaultTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GoogleCloudSetupCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val samplePackage = "com.callvault.app"
    private val sampleSha1 = "A1:B2:C3:D4:E5:F6:07:18:29:3A:4B:5C:6D:7E:8F:90:11:22:33:44"

    @Test
    fun `setup card validates input live and enables Save only when valid`() {
        var savedCount = 0

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                var text by remember { mutableStateOf("") }
                val trimmed = text.trim()
                val error = when {
                    trimmed.isEmpty() -> null
                    trimmed.startsWith("GOCSPX-", ignoreCase = true) ->
                        GoogleCloudConfigFormController.CLIENT_SECRET_ERROR
                    GoogleClientIdValidator.isValid(trimmed) -> null
                    else -> GoogleCloudConfigFormController.INVALID_CLIENT_ID_ERROR
                }

                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GoogleCloudSetupCard(
                        inputText = text,
                        inputError = error,
                        isSaved = false,
                        isEditingExisting = false,
                        packageName = samplePackage,
                        signingSha1 = sampleSha1,
                        onInputChange = { text = it },
                        onPaste = { text = GoogleCloudConfigFormController.sanitizePastedClientId(it) },
                        onSaveAndContinue = { savedCount++ },
                        onCancelEdit = null,
                        onShowMessage = {}
                    )
                }
            }
        }

        // Initial empty state: no error shown, Save disabled, Copy buttons present
        composeRule.onNodeWithText("Set up Google Cloud").assertIsDisplayed()
        composeRule.onNodeWithText("Paste the Web application client ID from Google Cloud Console").assertIsDisplayed()
        composeRule.onNodeWithText("Save and continue").assertIsNotEnabled()
        composeRule.onNodeWithText("Paste").assertIsDisplayed().assertIsEnabled()

        composeRule.onNodeWithContentDescription("Copy package name").performScrollTo().assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithContentDescription("Copy SHA-1 fingerprint").performScrollTo().assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText(samplePackage).assertIsDisplayed()
        composeRule.onNodeWithText(sampleSha1).assertIsDisplayed()

        // Invalid input: inline error shown, Save still disabled
        composeRule.onNodeWithText("Web Client ID").performScrollTo().performTextInput("user@gmail.com")
        composeRule.onNodeWithText(GoogleCloudConfigFormController.INVALID_CLIENT_ID_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("Save and continue").assertIsNotEnabled()

        // Secret input (GOCSPX-): secret error shown, Save still disabled
        composeRule.onNodeWithText("Web Client ID").performTextReplacement("GOCSPX-secret123")
        composeRule.onNodeWithText(GoogleCloudConfigFormController.CLIENT_SECRET_ERROR).assertIsDisplayed()
        composeRule.onNodeWithText("Save and continue").assertIsNotEnabled()

        // Valid input: no error, Save enabled, clicking triggers callback
        composeRule.onNodeWithText("Web Client ID")
            .performTextReplacement("123456789012-abc123def.apps.googleusercontent.com")
        composeRule.onNodeWithText(GoogleCloudConfigFormController.INVALID_CLIENT_ID_ERROR).assertDoesNotExist()
        composeRule.onNodeWithText(GoogleCloudConfigFormController.CLIENT_SECRET_ERROR).assertDoesNotExist()
        composeRule.onNodeWithText("Save and continue").assertIsEnabled().performClick()

        assertThat(savedCount).isEqualTo(1)
    }

    @Test
    fun `setup card expands guide and triggers Copy snackbar callback`() {
        val messages = mutableListOf<String>()

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GoogleCloudSetupCard(
                        inputText = "",
                        inputError = null,
                        isSaved = false,
                        isEditingExisting = false,
                        packageName = samplePackage,
                        signingSha1 = sampleSha1,
                        onInputChange = {},
                        onPaste = {},
                        onSaveAndContinue = {},
                        onCancelEdit = null,
                        onShowMessage = { messages.add(it) }
                    )
                }
            }
        }

        // Guide collapsed by default
        composeRule.onNodeWithText("Open Google Cloud Console").assertDoesNotExist()

        // Expand guide
        composeRule.onNodeWithText("How do I get this?").performScrollTo().performClick()
        composeRule.onNodeWithText("2. Enable \"Google Drive API\".").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Open Google Cloud Console").performScrollTo().assertIsDisplayed()

        // Copy buttons trigger snackbar message
        composeRule.onNodeWithContentDescription("Copy package name").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription("Copy SHA-1 fingerprint").performScrollTo().performClick()
        assertThat(messages).containsExactly("Copied", "Copied")
    }

    @Test
    fun `configured row displays masked ID source and Edit Reset actions`() {
        var edited = false
        var reset = false

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                GoogleCloudConfiguredRow(
                    webClientId = "123456789012-abc123def.apps.googleusercontent.com",
                    source = ClientIdSource.USER_ENTERED,
                    showSource = true,
                    onEdit = { edited = true },
                    onReset = { reset = true }
                )
            }
        }

        composeRule.onNodeWithText("Google Cloud client: configured").assertIsDisplayed()
        composeRule.onNodeWithText("1234…com").assertIsDisplayed()
        composeRule.onNodeWithText("• Entered by you").assertIsDisplayed()
        composeRule.onNodeWithText("Edit").assertIsEnabled().performClick()
        composeRule.onNodeWithText("Reset").assertIsEnabled().performClick()

        assertThat(edited).isTrue()
        assertThat(reset).isTrue()
    }
}
