package com.callvault.app.domain.model

data class AppSettings(
    val googleAccountEmail: String? = null,
    val backupEnabled: Boolean = false,
    val selectedFolderUri: String? = null,
    val selectedFolderDisplayName: String? = null,
    val wifiOnly: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val themeMode: ThemePreference = ThemePreference.SYSTEM,
    val onboardingCompleted: Boolean = false,
    val driveFolderId: String? = null,
    val maskFilenames: Boolean = true,
    val backupExistingRecordings: Boolean = false,
    val backupFirstEnabledTimestamp: Long = 0L,
    val existingBackfillPending: Boolean = false,
    val notifyNewRecordings: Boolean = false,
    val notifyDetected: Boolean = false,
    val notifyStarted: Boolean = false,
    val notifyCompleted: Boolean = true,
    val notifyFailed: Boolean = true,
    val flagSecureEnabled: Boolean = false,
    val biometricLockEnabled: Boolean = false,
    val isFirstRunSetupCompleted: Boolean = false,
    val lastScanTimestamp: Long = 0L,
    val lastSeenMaxMediaId: Long = 0L,
    val lastUploadRunTimestamp: Long = 0L,
    val lastContentTriggerTimestamp: Long = 0L,
    val pendingTooLongStallStreak: Int = 0,
    val pendingTooLongNotified: Boolean = false,
    val googleWebClientId: String? = null,
    val retryEnabled: Boolean = true,
    val retryScheduleMinutes: List<Int> = RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES,
    val oemBatteryGuidanceConfirmed: Boolean = false,
    val batteryOptimizationBannerDismissed: Boolean = false,
    val acknowledgedForceStopTimestamp: Long = 0L
) {
    val isDriveConnected: Boolean
        get() = !googleAccountEmail.isNullOrBlank()

    val isFolderSelected: Boolean
        get() = !selectedFolderUri.isNullOrBlank()

    val isHealthy: Boolean
        get() = isDriveConnected && isFolderSelected
}
