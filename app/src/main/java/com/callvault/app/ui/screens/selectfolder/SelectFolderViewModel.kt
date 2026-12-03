package com.callvault.app.ui.screens.selectfolder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.callvault.app.R
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.profile.DeviceQuirk
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.CandidateFolder
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.TestAccessResult
import com.callvault.app.util.RedactingLogger
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SelectFolderUiState(
    val selectedUri: String? = null,
    val selectedDisplayName: String? = null,
    val accessState: AccessState = AccessState.OK,
    val candidateFolders: List<CandidateFolder> = emptyList(),
    val isAutoDetecting: Boolean = false,
    val hasAttemptedAutoDetect: Boolean = false,
    val isProtectedDialerDevice: Boolean = false,
    val testResult: TestAccessResult? = null,
    val isTesting: Boolean = false,
    val permissionDeniedRationale: Boolean = false
)

private data class LocalFolderState(
    val candidates: List<CandidateFolder> = emptyList(),
    val isAutoDetecting: Boolean = false,
    val hasAttemptedAutoDetect: Boolean = false,
    val testResult: TestAccessResult? = null,
    val isTesting: Boolean = false,
    val permissionDeniedRationale: Boolean = false
)

@HiltViewModel
class SelectFolderViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val folderAccessManager: FolderAccessManager,
    private val settingsRepository: SettingsRepository,
    private val deviceProfileManager: DeviceProfileManager
) : ViewModel() {

    private val localStateFlow = MutableStateFlow(LocalFolderState())

    @VisibleForTesting
    internal var audioPermissionChecker: () -> Boolean = {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        try {
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
    }

    private val isProtectedDialerDevice: Boolean = runCatching {
        deviceProfileManager.getProfileForCurrentDevice()
            .quirks
            .contains(DeviceQuirk.PROTECTED_APP_DIALER)
    }.getOrDefault(false)

    val uiState: StateFlow<SelectFolderUiState> = combine(
        settingsRepository.settings,
        folderAccessManager.accessState,
        localStateFlow
    ) { settings, accessState, local ->
        SelectFolderUiState(
            selectedUri = settings.selectedFolderUri,
            selectedDisplayName = settings.selectedFolderDisplayName,
            accessState = accessState,
            candidateFolders = local.candidates,
            isAutoDetecting = local.isAutoDetecting,
            hasAttemptedAutoDetect = local.hasAttemptedAutoDetect,
            isProtectedDialerDevice = isProtectedDialerDevice,
            testResult = local.testResult,
            isTesting = local.isTesting,
            permissionDeniedRationale = local.permissionDeniedRationale
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SelectFolderUiState(isProtectedDialerDevice = isProtectedDialerDevice)
    )

    fun startAutoDetect() {
        viewModelScope.launch {
            RedactingLogger.i("SelectFolder", "Starting auto-detection of call recording folder")
            localStateFlow.update { it.copy(isAutoDetecting = true, testResult = null) }
            val candidates = folderAccessManager.autoDetectFolders().take(1)
            val detected = candidates.firstOrNull()
            if (detected != null) {
                val safUri = detected.safTreeUri
                if (!safUri.isNullOrBlank()) {
                    folderAccessManager.selectSafFolder(safUri.toUri(), detected.displayName)
                } else {
                    folderAccessManager.selectMediaStoreFolder(detected.relativePath, detected.displayName)
                }
                WorkScheduler.scheduleReconciliationWorker(context, settingsRepository)
            }
            localStateFlow.update {
                it.copy(
                    candidates = candidates,
                    isAutoDetecting = false,
                    hasAttemptedAutoDetect = true
                )
            }
        }
    }

    fun selectCandidateFolder(candidate: CandidateFolder) {
        viewModelScope.launch {
            RedactingLogger.i("SelectFolder", "User selected candidate folder")
            val safUri = candidate.safTreeUri
            if (!safUri.isNullOrBlank()) {
                folderAccessManager.selectSafFolder(safUri.toUri(), candidate.displayName)
            } else {
                folderAccessManager.selectMediaStoreFolder(candidate.relativePath, candidate.displayName)
            }
            WorkScheduler.scheduleReconciliationWorker(context, settingsRepository)
            localStateFlow.update { it.copy(testResult = null) }
        }
    }

    fun onSafUriPicked(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            RedactingLogger.i("SelectFolder", "User picked SAF directory URI")
            val fallbackName = try {
                context.getString(R.string.select_folder_custom_name)
            } catch (_: Exception) {
                "Custom Folder"
            }
            val displayName = uri.lastPathSegment
                ?.substringAfterLast(':')
                ?.trim()
                ?.ifBlank { null }
                ?: fallbackName
            folderAccessManager.selectSafFolder(uri, displayName)
            WorkScheduler.scheduleReconciliationWorker(context, settingsRepository)
            localStateFlow.update { it.copy(testResult = null) }
        }
    }

    fun runAccessTest() {
        viewModelScope.launch {
            localStateFlow.update { it.copy(isTesting = true) }
            val result = folderAccessManager.testCurrentAccess()
            localStateFlow.update { it.copy(testResult = result, isTesting = false) }
        }
    }

    fun onPermissionDenied() {
        localStateFlow.update { it.copy(permissionDeniedRationale = true) }
    }

    fun dismissPermissionRationale() {
        localStateFlow.update { it.copy(permissionDeniedRationale = false) }
    }

    fun refreshAccess() {
        if (audioPermissionChecker()) {
            localStateFlow.update { it.copy(permissionDeniedRationale = false) }
        }
        folderAccessManager.verifyCurrentAccess()
    }
}
