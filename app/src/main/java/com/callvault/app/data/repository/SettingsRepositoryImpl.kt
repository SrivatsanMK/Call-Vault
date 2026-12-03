package com.callvault.app.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.RedactingLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsRepositoryImpl @Inject constructor(
    private val dataStore: DataStore<Preferences>
) : SettingsRepository {

    private object Keys {
        val GOOGLE_ACCOUNT_EMAIL = stringPreferencesKey("google_account_email")
        val BACKUP_ENABLED = booleanPreferencesKey("backup_enabled")
        val SELECTED_FOLDER_URI = stringPreferencesKey("selected_folder_uri")
        val SELECTED_FOLDER_DISPLAY_NAME = stringPreferencesKey("selected_folder_display_name")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val DRIVE_FOLDER_ID = stringPreferencesKey("drive_folder_id")
        val MASK_FILENAMES = booleanPreferencesKey("mask_filenames")
        val BACKUP_EXISTING_RECORDINGS = booleanPreferencesKey("backup_existing_recordings")
        val BACKUP_FIRST_ENABLED_TIMESTAMP = longPreferencesKey("backup_first_enabled_timestamp")
        val EXISTING_BACKFILL_PENDING = booleanPreferencesKey("existing_backfill_pending")
        val NOTIFY_NEW_RECORDINGS = booleanPreferencesKey("notify_new_recordings")
        val NOTIFY_DETECTED = booleanPreferencesKey("notify_detected")
        val NOTIFY_STARTED = booleanPreferencesKey("notify_started")
        val NOTIFY_COMPLETED = booleanPreferencesKey("notify_completed")
        val NOTIFY_FAILED = booleanPreferencesKey("notify_failed")
        val FLAG_SECURE_ENABLED = booleanPreferencesKey("flag_secure_enabled")
        val BIOMETRIC_LOCK_ENABLED = booleanPreferencesKey("biometric_lock_enabled")
        val FIRST_RUN_SETUP_COMPLETED = booleanPreferencesKey("first_run_setup_completed")
        val LAST_SCAN_TIMESTAMP = longPreferencesKey("last_scan_timestamp")
        val LAST_SEEN_MAX_MEDIA_ID = longPreferencesKey("last_seen_max_media_id")
        val LAST_UPLOAD_RUN_TIMESTAMP = longPreferencesKey("last_upload_run_timestamp")
        val LAST_CONTENT_TRIGGER_TIMESTAMP = longPreferencesKey("last_content_trigger_timestamp")
        val PENDING_TOO_LONG_STALL_STREAK = intPreferencesKey("pending_too_long_stall_streak")
        val PENDING_TOO_LONG_NOTIFIED = booleanPreferencesKey("pending_too_long_notified")
        val GOOGLE_WEB_CLIENT_ID = stringPreferencesKey("google_web_client_id")
        val RETRY_ENABLED = booleanPreferencesKey("retry_enabled")
        val RETRY_SCHEDULE_MINUTES = stringPreferencesKey("retry_schedule_minutes")
        val OEM_BATTERY_GUIDANCE_CONFIRMED = booleanPreferencesKey("oem_battery_guidance_confirmed")
        val BATTERY_OPTIMIZATION_BANNER_DISMISSED = booleanPreferencesKey("battery_optimization_banner_dismissed")
        val ACKNOWLEDGED_FORCE_STOP_TIMESTAMP = longPreferencesKey("acknowledged_force_stop_timestamp")
    }

    override val settings: Flow<AppSettings> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                RedactingLogger.e("DataStore", "Failed to read DataStore preferences", exception)
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val selectedFolderUri = prefs[Keys.SELECTED_FOLDER_URI]
            AppSettings(
                googleAccountEmail = prefs[Keys.GOOGLE_ACCOUNT_EMAIL],
                backupEnabled = prefs[Keys.BACKUP_ENABLED] ?: false,
                selectedFolderUri = selectedFolderUri,
                selectedFolderDisplayName = if (selectedFolderUri.isNullOrBlank()) {
                    prefs[Keys.SELECTED_FOLDER_DISPLAY_NAME]
                } else {
                    prefs[Keys.SELECTED_FOLDER_DISPLAY_NAME] ?: "Call Recordings"
                },
                wifiOnly = prefs[Keys.WIFI_ONLY] ?: false,
                notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
                themeMode = ThemePreference.fromStorageKey(prefs[Keys.THEME_MODE]),
                onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
                driveFolderId = prefs[Keys.DRIVE_FOLDER_ID],
                maskFilenames = prefs[Keys.MASK_FILENAMES] ?: true,
                backupExistingRecordings = prefs[Keys.BACKUP_EXISTING_RECORDINGS] ?: false,
                backupFirstEnabledTimestamp = prefs[Keys.BACKUP_FIRST_ENABLED_TIMESTAMP] ?: 0L,
                existingBackfillPending = prefs[Keys.EXISTING_BACKFILL_PENDING] ?: false,
                notifyNewRecordings = prefs[Keys.NOTIFY_NEW_RECORDINGS] ?: false,
                notifyDetected = prefs[Keys.NOTIFY_DETECTED] ?: (prefs[Keys.NOTIFY_NEW_RECORDINGS] ?: false),
                notifyStarted = prefs[Keys.NOTIFY_STARTED] ?: false,
                notifyCompleted = prefs[Keys.NOTIFY_COMPLETED] ?: true,
                notifyFailed = prefs[Keys.NOTIFY_FAILED] ?: true,
                flagSecureEnabled = prefs[Keys.FLAG_SECURE_ENABLED] ?: false,
                biometricLockEnabled = prefs[Keys.BIOMETRIC_LOCK_ENABLED] ?: false,
                isFirstRunSetupCompleted = prefs[Keys.FIRST_RUN_SETUP_COMPLETED] ?: false,
                lastScanTimestamp = prefs[Keys.LAST_SCAN_TIMESTAMP] ?: 0L,
                lastSeenMaxMediaId = prefs[Keys.LAST_SEEN_MAX_MEDIA_ID] ?: 0L,
                lastUploadRunTimestamp = prefs[Keys.LAST_UPLOAD_RUN_TIMESTAMP] ?: 0L,
                lastContentTriggerTimestamp = prefs[Keys.LAST_CONTENT_TRIGGER_TIMESTAMP] ?: 0L,
                pendingTooLongStallStreak = prefs[Keys.PENDING_TOO_LONG_STALL_STREAK] ?: 0,
                pendingTooLongNotified = prefs[Keys.PENDING_TOO_LONG_NOTIFIED] ?: false,
                googleWebClientId = prefs[Keys.GOOGLE_WEB_CLIENT_ID],
                retryEnabled = prefs[Keys.RETRY_ENABLED] ?: true,
                retryScheduleMinutes = RetryScheduleConfig.fromStorageString(prefs[Keys.RETRY_SCHEDULE_MINUTES]),
                oemBatteryGuidanceConfirmed = prefs[Keys.OEM_BATTERY_GUIDANCE_CONFIRMED] ?: false,
                batteryOptimizationBannerDismissed = prefs[Keys.BATTERY_OPTIMIZATION_BANNER_DISMISSED] ?: false,
                acknowledgedForceStopTimestamp = prefs[Keys.ACKNOWLEDGED_FORCE_STOP_TIMESTAMP] ?: 0L
            )
        }

    override suspend fun setGoogleAccountEmail(email: String?) {
        dataStore.edit { prefs ->
            if (email != null) {
                prefs[Keys.GOOGLE_ACCOUNT_EMAIL] = email
            } else {
                prefs.remove(Keys.GOOGLE_ACCOUNT_EMAIL)
            }
        }
    }

    override suspend fun setBackupEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.BACKUP_ENABLED] = enabled
            if (enabled && (prefs[Keys.BACKUP_FIRST_ENABLED_TIMESTAMP] ?: 0L) == 0L) {
                prefs[Keys.BACKUP_FIRST_ENABLED_TIMESTAMP] = System.currentTimeMillis()
            }
        }
    }

    override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {
        dataStore.edit { prefs ->
            if (uri != null) {
                prefs[Keys.SELECTED_FOLDER_URI] = uri
                if (displayName != null) {
                    prefs[Keys.SELECTED_FOLDER_DISPLAY_NAME] = displayName
                }
            } else {
                prefs.remove(Keys.SELECTED_FOLDER_URI)
                prefs.remove(Keys.SELECTED_FOLDER_DISPLAY_NAME)
            }
        }
    }

    override suspend fun setWifiOnly(wifiOnly: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.WIFI_ONLY] = wifiOnly
        }
    }

    override suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.NOTIFICATIONS_ENABLED] = enabled
        }
    }

    override suspend fun setThemeMode(theme: ThemePreference) {
        dataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = theme.name
        }
    }

    override suspend fun setOnboardingCompleted(completed: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_COMPLETED] = completed
        }
    }

    override suspend fun setDriveFolderId(folderId: String?) {
        dataStore.edit { prefs ->
            if (folderId != null) {
                prefs[Keys.DRIVE_FOLDER_ID] = folderId
            } else {
                prefs.remove(Keys.DRIVE_FOLDER_ID)
            }
        }
    }

    override suspend fun setMaskFilenames(mask: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.MASK_FILENAMES] = mask
        }
    }

    override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.BACKUP_EXISTING_RECORDINGS] = includeExisting
        }
    }

    override suspend fun setExistingBackfillPending(pending: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.EXISTING_BACKFILL_PENDING] = pending
        }
    }

    override suspend fun setNotifyNewRecordings(notify: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.NOTIFY_NEW_RECORDINGS] = notify
            prefs[Keys.NOTIFY_DETECTED] = notify
        }
    }

    override suspend fun setNotifyDetected(notify: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.NOTIFY_DETECTED] = notify
            prefs[Keys.NOTIFY_NEW_RECORDINGS] = notify
        }
    }

    override suspend fun setNotifyStarted(notify: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.NOTIFY_STARTED] = notify
        }
    }

    override suspend fun setNotifyCompleted(notify: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.NOTIFY_COMPLETED] = notify
        }
    }

    override suspend fun setNotifyFailed(notify: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.NOTIFY_FAILED] = notify
        }
    }

    override suspend fun setFlagSecureEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.FLAG_SECURE_ENABLED] = enabled
        }
    }

    override suspend fun setBiometricLockEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.BIOMETRIC_LOCK_ENABLED] = enabled
        }
    }

    override suspend fun setFirstRunSetupCompleted(completed: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.FIRST_RUN_SETUP_COMPLETED] = completed
        }
    }

    override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.BACKUP_FIRST_ENABLED_TIMESTAMP] ?: 0L
            if (current == 0L) {
                prefs[Keys.BACKUP_FIRST_ENABLED_TIMESTAMP] = timestamp
            }
        }
    }

    override suspend fun setLastScanTimestamp(timestamp: Long) {
        dataStore.edit { prefs ->
            prefs[Keys.LAST_SCAN_TIMESTAMP] = timestamp
        }
    }

    override suspend fun setLastSeenMaxMediaId(mediaId: Long) {
        dataStore.edit { prefs ->
            val current = prefs[Keys.LAST_SEEN_MAX_MEDIA_ID] ?: 0L
            if (mediaId > current) {
                prefs[Keys.LAST_SEEN_MAX_MEDIA_ID] = mediaId
            }
        }
    }

    override suspend fun setLastUploadRunTimestamp(timestamp: Long) {
        dataStore.edit { prefs ->
            prefs[Keys.LAST_UPLOAD_RUN_TIMESTAMP] = timestamp
        }
    }

    override suspend fun setLastContentTriggerTimestamp(timestamp: Long) {
        dataStore.edit { prefs ->
            prefs[Keys.LAST_CONTENT_TRIGGER_TIMESTAMP] = timestamp
        }
    }

    override suspend fun updatePendingTooLongMonitorState(stallStreak: Int, notified: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.PENDING_TOO_LONG_STALL_STREAK] = stallStreak.coerceAtLeast(0)
            prefs[Keys.PENDING_TOO_LONG_NOTIFIED] = notified
        }
    }

    override suspend fun setGoogleWebClientId(id: String?) {
        dataStore.edit { prefs ->
            val trimmed = id?.trim()
            if (!trimmed.isNullOrEmpty()) {
                prefs[Keys.GOOGLE_WEB_CLIENT_ID] = trimmed
            } else {
                prefs.remove(Keys.GOOGLE_WEB_CLIENT_ID)
            }
        }
    }

    override suspend fun setRetryEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.RETRY_ENABLED] = enabled
        }
    }

    override suspend fun setRetryScheduleMinutes(minutes: List<Int>) {
        val serialized = RetryScheduleConfig.toStorageString(minutes)
        dataStore.edit { prefs ->
            prefs[Keys.RETRY_SCHEDULE_MINUTES] = serialized
        }
    }

    override suspend fun setOemBatteryGuidanceConfirmed(confirmed: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.OEM_BATTERY_GUIDANCE_CONFIRMED] = confirmed
        }
    }

    override suspend fun setBatteryOptimizationBannerDismissed(dismissed: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.BATTERY_OPTIMIZATION_BANNER_DISMISSED] = dismissed
        }
    }

    override suspend fun setAcknowledgedForceStopTimestamp(timestamp: Long) {
        dataStore.edit { prefs ->
            prefs[Keys.ACKNOWLEDGED_FORCE_STOP_TIMESTAMP] = timestamp
        }
    }
}
