package com.callvault.app.ui.screens.settings

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.biometric.BiometricManager
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.callvault.app.BuildConfig
import com.callvault.app.R
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.repository.PipelineDiagnosticsRepository
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProvider
import com.callvault.app.domain.diagnostics.BackgroundPowerAssessment
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.model.RetryScheduleValidation
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.usecase.EnableBackupUseCase
import com.callvault.app.ui.components.GoogleCloudConfigFormController
import com.callvault.app.ui.components.GoogleCloudConfigState
import com.callvault.app.util.RedactingLogger
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class FolderTestResult(
    val isTesting: Boolean = false,
    val isSuccess: Boolean? = null,
    val fileCount: Int = 0,
    val message: String? = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val uploadRepository: UploadRepository,
    private val recordingDao: RecordingDao,
    private val recordingScanner: RecordingScanner,
    private val googleAuthManager: GoogleAuthManager,
    private val folderAccessManager: FolderAccessManager,
    private val enableBackupUseCase: EnableBackupUseCase,
    googleClientConfigProvider: GoogleClientConfigProvider,
    private val retryScheduler: RetryScheduler
) : ViewModel() {

    private val cloudConfigController = GoogleCloudConfigFormController(
        settingsRepository = settingsRepository,
        googleClientConfigProvider = googleClientConfigProvider
    )

    val googleCloudConfig: StateFlow<GoogleCloudConfigState> = cloudConfigController.state.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = GoogleCloudConfigState()
    )

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AppSettings()
    )

    val folderAccessState: StateFlow<AccessState> = folderAccessManager.accessState

    @OptIn(ExperimentalCoroutinesApi::class)
    val olderRecordingsCount: StateFlow<Int> = settingsRepository.settings
        .map { it.backupFirstEnabledTimestamp }
        .distinctUntilChanged()
        .flatMapLatest { ts ->
            if (ts > 0L) recordingDao.observePreSetupSkippedCount(ts) else flowOf(0)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = 0
        )

    val isBackfillInProgress: StateFlow<Boolean> = settingsRepository.settings
        .map { it.backupEnabled && it.backupExistingRecordings && it.existingBackfillPending }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = false
        )

    private val _folderTestResult = MutableStateFlow(FolderTestResult())
    val folderTestResult: StateFlow<FolderTestResult> = _folderTestResult.asStateFlow()

    private val _retryingCount = MutableStateFlow<Int?>(null)
    val retryingCount: StateFlow<Int?> = _retryingCount.asStateFlow()

    val failedCount: StateFlow<Int> = uploadRepository.dashboardCounters
        .map { it.failedCount }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = 0
        )

    private val _biometricCapabilityError = MutableStateFlow<String?>(null)
    val biometricCapabilityError: StateFlow<String?> = _biometricCapabilityError.asStateFlow()

    @VisibleForTesting
    internal var canAuthenticateCheck: () -> Int = {
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
    }

    /**
     * Bug-2 & Bug-3 fix: uses shared EnableBackupUseCase which enforces that BOTH Drive
     * is connected AND a folder is selected, and atomically records backupFirstEnabledTimestamp
     * before backup is turned ON.
     */
    fun setAutomaticBackup(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) {
                val success = enableBackupUseCase()
                if (success) {
                    WorkScheduler.scheduleAllWork(context, settingsRepository)
                    val updated = settingsRepository.settings.first()
                    if (updated.backupExistingRecordings && updated.existingBackfillPending) {
                        WorkScheduler.scheduleExistingBackfillScan(context)
                    }
                    retryScheduler.scheduleNextWakeup()
                }
            } else {
                settingsRepository.setBackupEnabled(false)
                WorkScheduler.cancelUploadWork(context)
                WorkScheduler.cancelReconciliationWorker(context)
                WorkScheduler.cancelExistingBackfillScan(context)
                RetryScheduler.cancelWakeup(context)
            }
        }
    }

    fun setThemeMode(theme: ThemePreference) {
        viewModelScope.launch {
            settingsRepository.setThemeMode(theme)
        }
    }

    /**
     * When the upload network choice changes, persist wifiOnly and re-enqueue upload work
     * with REPLACE so the updated WorkManager network constraint (UNMETERED vs CONNECTED)
     * takes effect immediately.
     */
    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setWifiOnly(enabled)
            // REPLACE so WorkManager immediately applies the updated network constraint
            WorkScheduler.scheduleUploadWork(
                context = context,
                settingsRepository = settingsRepository,
                policy = androidx.work.ExistingWorkPolicy.REPLACE
            )
            retryScheduler.scheduleNextWakeup()
        }
    }

    fun setMobileAndWifi(enabled: Boolean) {
        setWifiOnly(!enabled)
    }

    fun setRetryEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val current = settingsRepository.settings.first()
            settingsRepository.setRetryEnabled(enabled)
            retryScheduler.recalculateForRetrySettingsChange(
                newRetryEnabled = enabled,
                newScheduleMinutes = current.retryScheduleMinutes
            )
        }
    }

    fun setRetryScheduleMinutes(minutes: List<Int>): RetryScheduleValidation {
        val validation = RetryScheduleConfig.validateEntries(minutes)
        if (validation is RetryScheduleValidation.Valid) {
            viewModelScope.launch {
                val current = settingsRepository.settings.first()
                settingsRepository.setRetryScheduleMinutes(validation.entriesMinutes)
                retryScheduler.recalculateForRetrySettingsChange(
                    newRetryEnabled = current.retryEnabled,
                    newScheduleMinutes = validation.entriesMinutes
                )
            }
        }
        return validation
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setNotificationsEnabled(enabled)
        }
    }

    fun setNotifyDetected(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setNotifyDetected(enabled)
        }
    }

    fun setNotifyStarted(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setNotifyStarted(enabled)
        }
    }

    fun setNotifyCompleted(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setNotifyCompleted(enabled)
        }
    }

    fun setNotifyFailed(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setNotifyFailed(enabled)
        }
    }

    fun setMaskFilenames(enabled: Boolean) {
        viewModelScope.launch {
            RedactingLogger.i("Settings", "Toggled filename masking to $enabled")
            settingsRepository.setMaskFilenames(enabled)
        }
    }

    fun setFlagSecureEnabled(enabled: Boolean) {
        viewModelScope.launch {
            RedactingLogger.i("Settings", "Toggled FLAG_SECURE to $enabled")
            settingsRepository.setFlagSecureEnabled(enabled)
        }
    }

    fun setBiometricLockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (!enabled) {
                _biometricCapabilityError.value = null
                RedactingLogger.i("Settings", "Toggled Biometric Lock to false")
                settingsRepository.setBiometricLockEnabled(false)
                return@launch
            }

            when (val status = canAuthenticateCheck()) {
                BiometricManager.BIOMETRIC_SUCCESS -> {
                    _biometricCapabilityError.value = null
                    RedactingLogger.i("Settings", "Toggled Biometric Lock to true")
                    settingsRepository.setBiometricLockEnabled(true)
                }
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                    RedactingLogger.w("Settings", "Cannot enable biometric lock: no screen lock or biometrics enrolled")
                    _biometricCapabilityError.value = str(
                        R.string.settings_biometric_not_enrolled,
                        "Your device does not have a screen lock (PIN, pattern, password) or biometric set up. Configure a screen lock in Android Settings first."
                    )
                }
                else -> {
                    RedactingLogger.w("Settings", "Cannot enable biometric lock: capability unavailable (status=$status)")
                    _biometricCapabilityError.value = str(
                        R.string.settings_biometric_unavailable,
                        "Screen lock authentication is unavailable on this device. Ensure a screen lock is enabled in Android Settings."
                    )
                }
            }
        }
    }

    fun clearBiometricCapabilityError() {
        _biometricCapabilityError.value = null
    }

    fun setBackupExistingRecordings(enabled: Boolean) {
        viewModelScope.launch {
            val previous = settingsRepository.settings.first()
            RedactingLogger.i("Settings", "Toggled backup of existing recordings to $enabled")
            settingsRepository.setBackupExistingRecordings(enabled)
            if (enabled) {
                settingsRepository.setExistingBackfillPending(true)
                if (previous.backupEnabled) {
                    WorkScheduler.scheduleExistingBackfillScan(context)
                }
            } else {
                settingsRepository.setExistingBackfillPending(false)
                if (previous.backupExistingRecordings) {
                    WorkScheduler.cancelExistingBackfillScan(context)
                    if (previous.backupFirstEnabledTimestamp > 0L) {
                        val revertedCount = uploadRepository.revertUnstartedPreSetupUploads(
                            previous.backupFirstEnabledTimestamp
                        )
                        if (revertedCount > 0) {
                            RedactingLogger.i(
                                "Settings",
                                "Reverted $revertedCount unstarted pre-setup uploads after turning off existing-recordings backup"
                            )
                        }
                    }
                }
            }
        }
    }

    fun retryFailedUploads() {
        viewModelScope.launch {
            val count = uploadRepository.retryAllFailedUploads()
            _retryingCount.value = count
            if (count > 0) {
                WorkScheduler.scheduleUploadWork(
                    context = context,
                    settingsRepository = settingsRepository,
                    isExpedited = true,
                    policy = androidx.work.ExistingWorkPolicy.REPLACE
                )
                retryScheduler.scheduleNextWakeup()
            }
        }
    }

    fun disconnectGoogleAccount() {
        viewModelScope.launch {
            googleAuthManager.disconnect(context)
            WorkScheduler.cancelReconciliationWorker(context)
        }
    }

    fun onClientIdInputChange(newText: String) {
        cloudConfigController.onInputChange(newText)
    }

    fun pasteClientId(rawText: String) {
        cloudConfigController.onPaste(rawText)
    }

    fun startEditingClientId() {
        cloudConfigController.startEditing(googleCloudConfig.value.webClientId)
    }

    fun cancelEditingClientId() {
        cloudConfigController.cancelEditing()
    }

    fun saveGoogleWebClientId() {
        cloudConfigController.saveClientId(
            scope = viewModelScope,
            isConnectedCheck = ::isDriveCurrentlyConnected
        )
    }

    fun resetGoogleWebClientId() {
        cloudConfigController.resetClientId(
            scope = viewModelScope,
            isConnectedCheck = ::isDriveCurrentlyConnected
        )
    }

    fun confirmPendingClientIdAction() {
        cloudConfigController.confirmPendingAction(
            scope = viewModelScope,
            disconnectFlow = { googleAuthManager.disconnect(context) }
        )
    }

    fun dismissPendingClientIdAction() {
        cloudConfigController.dismissPendingAction()
    }

    private suspend fun isDriveCurrentlyConnected(): Boolean {
        return googleAuthManager.authState.value == AuthState.CONNECTED ||
            !settingsRepository.settings.first().googleAccountEmail.isNullOrBlank()
    }

    fun testFolderAccess() {
        viewModelScope.launch {
            _folderTestResult.value = FolderTestResult(isTesting = true)
            try {
                val result = folderAccessManager.testCurrentAccess()
                if (result.isSuccess) {
                    _folderTestResult.value = FolderTestResult(
                        isTesting = false,
                        isSuccess = true,
                        fileCount = result.totalFound,
                        message = plural(
                            R.plurals.settings_folder_test_confirmed,
                            result.totalFound,
                            "Access confirmed: ${result.totalFound} audio recordings verified",
                            result.totalFound
                        )
                    )
                } else {
                    _folderTestResult.value = FolderTestResult(
                        isTesting = false,
                        isSuccess = false,
                        fileCount = 0,
                        message = result.errorMessage ?: str(
                            R.string.settings_folder_test_failed,
                            "Access check failed"
                        )
                    )
                }
            } catch (e: Exception) {
                val unknownErr = str(R.string.settings_folder_unknown_error, "Unknown error")
                val errText = e.localizedMessage ?: unknownErr
                _folderTestResult.value = FolderTestResult(
                    isTesting = false,
                    isSuccess = false,
                    message = str(
                        R.string.settings_folder_test_error,
                        "Error testing folder: $errText",
                        errText
                    )
                )
            }
        }
    }

    private fun str(@StringRes resId: Int, fallback: String, vararg args: Any): String {
        return try {
            if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun plural(@PluralsRes resId: Int, quantity: Int, fallback: String, vararg args: Any): String {
        return try {
            context.resources.getQuantityString(resId, quantity, *args)
        } catch (_: Exception) {
            fallback
        }
    }

    suspend fun generateRedactedDiagnosticLog(): String {
        val s = settingsRepository.settings.first()
        val counters = uploadRepository.dashboardCounters.first()
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isBatteryExempt = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
        val isAppBgRestricted = PipelineDiagnosticsRepository.isAppBackgroundRestricted(context)
        val standbyBucket = BackgroundPowerAssessment.readAppStandbyBucket(context)
        val areNotifsEnabled = try {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: Exception) {
            true
        }
        val folderState = folderAccessManager.accessState.value
        val safFallbackActive = folderAccessManager.isSafActiveFallback.value

        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
        val timestamp = sdf.format(Date())

        return RedactingLogger.redact(
            buildString {
                appendLine("========================================")
                appendLine(
                    context.getString(
                        R.string.settings_diagnostic_log_header,
                        context.getString(R.string.app_name)
                    )
                )
                appendLine("Generated: $timestamp")
                appendLine("========================================")
                appendLine("App Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                appendLine("Device Manufacturer: ${Build.MANUFACTURER?.uppercase() ?: "UNKNOWN"}")
                appendLine("Device Model: ${Build.MODEL ?: "UNKNOWN"}")
                appendLine("Android SDK Version: ${Build.VERSION.SDK_INT}")
                appendLine("----------------------------------------")
                appendLine("Cloud Connection: ${if (s.isDriveConnected) "Connected (Active)" else "Disconnected"}")
                appendLine("Auth State: ${googleAuthManager.authState.value}")
                appendLine("Last Auth Failure Category: ${googleAuthManager.diagnostics.value.lastFailureCategory?.label ?: "none"}")
                appendLine("Drive Folder Configured: ${!s.driveFolderId.isNullOrBlank()}")
                appendLine("Folder Access Status: $folderState")
                appendLine("Folder Selected: ${s.isFolderSelected}")
                appendLine("SAF Auto-Fallback Active: $safFallbackActive")
                appendLine("Automatic Backup: ${if (s.backupEnabled) "ON" else "OFF"}")
                appendLine("Upload over: ${if (s.wifiOnly) "Wi-Fi only" else "Mobile data & Wi-Fi"}")
                appendLine("Automatic Retries: ${if (s.retryEnabled) "ON" else "OFF"}")
                appendLine("Retry Schedule: ${RetryScheduleConfig.formatScheduleSummary(s.retryScheduleMinutes)} (${s.retryScheduleMinutes.joinToString(",")} min)")
                appendLine("Battery Optimization Exempt: $isBatteryExempt")
                appendLine("OS Background Restricted: $isAppBgRestricted")
                appendLine("App Standby Bucket: ${BackgroundPowerAssessment.formatStandbyBucketLabel(standbyBucket)}")
                appendLine("OEM Battery Guidance Confirmed: ${s.oemBatteryGuidanceConfirmed}")
                appendLine("System Notifications: $areNotifsEnabled")
                appendLine("App Notifications: ${s.notificationsEnabled}")
                appendLine("Filename Masking: ${s.maskFilenames}")
                appendLine("FLAG_SECURE Active: ${s.flagSecureEnabled}")
                appendLine("Biometric Lock: ${s.biometricLockEnabled}")
                appendLine("----------------------------------------")
                appendLine("Total Local Recordings: ${counters.totalRecordings}")
                appendLine("Uploaded to Drive: ${counters.uploadedCount}")
                appendLine("Pending in Queue: ${counters.pendingCount}")
                appendLine("Failed Attempts: ${counters.failedCount}")
                appendLine("Last Backup Timestamp: ${counters.lastSuccessfulBackupTimestamp ?: "Never"}")
                appendLine("========================================")
                appendLine("Zero PII statement: No filenames, emails, folder URIs, Drive IDs, or tokens are exported.")
                appendLine("========================================")
            }
        )
    }

    fun seedFakeData() {
        viewModelScope.launch {
            uploadRepository.seedFakeData()
        }
    }

    fun clearAllData() {
        viewModelScope.launch {
            uploadRepository.clearAll()
        }
    }
}
