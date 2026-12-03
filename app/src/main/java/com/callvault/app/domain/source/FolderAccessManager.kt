package com.callvault.app.domain.source

import android.net.Uri
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class TestAccessResult(
    val isSuccess: Boolean,
    val totalFound: Int,
    val sampleFiles: List<TestSampleAudioFile>,
    val errorMessage: String? = null
)

data class TestSampleAudioFile(
    val maskedName: String,
    val extension: String,
    val sizeBytes: Long
)

@Singleton
class FolderAccessManager @Inject constructor(
    private val mediaStoreSource: MediaStoreRecordingSource,
    private val safSource: SafRecordingSource,
    private val settingsRepository: SettingsRepository,
    private val notificationHelper: NotificationHelper
) {

    private val _accessState = MutableStateFlow(AccessState.OK)
    val accessState: StateFlow<AccessState> = _accessState.asStateFlow()

    private val _isSafActiveFallback = MutableStateFlow(false)
    val isSafActiveFallback: StateFlow<Boolean> = _isSafActiveFallback.asStateFlow()

    private var hasShownFolderPermissionNotification = false
    private val stateLock = Any()
    private val stateGeneration = AtomicLong(0L)
    @Volatile
    private var verifyJob: Job? = null

    init {
        // Initial verification on app start
        verifyCurrentAccess()
    }

    /**
     * Updates the access state and, if backup is enabled and the source is inaccessible,
     * triggers the folder permission loss notification at most once per episode.
     * Resets the notification episode once access returns to AccessState.OK.
     */
    fun updateAccessState(newState: AccessState, backupEnabled: Boolean = false) {
        synchronized(stateLock) {
            stateGeneration.incrementAndGet()
            verifyJob?.cancel()
            applyAccessStateLocked(newState, backupEnabled)
        }
    }

    private fun applyAccessStateLocked(newState: AccessState, backupEnabled: Boolean) {
        _accessState.value = newState
        if (newState == AccessState.OK) {
            hasShownFolderPermissionNotification = false
        } else if (backupEnabled && (newState == AccessState.PERMISSION_REVOKED || newState == AccessState.FOLDER_MISSING || newState == AccessState.NO_PERMISSION)) {
            if (!hasShownFolderPermissionNotification) {
                hasShownFolderPermissionNotification = true
                notificationHelper.showFolderPermissionRequired()
            }
        }
    }

    fun setAccessStateNoPermission(backupEnabled: Boolean = false) {
        updateAccessState(AccessState.NO_PERMISSION, backupEnabled = backupEnabled)
    }

    fun verifyCurrentAccess() {
        verifyJob?.cancel()
        val genAtStart = stateGeneration.get()
        verifyJob = CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            val settings = settingsRepository.settings.first()
            val folderConfig = FolderConfig.fromSettings(settings)

            val state = if (settings.selectedFolderUri.isNullOrBlank()) {
                AccessState.NO_PERMISSION
            } else {
                val activeSource = getActiveSource()
                activeSource.isAccessible(folderConfig)
            }

            synchronized(stateLock) {
                if (stateGeneration.get() != genAtStart) {
                    return@launch
                }
                RedactingLogger.i("FolderAccessManager", "Verified access state: $state")
                applyAccessStateLocked(state, backupEnabled = settings.backupEnabled)
            }
        }
    }

    suspend fun autoDetectFolders(): List<CandidateFolder> {
        val mediaStoreCandidates = mediaStoreSource.findCandidateFolders()
        if (mediaStoreCandidates.isNotEmpty()) {
            return mediaStoreCandidates.take(1)
        }
        val persistedSafCandidate = safSource.findPersistedCallRecordingFolder()
        return listOfNotNull(persistedSafCandidate)
    }

    suspend fun selectSafFolder(uri: Uri, displayName: String?) {
        safSource.takePersistablePermission(uri)
        val name = displayName ?: uri.lastPathSegment ?: "Selected Folder"
        settingsRepository.setSelectedFolderUri(uri.toString(), name)
        verifyCurrentAccess()
    }

    suspend fun selectMediaStoreFolder(relativePath: String, displayName: String?) {
        mediaStoreSource.targetFolderRelativePath = relativePath
        val name = displayName ?: relativePath.substringAfterLast('/', relativePath)
        settingsRepository.setSelectedFolderUri(relativePath, name)
        verifyCurrentAccess()
    }

    suspend fun testCurrentAccess(updateState: Boolean = true): TestAccessResult {
        val settings = settingsRepository.settings.first()
        val folderConfig = FolderConfig.fromSettings(settings)

        if (settings.selectedFolderUri.isNullOrBlank()) {
            return TestAccessResult(
                isSuccess = false,
                totalFound = 0,
                sampleFiles = emptyList(),
                errorMessage = "No folder configured yet."
            )
        }

        val activeSource: RecordingSource = getActiveSource()
        val currentState = activeSource.isAccessible(folderConfig)
        if (updateState) {
            updateAccessState(currentState, backupEnabled = settings.backupEnabled)
        }

        if (currentState != AccessState.OK) {
            return TestAccessResult(
                isSuccess = false,
                totalFound = 0,
                sampleFiles = emptyList(),
                errorMessage = "Access check failed: ${currentState.displayName}"
            )
        }

        val (samples, totalFound) = activeSource.testAccessWithTotal(folderConfig, sampleLimit = 5)
        val maskedSamples = samples.mapIndexed { index, rec ->
            TestSampleAudioFile(
                maskedName = "Recording_${index + 1}.${rec.fileFormat}",
                extension = rec.fileFormat.uppercase(),
                sizeBytes = rec.fileSize
            )
        }

        return TestAccessResult(
            isSuccess = true,
            totalFound = totalFound,
            sampleFiles = maskedSamples
        )
    }

    @androidx.annotation.VisibleForTesting
    internal var customActiveSource: RecordingSource? = null

    /**
     * Returns the SAF source when the user picked a SAF tree URI (`content://...`) AND
     * [getActiveSource] selected MediaStore (for example because older files existed in MediaStore),
     * so content-trigger and foreground scans still rescan the SAF folder for unindexed files.
     */
    internal fun getSafSourceIfApplicable(
        config: FolderConfig,
        activeSource: RecordingSource
    ): RecordingSource? {
        if (config.folderUri?.startsWith("content://") != true) return null
        if (customActiveSource != null && activeSource === customActiveSource) return null
        if (activeSource === safSource) return null
        return safSource
    }

    suspend fun getActiveSource(): RecordingSource {
        customActiveSource?.let { return it }
        val settings = settingsRepository.settings.first()
        val uriStr = settings.selectedFolderUri

        if (uriStr?.startsWith("content://") == true) {
            val config = FolderConfig.fromSettings(settings)
            if (safSource.isAccessible(config) != AccessState.OK) {
                _isSafActiveFallback.value = true
                return safSource
            }
            // If user chose via SAF, test if MediaStore returns 0 files for that folder path
            val relPath = config.targetRelativePath
            if (!relPath.isNullOrBlank() && mediaStoreSource.isAccessible(config) == AccessState.OK) {
                val mediaStoreFiles = mediaStoreSource.testAccess(config, limit = 1)
                if (mediaStoreFiles.isEmpty()) {
                    // MediaStore returned zero files: auto-activate SAF source for file-only recorder!
                    _isSafActiveFallback.value = true
                    RedactingLogger.i("FolderAccessManager", "MediaStore returned zero files for '$relPath'. Auto-activating SAF source for file-only recorder.")
                    return safSource
                } else {
                    _isSafActiveFallback.value = false
                    return mediaStoreSource
                }
            }
            _isSafActiveFallback.value = true
            return safSource
        } else {
            _isSafActiveFallback.value = false
            return mediaStoreSource
        }
    }
}
