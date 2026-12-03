package com.callvault.app.domain.usecase

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.work.ExistingWorkPolicy
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.RedactingLogger
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Self-heal watchdog for stalled upload queues.
 *
 * When a READY recording is WAITING or due RETRY_PENDING with network and Drive auth satisfied,
 * and has been eligible for more than [STALL_THRESHOLD_MS] (3 minutes) without any upload worker run,
 * kicks an immediate expedited upload run and logs [PipelineReasonCode.WATCHDOG_KICK].
 */
@Singleton
class UploadWatchdog @Inject constructor(
    @ApplicationContext private val context: Context,
    private val uploadDao: UploadDao,
    private val recordingDao: RecordingDao,
    private val settingsRepository: SettingsRepository,
    private val googleAuthManager: GoogleAuthManager,
    private val uploadProcessor: UploadProcessor,
    private val pipelineEventLogger: PipelineEventLogger
) {

    constructor(
        context: Context,
        uploadDao: UploadDao,
        recordingDao: RecordingDao,
        settingsRepository: SettingsRepository,
        googleAuthManager: GoogleAuthManager,
        uploadProcessor: UploadProcessor
    ) : this(
        context = context,
        uploadDao = uploadDao,
        recordingDao = recordingDao,
        settingsRepository = settingsRepository,
        googleAuthManager = googleAuthManager,
        uploadProcessor = uploadProcessor,
        pipelineEventLogger = NoOpPipelineEventLogger
    )

    companion object {
        private const val TAG = "UploadWatchdog"
        const val STALL_THRESHOLD_MS = 3L * 60L * 1000L // 3 minutes
    }

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var scheduleExpeditedUploadOverride: (suspend () -> Unit)? = null

    suspend fun resetOrphanedUploadingIfIdle(): Int {
        if (uploadProcessor.activeUploadIdsSnapshot().isNotEmpty()) {
            return 0
        }
        return WorkScheduler.resetStuckUploads(
            uploadDao = uploadDao,
            maxAgeMinutes = 3L,
            nowMillis = currentTimeMillisProvider()
        )
    }

    suspend fun checkAndKickIfStalled(): Boolean {
        val now = currentTimeMillisProvider()
        val settings = settingsRepository.settings.first()
        if (!settings.backupEnabled || !settings.isDriveConnected || !settings.isFolderSelected) {
            return false
        }
        if (googleAuthManager.awaitInitialized() != AuthState.CONNECTED) {
            return false
        }
        if (!uploadProcessor.isNetworkSatisfied(settings.wifiOnly)) {
            return false
        }
        if (uploadProcessor.activeUploadIdsSnapshot().isNotEmpty()) {
            return false
        }

        WorkScheduler.resetStuckUploads(
            uploadDao = uploadDao,
            maxAgeMinutes = 3L,
            nowMillis = now
        )

        // Only kick if no upload run occurred recently (> 3 min ago or never)
        val hasRecentUploadRun = settings.lastUploadRunTimestamp > 0L &&
            (now - settings.lastUploadRunTimestamp) <= STALL_THRESHOLD_MS
        if (hasRecentUploadRun) {
            return false
        }

        val candidate = uploadDao.getOldestEligiblePendingUpload(now) ?: return false
        val recording = recordingDao.getRecordingByIdDirect(candidate.recordingId) ?: return false

        val eligibleSince = when {
            candidate.uploadStatus == UploadStatus.RETRY_PENDING && candidate.nextRetryAt != null ->
                candidate.nextRetryAt
            else ->
                candidate.uploadEnqueuedAt ?: recording.readyAt ?: recording.detectedTimestamp
        }

        val eligibleDurationMs = now - eligibleSince
        if (eligibleSince <= 0L || eligibleDurationMs <= STALL_THRESHOLD_MS) {
            return false
        }

        RedactingLogger.w(
            TAG,
            "Watchdog detected READY upload eligible for ${eligibleDurationMs / 1000L}s without upload run; kicking expedited upload"
        )
        settingsRepository.setLastUploadRunTimestamp(now)
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.SCHEDULER,
                result = PipelineResult.OK,
                reasonCode = PipelineReasonCode.WATCHDOG_KICK,
                recordingId = candidate.recordingId,
                details = "eligibleAgeSec=${eligibleDurationMs / 1000L} status=${candidate.uploadStatus.name}"
            )
        }

        val override = scheduleExpeditedUploadOverride
        if (override != null) {
            override.invoke()
        } else {
            WorkScheduler.scheduleUploadWork(
                context = context,
                settingsRepository = settingsRepository,
                isExpedited = true,
                policy = ExistingWorkPolicy.REPLACE
            )
        }
        return true
    }
}
