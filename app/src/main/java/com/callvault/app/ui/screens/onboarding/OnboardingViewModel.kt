package com.callvault.app.ui.screens.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.callvault.app.domain.auth.GoogleClientConfigProvider
import com.callvault.app.domain.auth.GoogleClientIdValidator
import com.callvault.app.domain.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    googleClientConfigProvider: GoogleClientConfigProvider
) : ViewModel() {

    val hasValidClientId: StateFlow<Boolean> = googleClientConfigProvider.webClientIdFlow
        .map { id -> !id.isNullOrBlank() && GoogleClientIdValidator.isValid(id) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = false
        )

    fun markOnboardingCompleted() {
        viewModelScope.launch {
            settingsRepository.setOnboardingCompleted(true)
        }
    }
}
