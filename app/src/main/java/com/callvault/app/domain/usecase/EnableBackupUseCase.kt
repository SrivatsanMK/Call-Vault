package com.callvault.app.domain.usecase

import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.RedactingLogger
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shared use case used by all places that enable automatic backup:
 * Settings toggle, Dashboard toggle, setup checklist, and Drive connect.
 *
 * Rules:
 *  1. Backup can ONLY be enabled when BOTH Google Drive is connected AND a folder is selected.
 *  2. When backup is turned ON, records [backupFirstEnabledTimestamp] if it has not already been set.
 *     This timestamp is authoritative and used by RecordingScanner to ignore pre-existing recordings.
 */
@Singleton
class EnableBackupUseCase @Inject constructor(
    private val settingsRepository: SettingsRepository
) {
    /**
     * Attempts to enable automatic backup.
     *
     * @param timestamp Optional timestamp to record as the first-enabled time (defaults to System.currentTimeMillis()).
     * @return true if backup was successfully enabled, false if preconditions (Drive/folder) were not met.
     */
    suspend operator fun invoke(timestamp: Long = System.currentTimeMillis()): Boolean {
        val currentSettings = settingsRepository.settings.first()

        if (!currentSettings.isDriveConnected || !currentSettings.isFolderSelected) {
            RedactingLogger.w(
                "EnableBackupUseCase",
                "Cannot enable backup: Drive connected=${currentSettings.isDriveConnected}, Folder selected=${currentSettings.isFolderSelected}"
            )
            return false
        }

        // Record the first-enabled timestamp BEFORE marking backup enabled
        if (currentSettings.backupFirstEnabledTimestamp == 0L) {
            settingsRepository.recordBackupFirstEnabledTimestampIfZero(timestamp)
        }

        settingsRepository.setBackupEnabled(true)
        RedactingLogger.i("EnableBackupUseCase", "Automatic backup successfully enabled (timestamp=$timestamp)")
        return true
    }
}
