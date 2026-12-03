package com.callvault.app

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MainUiState(
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val dynamicColor: Boolean = false,
    val flagSecureEnabled: Boolean = false,
    val biometricLockEnabled: Boolean = false,
    val isBiometricAuthenticated: Boolean = false,
    val shouldAutoPrompt: Boolean = false,
    val isSettingsLoaded: Boolean = false
) {
    val isLocked: Boolean
        get() = biometricLockEnabled && !isBiometricAuthenticated

    val shouldBlockScreenshots: Boolean
        get() = !isSettingsLoaded || flagSecureEnabled || isLocked
}

@HiltViewModel
class MainViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    companion object {
        /** Re-lock the app when it stays in the background for more than 30 seconds. */
        const val RELOCK_BACKGROUND_TIMEOUT_MS = 30_000L
    }

    @VisibleForTesting
    internal var elapsedRealtimeProvider: () -> Long = { SystemClock.elapsedRealtime() }

    private val isBiometricAuthenticatedFlow = MutableStateFlow(false)
    private val shouldAutoPromptFlow = MutableStateFlow(true)
    private var backgroundTimestampMs: Long? = null
    private var hasInitializedColdStartLock = false

    @Volatile
    private var latestSettings: AppSettings = AppSettings()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                latestSettings = settings
                if (!hasInitializedColdStartLock) {
                    hasInitializedColdStartLock = true
                    if (!settings.biometricLockEnabled) {
                        // Lock was not enabled at cold start; keep interactive session unlocked
                        isBiometricAuthenticatedFlow.value = true
                        shouldAutoPromptFlow.value = false
                    }
                } else if (!settings.biometricLockEnabled) {
                    // Turning off lock clears any locked state
                    isBiometricAuthenticatedFlow.value = true
                    shouldAutoPromptFlow.value = false
                    backgroundTimestampMs = null
                }
            }
        }
    }

    val uiState: StateFlow<MainUiState> = combine(
        settingsRepository.settings,
        isBiometricAuthenticatedFlow,
        shouldAutoPromptFlow
    ) { settings, isAuthenticated, shouldAutoPrompt ->
        MainUiState(
            themePreference = settings.themeMode,
            dynamicColor = false,
            flagSecureEnabled = settings.flagSecureEnabled,
            biometricLockEnabled = settings.biometricLockEnabled,
            isBiometricAuthenticated = isAuthenticated,
            shouldAutoPrompt = shouldAutoPrompt,
            isSettingsLoaded = true
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MainUiState()
    )

    fun onAppBackgrounded() {
        backgroundTimestampMs = elapsedRealtimeProvider()
    }

    fun onAppForegrounded() {
        val stopTs = backgroundTimestampMs
        backgroundTimestampMs = null
        if (!latestSettings.biometricLockEnabled) return
        if (stopTs != null) {
            val elapsedMs = elapsedRealtimeProvider() - stopTs
            if (elapsedMs > RELOCK_BACKGROUND_TIMEOUT_MS) {
                isBiometricAuthenticatedFlow.value = false
                shouldAutoPromptFlow.value = true
            }
        }
    }

    fun onBiometricPromptLaunched() {
        shouldAutoPromptFlow.value = false
    }

    fun setBiometricAuthenticated(authenticated: Boolean) {
        isBiometricAuthenticatedFlow.value = authenticated
        if (authenticated) {
            shouldAutoPromptFlow.value = false
            backgroundTimestampMs = null
        }
    }

    /**
     * Recovery path when OS screen lock/biometrics were removed externally while Vault Lock was
     * enabled, preventing permanent lockout.
     */
    fun unlockAfterOsCredentialRemoval() {
        isBiometricAuthenticatedFlow.value = true
        shouldAutoPromptFlow.value = false
        backgroundTimestampMs = null
        viewModelScope.launch {
            settingsRepository.setBiometricLockEnabled(false)
        }
    }
}
