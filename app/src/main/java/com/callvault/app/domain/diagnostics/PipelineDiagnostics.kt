package com.callvault.app.domain.diagnostics

import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.source.AccessState
import com.callvault.app.util.RedactingLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class PipelineStage {
    TRIGGER,
    SCAN,
    DISCOVERY,
    STABILITY,
    QUEUE,
    UPLOAD,
    SCHEDULER,
    WORKER
}

enum class PipelineResult {
    OK,
    SKIPPED,
    IGNORED,
    RETRY_SCHEDULED,
    PAUSED,
    STARTED,
    FAILED,
    STOPPED
}

enum class PipelineReasonCode {
    TRIGGER_FIRED,
    TRIGGER_SKIPPED_UNRELATED,
    TRIGGER_FALLBACK_SCAN,
    SCAN_STARTED,
    SCAN_FINISHED,
    FILE_DISCOVERED,
    FILE_IGNORED_OLD,
    FILE_STILL_GROWING,
    STABILITY_OK,
    STABILITY_GAVE_UP,
    UPLOAD_QUEUED,
    UPLOAD_SKIPPED_NO_NETWORK,
    UPLOAD_SKIPPED_WIFI_ONLY,
    UPLOAD_PAUSED_AUTH,
    UPLOAD_PAUSED_QUOTA,
    UPLOAD_STARTED,
    UPLOAD_FAILED,
    UPLOAD_COMPLETED,
    WORK_RESCHEDULED,
    WORKER_STOPPED,
    WATCHDOG_KICK,
    PENDING_TOO_LONG_NOTIFY
}

enum class PipelineNetworkState {
    CONNECTED,
    METERED,
    OFFLINE
}

enum class ForceStopStatus {
    NONE,
    DETECTED_FORCE_STOP,
    WORKERS_CANCELLED,
    SUSPECTED_STALLED
}

data class ForceStopAssessment(
    val status: ForceStopStatus = ForceStopStatus.NONE,
    val summary: String = "No recent force-stop detected",
    val exitTimestamp: Long? = null,
    val isRecent: Boolean = false
)

enum class DiagnosticNextAction {
    NONE,
    RETRY_NOW,
    BACK_UP_SKIPPED,
    RECONNECT_DRIVE,
    SELECT_FOLDER,
    GRANT_MEDIA_PERMISSION,
    OPEN_BACKUP_SETTINGS,
    FREE_DRIVE_SPACE,
    TRIGGER_UPLOAD_QUEUE,
    WAIT_FOR_ACTIVE
}

data class RecordingDiagnosticReason(
    val reason: String,
    val nextActionLabel: String?,
    val nextAction: DiagnosticNextAction
)

data class RecordingDiagnosticItem(
    val recordingId: Long,
    val uploadId: String?,
    val originalFilename: String,
    val maskedFilename: String,
    val fileSize: Long,
    val fileFormat: String,
    val detectedTimestamp: Long,
    val fileStatus: FileStatus,
    val uploadStatus: UploadStatus,
    val hasUploadRow: Boolean,
    val retryCount: Int,
    val maxRetries: Int,
    val nextRetryAt: Long?,
    val errorMessage: String?,
    val diagnostic: RecordingDiagnosticReason
)

data class PipelineHealthSummary(
    val backupEnabled: Boolean = false,
    val driveConnected: Boolean = false,
    val authState: AuthState = AuthState.DISCONNECTED,
    val folderAccessState: AccessState = AccessState.OK,
    val folderSelected: Boolean = false,
    val mediaPermissionGranted: Boolean = false,
    val notificationsGranted: Boolean = false,
    val batteryOptimizationExempt: Boolean = false,
    val isAppBackgroundRestricted: Boolean = false,
    val wifiOnly: Boolean = false,
    val pendingCount: Int = 0,
    val oldestPendingDetectedAt: Long? = null,
    val oldestPendingAgeMillis: Long? = null,
    val lastTriggerTimeMillis: Long? = null,
    val lastSuccessfulUploadTimeMillis: Long? = null,
    val lastWorkerRunTimestamp: Long? = null,
    val forceStopAssessment: ForceStopAssessment = ForceStopAssessment(),
    val processStartTimeMillis: Long = 0L,
    val backgroundPowerStatus: BackgroundPowerStatus? = null,
    val appStandbyBucket: Int? = null
) {
    val effectivePowerStatus: BackgroundPowerStatus
        get() = backgroundPowerStatus ?: when {
            isAppBackgroundRestricted -> BackgroundPowerStatus.RESTRICTED_BY_OS
            batteryOptimizationExempt -> BackgroundPowerStatus.UNRESTRICTED
            else -> BackgroundPowerStatus.OPTIMIZED_UNEXEMPTED
        }
}

interface PipelineEventLogger {
    suspend fun log(
        stage: PipelineStage,
        result: PipelineResult,
        reasonCode: PipelineReasonCode,
        recordingId: Long? = null,
        details: String? = null
    )

    companion object {
        const val RETENTION_DAYS = 7L
        const val RETENTION_MILLIS = RETENTION_DAYS * 24L * 60L * 60L * 1000L
        const val MAX_EVENTS = 2_000
        const val MAX_DETAILS_LENGTH = 200

        fun sanitizeDetails(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val redacted = RedactingLogger.redact(raw)
                .replace('\n', ' ')
                .replace('\r', ' ')
                .replace('\t', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            return redacted.takeIf { it.isNotEmpty() }?.take(MAX_DETAILS_LENGTH)
        }

        fun formatErrorDetails(error: Throwable?, attempt: Int, isFinal: Boolean): String {
            val (category, httpStatus) = classifyDriveError(error)
            val httpPart = if (httpStatus != null) " http=$httpStatus" else ""
            return "category=$category$httpPart attempt=$attempt final=$isFinal"
        }

        fun classifyDriveError(error: Throwable?): Pair<String, Int?> {
            return when (error) {
                is DriveError.ServerError -> "SERVER_ERROR" to error.code.takeIf { it > 0 }
                is DriveError.BadRequest -> "BAD_REQUEST" to error.code.takeIf { it > 0 }
                is DriveError.RateLimited -> "RATE_LIMITED" to 429
                is DriveError.AuthExpired -> "AUTH_EXPIRED" to 401
                is DriveError.QuotaExceeded -> "QUOTA_EXCEEDED" to 403
                is DriveError.FolderMissing -> "FOLDER_MISSING" to 404
                is DriveError.FileUnreadable -> "FILE_UNREADABLE" to null
                is DriveError.NetworkError -> {
                    val causeName = error.causeThrowable::class.simpleName ?: "IOException"
                    "NETWORK_$causeName" to null
                }
                null -> "UNKNOWN" to null
                else -> (error::class.simpleName ?: "EXCEPTION") to null
            }
        }
    }
}

object NoOpPipelineEventLogger : PipelineEventLogger {
    override suspend fun log(
        stage: PipelineStage,
        result: PipelineResult,
        reasonCode: PipelineReasonCode,
        recordingId: Long?,
        details: String?
    ) = Unit
}

object RecordingDiagnosticReasonResolver {

    fun resolve(
        recordingId: Long,
        detectedTimestamp: Long,
        fileStatus: FileStatus,
        uploadStatus: UploadStatus,
        hasUploadRow: Boolean,
        retryCount: Int,
        nextRetryAt: Long?,
        errorMessage: String?,
        settings: AppSettings,
        authState: AuthState,
        folderAccessState: AccessState,
        mediaPermissionGranted: Boolean,
        networkState: PipelineNetworkState,
        activeUploadingRecordingId: Long? = null,
        oldestEligiblePendingRecordingId: Long? = null,
        latestEventReasonCode: String? = null,
        latestEventDetails: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): RecordingDiagnosticReason {
        if (uploadStatus == UploadStatus.COMPLETED) {
            return RecordingDiagnosticReason(
                reason = "Uploaded to Google Drive",
                nextActionLabel = null,
                nextAction = DiagnosticNextAction.NONE
            )
        }

        if (fileStatus == FileStatus.IGNORED) {
            val isDuplicate = latestEventReasonCode == PipelineReasonCode.STABILITY_OK.name &&
                latestEventDetails?.contains("duplicate", ignoreCase = true) == true
            if (isDuplicate) {
                return RecordingDiagnosticReason(
                    reason = "Skipped: duplicate already in Drive",
                    nextActionLabel = null,
                    nextAction = DiagnosticNextAction.NONE
                )
            }
            val isOlder = latestEventReasonCode == PipelineReasonCode.FILE_IGNORED_OLD.name ||
                (!settings.backupExistingRecordings &&
                    settings.backupFirstEnabledTimestamp > 0L &&
                    detectedTimestamp < settings.backupFirstEnabledTimestamp)
            return if (isOlder) {
                RecordingDiagnosticReason(
                    reason = "Skipped: recorded before backup was turned on",
                    nextActionLabel = "Back up this one",
                    nextAction = DiagnosticNextAction.BACK_UP_SKIPPED
                )
            } else {
                RecordingDiagnosticReason(
                    reason = "Skipped from automatic backup",
                    nextActionLabel = "Back up this one",
                    nextAction = DiagnosticNextAction.BACK_UP_SKIPPED
                )
            }
        }

        if (!hasUploadRow && fileStatus != FileStatus.READY) {
            return if (fileStatus == FileStatus.STABILIZING ||
                latestEventReasonCode == PipelineReasonCode.FILE_STILL_GROWING.name
            ) {
                RecordingDiagnosticReason(
                    reason = "File still being recorded",
                    nextActionLabel = "Wait a few seconds for stabilization",
                    nextAction = DiagnosticNextAction.NONE
                )
            } else {
                RecordingDiagnosticReason(
                    reason = "Checking recording before upload",
                    nextActionLabel = "Wait for verification to complete",
                    nextAction = DiagnosticNextAction.NONE
                )
            }
        }

        if (uploadStatus == UploadStatus.UPLOADING) {
            return RecordingDiagnosticReason(
                reason = "Currently uploading",
                nextActionLabel = null,
                nextAction = DiagnosticNextAction.NONE
            )
        }

        if (uploadStatus == UploadStatus.FAILED) {
            val cleanErr = RetryScheduleConfig.extractCleanErrorReason(errorMessage)
            val reason = when {
                retryCount > 0 && !cleanErr.isNullOrBlank() -> "Failed after $retryCount ${retryWord(retryCount)}: $cleanErr"
                retryCount > 0 -> "Gave up after $retryCount ${retryWord(retryCount)}"
                !cleanErr.isNullOrBlank() -> "Failed: $cleanErr"
                else -> "Upload failed"
            }
            return RecordingDiagnosticReason(
                reason = reason,
                nextActionLabel = "Retry now",
                nextAction = DiagnosticNextAction.RETRY_NOW
            )
        }

        val maxRetries = settings.retryScheduleMinutes.size.coerceAtLeast(1)

        if (uploadStatus == UploadStatus.RETRY_PENDING && nextRetryAt != null && nextRetryAt > nowMillis) {
            val countdown = RetryScheduleConfig.formatCountdownDuration(nextRetryAt - nowMillis)
            val effectiveTotal = maxOf(maxRetries, retryCount)
            val attemptShown = retryCount.coerceAtLeast(1)
            return RecordingDiagnosticReason(
                reason = "Retry $attemptShown of $effectiveTotal in $countdown",
                nextActionLabel = "Retry now",
                nextAction = DiagnosticNextAction.RETRY_NOW
            )
        }

        // WAITING, READY without upload row, or due RETRY_PENDING
        val err = errorMessage.orEmpty()
        val authBlocked = !settings.isDriveConnected ||
            authState != AuthState.CONNECTED ||
            latestEventReasonCode == PipelineReasonCode.UPLOAD_PAUSED_AUTH.name ||
            err.contains("authorization", ignoreCase = true) ||
            err.contains("reconnect", ignoreCase = true) ||
            err.contains("sign in", ignoreCase = true)
        if (authBlocked) {
            return RecordingDiagnosticReason(
                reason = "Waiting for sign-in",
                nextActionLabel = "Reconnect Drive",
                nextAction = DiagnosticNextAction.RECONNECT_DRIVE
            )
        }

        val quotaBlocked = latestEventReasonCode == PipelineReasonCode.UPLOAD_PAUSED_QUOTA.name ||
            err.contains("quota", ignoreCase = true) ||
            err.contains("storage is full", ignoreCase = true)
        if (quotaBlocked) {
            return RecordingDiagnosticReason(
                reason = "Google Drive storage is full",
                nextActionLabel = "Free Drive space, then tap Retry now",
                nextAction = DiagnosticNextAction.FREE_DRIVE_SPACE
            )
        }

        if (!settings.backupEnabled) {
            return RecordingDiagnosticReason(
                reason = "Automatic backup is turned off",
                nextActionLabel = "Enable Automatic backup in Settings",
                nextAction = DiagnosticNextAction.OPEN_BACKUP_SETTINGS
            )
        }

        if (!mediaPermissionGranted) {
            return RecordingDiagnosticReason(
                reason = "Audio permission missing",
                nextActionLabel = "Grant audio permission",
                nextAction = DiagnosticNextAction.GRANT_MEDIA_PERMISSION
            )
        }

        if (!settings.isFolderSelected || folderAccessState != AccessState.OK) {
            return RecordingDiagnosticReason(
                reason = "Recording folder access needed",
                nextActionLabel = "Select recordings folder",
                nextAction = DiagnosticNextAction.SELECT_FOLDER
            )
        }

        if (settings.wifiOnly && networkState != PipelineNetworkState.CONNECTED) {
            return RecordingDiagnosticReason(
                reason = "Waiting for Wi-Fi",
                nextActionLabel = "Connect to Wi-Fi or allow mobile data",
                nextAction = DiagnosticNextAction.OPEN_BACKUP_SETTINGS
            )
        }

        if (!settings.wifiOnly && networkState == PipelineNetworkState.OFFLINE) {
            return RecordingDiagnosticReason(
                reason = "Waiting for internet",
                nextActionLabel = "Connect to Wi-Fi or mobile data",
                nextAction = DiagnosticNextAction.NONE
            )
        }

        val blockedBehindActive = activeUploadingRecordingId != null && activeUploadingRecordingId != recordingId
        val blockedBehindEarlier = oldestEligiblePendingRecordingId != null && oldestEligiblePendingRecordingId != recordingId
        if (blockedBehindActive || blockedBehindEarlier) {
            return RecordingDiagnosticReason(
                reason = "Blocked behind another recording",
                nextActionLabel = "Waits automatically until active upload finishes",
                nextAction = DiagnosticNextAction.WAIT_FOR_ACTIVE
            )
        }

        return if (uploadStatus == UploadStatus.RETRY_PENDING) {
            if (retryCount == 0) {
                RecordingDiagnosticReason(
                    reason = "Manual retry queued",
                    nextActionLabel = "Upload now",
                    nextAction = DiagnosticNextAction.TRIGGER_UPLOAD_QUEUE
                )
            } else {
                val effectiveTotal = maxOf(maxRetries, retryCount)
                RecordingDiagnosticReason(
                    reason = "Retry $retryCount of $effectiveTotal ready to run",
                    nextActionLabel = "Retry now",
                    nextAction = DiagnosticNextAction.RETRY_NOW
                )
            }
        } else {
            RecordingDiagnosticReason(
                reason = "Queued for upload",
                nextActionLabel = "Upload now",
                nextAction = DiagnosticNextAction.TRIGGER_UPLOAD_QUEUE
            )
        }
    }

    private fun retryWord(count: Int): String = if (count == 1) "retry" else "retries"
}

object PipelineDiagnosticReportFormatter {

    fun formatDurationAge(ageMillis: Long?): String {
        if (ageMillis == null || ageMillis < 0L) return "None"
        return RetryScheduleConfig.formatCountdownDuration(ageMillis.coerceAtLeast(60_000L))
    }

    fun formatTimestamp(timestampMillis: Long?): String {
        if (timestampMillis == null || timestampMillis <= 0L) return "Never"
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(timestampMillis))
    }

    fun buildReport(
        summary: PipelineHealthSummary,
        recordings: List<RecordingDiagnosticItem>,
        events: List<PipelineEventEntity>,
        manufacturer: String,
        model: String,
        androidRelease: String,
        sdkInt: Int,
        appVersionName: String,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        val rawReport = buildString {
            appendLine("Call Vault Diagnostic Report (Redacted)")
            appendLine("Generated: ${formatTimestamp(nowMillis)}")
            appendLine("App: $appVersionName | Device: $manufacturer $model | Android $androidRelease (API $sdkInt)")
            appendLine("Privacy: Strict Zero-PII (No filenames, URIs, emails, or tokens)")
            appendLine()

            appendLine("=== HEALTH SUMMARY ===")
            appendLine("Backup enabled: ${if (summary.backupEnabled) "YES" else "NO"}")
            appendLine("Drive connected: ${if (summary.driveConnected) "YES" else "NO"}")
            appendLine("Auth state: ${summary.authState.name}")
            appendLine("Folder access: ${if (!summary.folderSelected) "NOT_SELECTED" else summary.folderAccessState.name}")
            appendLine("Media permission: ${if (summary.mediaPermissionGranted) "GRANTED" else "DENIED"}")
            appendLine("Notifications permission: ${if (summary.notificationsGranted) "ALLOWED" else "BLOCKED"}")
            appendLine("Battery restriction: ${if (summary.batteryOptimizationExempt) "UNRESTRICTED" else "OPTIMIZED_RESTRICTED"}")
            appendLine("Background power status: ${summary.effectivePowerStatus.name}")
            appendLine("App standby bucket: ${BackgroundPowerAssessment.formatStandbyBucketLabel(summary.appStandbyBucket)}")
            appendLine("App background restricted: ${if (summary.isAppBackgroundRestricted) "RESTRICTED" else "ALLOWED"}")
            appendLine("Upload network mode: ${if (summary.wifiOnly) "Wi-Fi only" else "Mobile data & Wi-Fi"}")
            appendLine("Pending items: ${summary.pendingCount}")
            appendLine("Oldest pending age: ${formatDurationAge(summary.oldestPendingAgeMillis)}")
            appendLine("Last trigger time: ${formatTimestamp(summary.lastTriggerTimeMillis)}")
            appendLine("Last worker run: ${formatTimestamp(summary.lastWorkerRunTimestamp)}")
            appendLine("Last successful upload: ${formatTimestamp(summary.lastSuccessfulUploadTimeMillis)}")
            appendLine("Process start time: ${formatTimestamp(summary.processStartTimeMillis)}")
            appendLine("Force-stopped recently: ${summary.forceStopAssessment.status.name} (${summary.forceStopAssessment.summary})")
            appendLine()

            appendLine("=== RECENT RECORDINGS (${recordings.size}) ===")
            if (recordings.isEmpty()) {
                appendLine("None")
            } else {
                recordings.forEach { rec ->
                    val nextPart = rec.diagnostic.nextActionLabel?.let { " | next=$it" } ?: ""
                    appendLine(
                        "#${rec.recordingId} | status=${rec.uploadStatus.name} (file=${rec.fileStatus.name}) | " +
                            "format=${rec.fileFormat.uppercase(Locale.US)} | bytes=${rec.fileSize} | " +
                            "retries=${rec.retryCount}/${rec.maxRetries} | reason=${rec.diagnostic.reason}$nextPart"
                    )
                }
            }
            appendLine()

            val cappedEvents = events.take(100)
            appendLine("=== LAST ${cappedEvents.size} PIPELINE EVENTS ===")
            if (cappedEvents.isEmpty()) {
                appendLine("None")
            } else {
                cappedEvents.forEach { ev ->
                    val recPart = ev.recordingId?.let { "#$it" } ?: "-"
                    val detailPart = ev.details?.takeIf { it.isNotBlank() }?.let { " | $it" } ?: ""
                    appendLine(
                        "${formatTimestamp(ev.timestamp)} | ${ev.stage} | ${ev.result} | " +
                            "${ev.reasonCode} | rec=$recPart$detailPart"
                    )
                }
            }
        }
        return RedactingLogger.redact(rawReport)
    }
}
