package com.callvault.app.ui.screens.splash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.ui.navigation.Screen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface SplashUiState {
    data object Loading : SplashUiState
    data class NavigateTo(val destination: Screen) : SplashUiState
}

@HiltViewModel
class SplashViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<SplashUiState>(SplashUiState.Loading)
    val uiState: StateFlow<SplashUiState> = _uiState.asStateFlow()

    init {
        determineDestination()
    }

    private fun determineDestination() {
        viewModelScope.launch {
            // Animated entrance max 800ms (< 1s rule)
            delay(800)

            val settings = settingsRepository.settings.first()

            val target = when {
                !settings.onboardingCompleted -> Screen.Onboarding
                !settings.isDriveConnected -> Screen.ConnectDrive(fromOnboarding = true)
                !settings.isFolderSelected -> Screen.SelectFolder(fromOnboarding = true)
                else -> Screen.Dashboard
            }

            _uiState.value = SplashUiState.NavigateTo(target)
        }
    }
}
