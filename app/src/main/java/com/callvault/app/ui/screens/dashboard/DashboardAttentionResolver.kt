package com.callvault.app.ui.screens.dashboard

import androidx.annotation.StringRes
import com.callvault.app.R
import com.callvault.app.domain.diagnostics.BackgroundPowerAssessment
import com.callvault.app.domain.diagnostics.BackgroundPowerStatus
import com.callvault.app.domain.diagnostics.ForceStopAssessment
import com.callvault.app.domain.diagnostics.ForceStopStatus
import com.callvault.app.domain.diagnostics.PipelineHealthSummary
import com.callvault.app.domain.diagnostics.PipelineNetworkState
import com.callvault.app.domain.diagnostics.RecordingDiagnosticItem
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.source.AccessState

enum class DashboardBannerAction {
    REAUTH_DRIVE,
    FIX_FOLDER,
    REQUEST_MEDIA_PERMISSION,
    MANAGE_DRIVE_STORAGE,
    OPEN_SETTINGS,
    OPEN_APP_SETTINGS,
    OPEN_TROUBLESHOOTING,
    REQUEST_BATTERY_EXEMPTION,
    OPEN_PIPELINE_DIAGNOSTICS,
    ENABLE_NOTIFICATIONS
}

data class DashboardBannerModel(
    val issue: VaultAttentionIssue?,
    val reasonKey: String,
    @StringRes val titleRes: Int,
    @StringRes val messageRes: Int,
    @StringRes val actionLabelRes: Int,
    val action: DashboardBannerAction,
    val formatWithAppName: Boolean = false
)

data class DashboardAttentionResolution(
    val attentionIssue: VaultAttentionIssue?,
    val banner: DashboardBannerModel?
)

/**
 * Pure priority resolver for the single Dashboard attention banner.
 *
 * When pending items are older than 15 minutes, surfaces specific blocking diagnostic reasons
 * ("Sign-in needed", "Drive storage full", "Waiting for Wi-Fi", "Battery restrictions may delay uploads",
 * folder/media/backup state) before lower-priority alerts like muted notifications.
 */
object DashboardAttentionResolver {

    const val PENDING_AGE_BANNER_THRESHOLD_MS = 15L * 60L * 1000L

    fun resolve(
        settings: AppSettings,
        authState: AuthState,
        accessState: AccessState,
        isBatteryExempt: Boolean,
        isAppBackgroundRestricted: Boolean,
        areNotificationsAllowed: Boolean,
        mediaPermissionGranted: Boolean,
        networkState: PipelineNetworkState,
        healthSummary: PipelineHealthSummary,
        diagnosticItems: List<RecordingDiagnosticItem>,
        simulatedIssue: VaultAttentionIssue?,
        dismissedReasonKey: String? = null,
        powerAssessment: BackgroundPowerAssessment? = null
    ): DashboardAttentionResolution {
        val oldestAge = healthSummary.oldestPendingAgeMillis ?: 0L
        val hasPendingOver15Min = healthSummary.pendingCount > 0 && oldestAge > PENDING_AGE_BANNER_THRESHOLD_MS
        val pendingReasons = diagnosticItems
            .asSequence()
            .filter { it.uploadStatus != com.callvault.app.data.local.entity.UploadStatus.COMPLETED && it.fileStatus != com.callvault.app.data.local.entity.FileStatus.IGNORED }
            .map { it.diagnostic.reason }
            .toSet()

        val effectivePower = powerAssessment ?: BackgroundPowerAssessment.assess(
            isBatteryOptimizationExempt = isBatteryExempt,
            isAppBackgroundRestricted = isAppBackgroundRestricted,
            appStandbyBucket = healthSummary.appStandbyBucket,
            isAggressiveOem = healthSummary.backgroundPowerStatus == BackgroundPowerStatus.OEM_ALLOWED,
            oemGuidanceConfirmed = settings.oemBatteryGuidanceConfirmed,
            lastWorkerRunTimestamp = healthSummary.lastWorkerRunTimestamp ?: 0L,
            allowWorkerRunInference = settings.isFirstRunSetupCompleted &&
                healthSummary.backgroundPowerStatus == BackgroundPowerStatus.OEM_ALLOWED
        )

        val resolution = resolveUnfiltered(
            settings = settings,
            authState = authState,
            accessState = accessState,
            powerAssessment = effectivePower,
            areNotificationsAllowed = areNotificationsAllowed,
            mediaPermissionGranted = mediaPermissionGranted,
            networkState = networkState,
            forceStopAssessment = healthSummary.forceStopAssessment,
            pendingCount = healthSummary.pendingCount,
            hasPendingOver15Min = hasPendingOver15Min,
            pendingReasons = pendingReasons,
            simulatedIssue = simulatedIssue
        )

        return if (resolution.banner != null && resolution.banner.reasonKey == dismissedReasonKey) {
            DashboardAttentionResolution(attentionIssue = null, banner = null)
        } else {
            resolution
        }
    }

    private fun resolveUnfiltered(
        settings: AppSettings,
        authState: AuthState,
        accessState: AccessState,
        powerAssessment: BackgroundPowerAssessment,
        areNotificationsAllowed: Boolean,
        mediaPermissionGranted: Boolean,
        networkState: PipelineNetworkState,
        forceStopAssessment: ForceStopAssessment,
        pendingCount: Int,
        hasPendingOver15Min: Boolean,
        pendingReasons: Set<String>,
        simulatedIssue: VaultAttentionIssue?
    ): DashboardAttentionResolution {
        val folderBlocked = accessState == AccessState.PERMISSION_REVOKED ||
            accessState == AccessState.FOLDER_MISSING ||
            accessState == AccessState.NO_PERMISSION
        val authBlocked = authState == AuthState.EXPIRED ||
            (hasPendingOver15Min && (!settings.isDriveConnected || "Waiting for sign-in" in pendingReasons))
        val quotaBlocked = simulatedIssue == VaultAttentionIssue.DRIVE_FULL ||
            (pendingCount > 0 && "Google Drive storage is full" in pendingReasons)
        val waitingForWifi = hasPendingOver15Min &&
            settings.wifiOnly && networkState != PipelineNetworkState.CONNECTED
        val waitingForInternet = hasPendingOver15Min &&
            !settings.wifiOnly && networkState == PipelineNetworkState.OFFLINE
        val backupTurnedOffWhilePending = hasPendingOver15Min && !settings.backupEnabled
        val hasForceStopIssue = forceStopAssessment.isRecent ||
            forceStopAssessment.status != ForceStopStatus.NONE
        val pendingBatteryOrForceStopIssue = !powerAssessment.isBatteryOptimizationExempt ||
            powerAssessment.isHardRestricted ||
            hasForceStopIssue

        return when {
            authBlocked -> {
                val issue = VaultAttentionIssue.AUTH_EXPIRED
                val banner = if (hasPendingOver15Min) {
                    DashboardBannerModel(
                        issue = issue,
                        reasonKey = "Sign-in needed",
                        titleRes = R.string.banner_signin_needed_title,
                        messageRes = R.string.banner_signin_needed_msg,
                        actionLabelRes = issue.actionLabelRes,
                        action = DashboardBannerAction.REAUTH_DRIVE
                    )
                } else {
                    issue.toDefaultBanner(DashboardBannerAction.REAUTH_DRIVE)
                }
                DashboardAttentionResolution(issue, banner)
            }

            folderBlocked || (hasPendingOver15Min && !settings.isFolderSelected) -> {
                val issue = VaultAttentionIssue.FOLDER_PERMISSION_LOST
                DashboardAttentionResolution(
                    issue,
                    issue.toDefaultBanner(DashboardBannerAction.FIX_FOLDER, reasonKey = "Folder access needed")
                )
            }

            hasPendingOver15Min && !mediaPermissionGranted -> {
                DashboardAttentionResolution(
                    VaultAttentionIssue.FOLDER_PERMISSION_LOST,
                    DashboardBannerModel(
                        issue = VaultAttentionIssue.FOLDER_PERMISSION_LOST,
                        reasonKey = "Audio permission missing",
                        titleRes = R.string.banner_media_perm_title,
                        messageRes = R.string.banner_media_perm_msg,
                        actionLabelRes = R.string.attention_folder_lost_action,
                        action = DashboardBannerAction.REQUEST_MEDIA_PERMISSION
                    )
                )
            }

            quotaBlocked -> {
                val issue = VaultAttentionIssue.DRIVE_FULL
                DashboardAttentionResolution(
                    issue,
                    DashboardBannerModel(
                        issue = issue,
                        reasonKey = "Drive storage full",
                        titleRes = R.string.banner_drive_full_title,
                        messageRes = R.string.banner_drive_full_msg,
                        actionLabelRes = issue.actionLabelRes,
                        action = DashboardBannerAction.MANAGE_DRIVE_STORAGE
                    )
                )
            }

            backupTurnedOffWhilePending -> {
                DashboardAttentionResolution(
                    null,
                    DashboardBannerModel(
                        issue = null,
                        reasonKey = "Automatic backup is turned off",
                        titleRes = R.string.banner_backup_off_title,
                        messageRes = R.string.banner_backup_off_msg,
                        actionLabelRes = R.string.banner_open_settings_action,
                        action = DashboardBannerAction.OPEN_SETTINGS
                    )
                )
            }

            waitingForWifi -> {
                DashboardAttentionResolution(
                    null,
                    DashboardBannerModel(
                        issue = null,
                        reasonKey = "Waiting for Wi-Fi",
                        titleRes = R.string.banner_waiting_wifi_title,
                        messageRes = R.string.banner_waiting_wifi_msg,
                        actionLabelRes = R.string.banner_waiting_wifi_action,
                        action = DashboardBannerAction.OPEN_SETTINGS
                    )
                )
            }

            waitingForInternet -> {
                DashboardAttentionResolution(
                    null,
                    DashboardBannerModel(
                        issue = null,
                        reasonKey = "Waiting for internet",
                        titleRes = R.string.banner_waiting_internet_title,
                        messageRes = R.string.banner_waiting_internet_msg,
                        actionLabelRes = R.string.banner_see_why_action,
                        action = DashboardBannerAction.OPEN_PIPELINE_DIAGNOSTICS
                    )
                )
            }

            hasPendingOver15Min && pendingBatteryOrForceStopIssue -> {
                val issue = VaultAttentionIssue.BATTERY_RESTRICTION
                val msgRes = if (hasForceStopIssue || powerAssessment.isHardRestricted) {
                    R.string.banner_force_stop_delay_msg
                } else {
                    R.string.banner_battery_delay_msg
                }
                DashboardAttentionResolution(
                    issue,
                    DashboardBannerModel(
                        issue = issue,
                        reasonKey = "Battery restrictions may delay uploads",
                        titleRes = R.string.banner_battery_delay_title,
                        messageRes = msgRes,
                        actionLabelRes = R.string.banner_battery_delay_action,
                        action = DashboardBannerAction.OPEN_TROUBLESHOOTING,
                        formatWithAppName = true
                    )
                )
            }

            hasForceStopIssue -> {
                val issue = VaultAttentionIssue.WORKER_STOPPED
                DashboardAttentionResolution(
                    issue,
                    issue.toDefaultBanner(
                        action = DashboardBannerAction.OPEN_TROUBLESHOOTING,
                        reasonKey = "Worker stopped"
                    )
                )
            }

            powerAssessment.status == BackgroundPowerStatus.RESTRICTED_BY_OS -> {
                val issue = VaultAttentionIssue.BATTERY_RESTRICTION
                DashboardAttentionResolution(
                    issue,
                    DashboardBannerModel(
                        issue = issue,
                        reasonKey = "Battery restriction OS",
                        titleRes = R.string.attention_battery_title,
                        messageRes = R.string.attention_battery_restricted_os_msg,
                        actionLabelRes = R.string.attention_battery_open_settings_action,
                        action = DashboardBannerAction.OPEN_APP_SETTINGS,
                        formatWithAppName = true
                    )
                )
            }

            powerAssessment.status == BackgroundPowerStatus.OPTIMIZED_UNEXEMPTED &&
                !settings.batteryOptimizationBannerDismissed -> {
                val issue = VaultAttentionIssue.BATTERY_RESTRICTION
                DashboardAttentionResolution(
                    issue,
                    issue.toDefaultBanner(
                        action = DashboardBannerAction.REQUEST_BATTERY_EXEMPTION,
                        reasonKey = "Battery restriction"
                    )
                )
            }

            !areNotificationsAllowed || !settings.notificationsEnabled -> {
                val issue = VaultAttentionIssue.NOTIFICATIONS_OFF
                DashboardAttentionResolution(
                    issue,
                    issue.toDefaultBanner(DashboardBannerAction.ENABLE_NOTIFICATIONS, reasonKey = "Notifications disabled")
                )
            }

            simulatedIssue != null -> {
                val action = when (simulatedIssue) {
                    VaultAttentionIssue.AUTH_EXPIRED -> DashboardBannerAction.REAUTH_DRIVE
                    VaultAttentionIssue.FOLDER_PERMISSION_LOST -> DashboardBannerAction.FIX_FOLDER
                    VaultAttentionIssue.DRIVE_FULL -> DashboardBannerAction.MANAGE_DRIVE_STORAGE
                    VaultAttentionIssue.BATTERY_RESTRICTION -> DashboardBannerAction.REQUEST_BATTERY_EXEMPTION
                    VaultAttentionIssue.WORKER_STOPPED -> DashboardBannerAction.OPEN_TROUBLESHOOTING
                    VaultAttentionIssue.NOTIFICATIONS_OFF -> DashboardBannerAction.ENABLE_NOTIFICATIONS
                }
                DashboardAttentionResolution(simulatedIssue, simulatedIssue.toDefaultBanner(action))
            }

            else -> DashboardAttentionResolution(null, null)
        }
    }
}

fun VaultAttentionIssue.toDefaultBanner(
    action: DashboardBannerAction,
    reasonKey: String = name
): DashboardBannerModel = DashboardBannerModel(
    issue = this,
    reasonKey = reasonKey,
    titleRes = titleRes,
    messageRes = messageRes,
    actionLabelRes = actionLabelRes,
    action = action,
    formatWithAppName = formatMessageWithAppName
)
