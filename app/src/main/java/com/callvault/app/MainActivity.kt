package com.callvault.app

import android.app.KeyguardManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.liquidGlassSurface
import com.callvault.app.ui.navigation.CallVaultAppNavigation
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private lateinit var biometricPrompt: BiometricPrompt
    private var isBiometricPromptShowing = false
    @Volatile
    private var latestIsSettingsLoaded = false
    private var biometricUnavailableReason by mutableStateOf<Int?>(null)
    private var canBypassWithoutDeviceCredential by mutableStateOf(false)
    private var pendingNotificationDestination by mutableStateOf<String?>(null)

    private val processLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            viewModel.onAppBackgrounded()
        }

        override fun onStart(owner: LifecycleOwner) {
            viewModel.onAppForegrounded()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Install Android 12+ SplashScreen and hold until initial settings state is loaded
        val splashScreen = installSplashScreen()
        splashScreen.setKeepOnScreenCondition { !latestIsSettingsLoaded }

        // Edge-to-edge layout & predictive back support
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        extractNotificationDestination(intent)

        // Register BiometricPrompt once per Activity instance so rotation preserves callbacks
        biometricPrompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    isBiometricPromptShowing = false
                    biometricUnavailableReason = null
                    viewModel.setBiometricAuthenticated(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    isBiometricPromptShowing = false
                    // Remain locked on BiometricLockScreen with Unlock button; do not auto-reprompt
                }
            }
        )

        ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(uiState.isSettingsLoaded) {
                latestIsSettingsLoaded = uiState.isSettingsLoaded
            }

            // Block screenshots & recent-apps thumbnail until settings load or while locked / FLAG_SECURE enabled
            LaunchedEffect(uiState.shouldBlockScreenshots) {
                if (uiState.shouldBlockScreenshots) {
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_SECURE,
                        WindowManager.LayoutParams.FLAG_SECURE
                    )
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            // Trigger biometric prompt once per lock episode (cold start or >30s background); never loop on cancel
            LaunchedEffect(uiState.isSettingsLoaded, uiState.isLocked, uiState.shouldAutoPrompt) {
                if (uiState.isSettingsLoaded && uiState.isLocked && uiState.shouldAutoPrompt && !isBiometricPromptShowing) {
                    viewModel.onBiometricPromptLaunched()
                    promptBiometricAuth()
                }
            }

            CallVaultTheme(
                themePreference = uiState.themePreference,
                dynamicColor = uiState.dynamicColor
            ) {
                Surface(
                    color = Color.Transparent,
                    modifier = Modifier.fillMaxSize()
                ) {
                    when {
                        !uiState.isSettingsLoaded -> {
                            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
                        }
                        uiState.isLocked -> {
                            BiometricLockScreen(
                                onUnlockClick = { promptBiometricAuth() },
                                isBiometricUnavailable = biometricUnavailableReason != null,
                                canBypassWithoutDeviceCredential = canBypassWithoutDeviceCredential,
                                onOpenSecuritySettings = { openDeviceSecuritySettings() },
                                onDisableLockAndUnlock = {
                                    biometricUnavailableReason = null
                                    viewModel.unlockAfterOsCredentialRemoval()
                                }
                            )
                        }
                        else -> {
                            CallVaultAppNavigation(
                                pendingNotificationDestination = pendingNotificationDestination,
                                onNotificationDestinationConsumed = { pendingNotificationDestination = null }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (viewModel.uiState.value.isLocked && biometricUnavailableReason != null) {
            refreshBiometricAvailability()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractNotificationDestination(intent)
    }

    private fun extractNotificationDestination(intent: Intent?) {
        val dest = intent?.getStringExtra(NotificationHelper.EXTRA_NAVIGATE_TO)
        if (!dest.isNullOrBlank()) {
            pendingNotificationDestination = dest
            intent.removeExtra(NotificationHelper.EXTRA_NAVIGATE_TO)
        }
    }

    override fun onDestroy() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(processLifecycleObserver)
        super.onDestroy()
    }

    private fun refreshBiometricAvailability(): Int {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth == BiometricManager.BIOMETRIC_SUCCESS) {
            biometricUnavailableReason = null
            canBypassWithoutDeviceCredential = false
        } else {
            val keyguardManager = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
            val hasDeviceSecure = keyguardManager?.isDeviceSecure == true
            biometricUnavailableReason = canAuth
            canBypassWithoutDeviceCredential = !hasDeviceSecure ||
                canAuth == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ||
                canAuth == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE
        }
        return canAuth
    }

    private fun openDeviceSecuritySettings() {
        try {
            startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
                RedactingLogger.w("MainActivity", "Unable to open device security settings")
            }
        }
    }

    private fun promptBiometricAuth() {
        if (isBiometricPromptShowing) return
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

        val canAuth = refreshBiometricAvailability()
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            RedactingLogger.w("MainActivity", "Biometric/device credential unavailable while locked (status=$canAuth)")
            return
        }

        isBiometricPromptShowing = true

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.biometric_prompt_title, getString(R.string.app_name)))
            .setSubtitle(getString(R.string.biometric_prompt_subtitle))
            .setAllowedAuthenticators(authenticators)
            .build()

        try {
            biometricPrompt.authenticate(promptInfo)
        } catch (e: Exception) {
            isBiometricPromptShowing = false
            RedactingLogger.e("MainActivity", "Failed to show biometric prompt", e)
        }
    }
}

@Composable
internal fun BiometricLockScreen(
    onUnlockClick: () -> Unit,
    modifier: Modifier = Modifier,
    isBiometricUnavailable: Boolean = false,
    canBypassWithoutDeviceCredential: Boolean = false,
    onOpenSecuritySettings: () -> Unit = {},
    onDisableLockAndUnlock: () -> Unit = {}
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxSize()
    ) {
        LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp)
        ) {
            CvCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(72.dp)
                            .liquidGlassSurface(
                                shape = androidx.compose.foundation.shape.CircleShape,
                                isStrong = true,
                                shadowElevation = 6.dp
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = stringResource(R.string.biometric_locked_cd),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Text(
                        text = if (isBiometricUnavailable) {
                            stringResource(R.string.biometric_unavailable_title)
                        } else {
                            stringResource(R.string.biometric_locked_title, stringResource(R.string.app_name))
                        },
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = if (isBiometricUnavailable) {
                            stringResource(R.string.biometric_unavailable_message)
                        } else {
                            stringResource(R.string.biometric_locked_message)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(28.dp))

                    if (isBiometricUnavailable) {
                        PrimaryButton(
                            text = stringResource(R.string.biometric_open_security_settings),
                            fullWidth = true,
                            onClick = onOpenSecuritySettings
                        )
                        if (canBypassWithoutDeviceCredential) {
                            Spacer(modifier = Modifier.height(12.dp))
                            SecondaryButton(
                                text = stringResource(R.string.biometric_unlock_without_lock),
                                fullWidth = true,
                                onClick = onDisableLockAndUnlock
                            )
                        } else {
                            Spacer(modifier = Modifier.height(12.dp))
                            SecondaryButton(
                                text = stringResource(R.string.action_retry),
                                fullWidth = true,
                                onClick = onUnlockClick
                            )
                        }
                    } else {
                        PrimaryButton(
                            text = stringResource(R.string.biometric_unlock_button),
                            icon = Icons.Default.Fingerprint,
                            fullWidth = true,
                            onClick = onUnlockClick
                        )
                    }
                }
            }
        }
    }
}

@Preview(
    name = "Biometric Lock - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun BiometricLockLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        BiometricLockScreen(onUnlockClick = {})
    }
}

@Preview(
    name = "Biometric Lock - Light 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun BiometricLockLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        BiometricLockScreen(onUnlockClick = {})
    }
}

@Preview(
    name = "Biometric Lock - Dark 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun BiometricLockDark1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        BiometricLockScreen(onUnlockClick = {})
    }
}

@Preview(
    name = "Biometric Lock - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun BiometricLockDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        BiometricLockScreen(onUnlockClick = {})
    }
}
