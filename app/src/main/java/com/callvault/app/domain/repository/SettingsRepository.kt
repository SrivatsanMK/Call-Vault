package com.callvault.app.domain.repository

import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
    val settings: Flow<AppSettings>

    suspend fun setGoogleAccountEmail(email: String?)
    suspend fun setBackupEnabled(enabled: Boolean)
    suspend fun setSelectedFolderUri(uri: String?, displayName: String? = null)
    suspend fun setWifiOnly(wifiOnly: Boolean)
    suspend fun setNotificationsEnabled(enabled: Boolean)
    suspend fun setThemeMode(theme: ThemePreference)
    suspend fun setOnboardingCompleted(completed: Boolean)
    suspend fun setDriveFolderId(folderId: String?)
    suspend fun setMaskFilenames(mask: Boolean)
    suspend fun setBackupExistingRecordings(includeExisting: Boolean)
    suspend fun setExistingBackfillPending(pending: Boolean) {}
    suspend fun setNotifyNewRecordings(notify: Boolean)
    suspend fun setNotifyDetected(notify: Boolean)
    suspend fun setNotifyStarted(notify: Boolean)
    suspend fun setNotifyCompleted(notify: Boolean)
    suspend fun setNotifyFailed(notify: Boolean)
    suspend fun setFlagSecureEnabled(enabled: Boolean)
    suspend fun setBiometricLockEnabled(enabled: Boolean)
    suspend fun setFirstRunSetupCompleted(completed: Boolean)
    suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long = System.currentTimeMillis())
    suspend fun setLastScanTimestamp(timestamp: Long)
    suspend fun setLastSeenMaxMediaId(mediaId: Long) {}
    suspend fun setLastUploadRunTimestamp(timestamp: Long) {}
    suspend fun setLastContentTriggerTimestamp(timestamp: Long) {}
    suspend fun updatePendingTooLongMonitorState(stallStreak: Int, notified: Boolean) {}
    suspend fun setGoogleWebClientId(id: String?)
    suspend fun setRetryEnabled(enabled: Boolean) {}
    suspend fun setRetryScheduleMinutes(minutes: List<Int>) {}
    suspend fun setOemBatteryGuidanceConfirmed(confirmed: Boolean) {}
    suspend fun setBatteryOptimizationBannerDismissed(dismissed: Boolean) {}
    suspend fun setAcknowledgedForceStopTimestamp(timestamp: Long) {}
}
