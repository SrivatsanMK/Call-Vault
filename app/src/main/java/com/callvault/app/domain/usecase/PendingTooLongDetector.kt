package com.callvault.app.domain.usecase

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.work.ExistingWorkPolicy
import com.callvault.app.data.local.dao.PipelineEventDao
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight self-monitoring "pending too long" detector invoked inside
 * [com.callvault.app.worker.ReconciliationWorker].
 *
 * When READY recordings have waited > 15 minutes while network, Drive auth, and folder access
 * are all healthy:
 * 1. Forces an expedited upload run.
 * 2. If still blocked across 2 more reconciliations (streak reaches 3), posts ONE generic,
 *    privacy-safe notification linking to Troubleshooting > Why isn't my recording uploaded?.
 *
 * Uses no extra workers, timers, wake locks, or foreground services.
 */
@Singleton
class PendingTooLongDetector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val pipelineEventDao: PipelineEventDao,
    private val settingsRepository: SettingsRepository,
    private val googleAuthManager: GoogleAuthManager,
    private val folderAccessManager: FolderAccessManager,
    private val uploadProcessor: UploadProcessor,
    private val notificationHelper: NotificationHelper,
    private val pipelineEventLogger: PipelineEventLogger
) {

    constructor(
        context: Context,
        pipelineEventDao: PipelineEventDao,
        settingsRepository: SettingsRepository,
        googleAuthManager: GoogleAuthManager,
        folderAccessManager: FolderAccessManager,
        uploadProcessor: UploadProcessor,
        notificationHelper: NotificationHelper
    ) : this(
        context = context,
        pipelineEventDao = pipelineEventDao,
        settingsRepository = settingsRepository,
        googleAuthManager = googleAuthManager,
        folderAccessManager = folderAccessManager,
        uploadProcessor = uploadProcessor,
        notificationHelper = notificationHelper,
        pipelineEventLogger = NoOpPipelineEventLogger
    )

    data class DetectionOutcome(
        val pendingTooLongDetected: Boolean = false,
        val forcedExpeditedUpload: Boolean = false,
        val showedNotification: Boolean = false,
        val consecutiveStallCount: Int = 0
    )

    companion object {
        private const val TAG = "PendingTooLongDetector"
        const val PENDING_TOO_LONG_THRESHOLD_MS = 15L * 60L * 1000L // 15 minutes
        const val NOTIFY_AT_CONSECUTIVE_RUNS = 3 // Initial detection + 2 more reconciliations
    }

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var scheduleExpeditedUploadOverride: (suspend (ExistingWorkPolicy) -> Unit)? = null

    suspend fun checkAndRecover(): DetectionOutcome {
        val now = currentTimeMillisProvider()
        val settings = settingsRepository.settings.first()
        if (!settings.backupEnabled || !settings.isDriveConnected || !settings.isFolderSelected) {
            clearMonitorStateIfNeeded(settings.pendingTooLongStallStreak, settings.pendingTooLongNotified, cancelNotification = true)
            return DetectionOutcome()
        }

        val oldestEligibleAt = pipelineEventDao.getOldestReadyPendingEligibleTimestamp(now)
        val pendingTooLong = oldestEligibleAt != null &&
            oldestEligibleAt > 0L &&
            (now - oldestEligibleAt) > PENDING_TOO_LONG_THRESHOLD_MS

        if (!pendingTooLong) {
            clearMonitorStateIfNeeded(settings.pendingTooLongStallStreak, settings.pendingTooLongNotified, cancelNotification = true)
            return DetectionOutcome()
        }

        val authOk = googleAuthManager.awaitInitialized() == AuthState.CONNECTED
        val networkOk = uploadProcessor.isNetworkSatisfied(settings.wifiOnly)
        val folderConfig = FolderConfig.fromSettings(settings)
        val folderOk = runCatching {
            folderAccessManager.getActiveSource().isAccessible(folderConfig) == AccessState.OK
        }.getOrDefault(false) && folderAccessManager.accessState.value == AccessState.OK

        if (!authOk || !networkOk || !folderOk) {
            // Do not count cycles blocked by expected offline/auth/folder issues as unexplained stalls.
            clearMonitorStateIfNeeded(settings.pendingTooLongStallStreak, settings.pendingTooLongNotified, cancelNotification = false)
            return DetectionOutcome()
        }

        if (uploadProcessor.activeUploadIdsSnapshot().isNotEmpty()) {
            // Queue is actively uploading (e.g. large existing-recordings backfill); not stalled.
            clearMonitorStateIfNeeded(
                settings.pendingTooLongStallStreak,
                settings.pendingTooLongNotified,
                cancelNotification = true
            )
            return DetectionOutcome()
        }

        val newStreak = settings.pendingTooLongStallStreak + 1
        val ageMinutes = ((now - oldestEligibleAt) / 60_000L).coerceAtLeast(15L)

        RedactingLogger.w(
            TAG,
            "Detected READY recording waiting ${ageMinutes}m while network/auth/folder are healthy (streak=$newStreak); forcing expedited upload"
        )

        val policy = ExistingWorkPolicy.REPLACE
        val override = scheduleExpeditedUploadOverride
        if (override != null) {
            override.invoke(policy)
        } else {
            WorkScheduler.scheduleUploadWork(
                context = context,
                settingsRepository = settingsRepository,
                isExpedited = true,
                policy = policy
            )
        }

        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.SCHEDULER,
                result = PipelineResult.OK,
                reasonCode = PipelineReasonCode.WATCHDOG_KICK,
                details = "detector=pending_too_long ageMin=$ageMinutes streak=$newStreak policy=${policy.name}"
            )
        }

        val shouldNotify = newStreak >= NOTIFY_AT_CONSECUTIVE_RUNS && !settings.pendingTooLongNotified
        if (shouldNotify) {
            notificationHelper.showPendingTooLong()
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.SCHEDULER,
                    result = PipelineResult.PAUSED,
                    reasonCode = PipelineReasonCode.PENDING_TOO_LONG_NOTIFY,
                    details = "ageMin=$ageMinutes streak=$newStreak"
                )
            }
        }

        val persistedNotified = settings.pendingTooLongNotified || shouldNotify
        settingsRepository.updatePendingTooLongMonitorState(
            stallStreak = newStreak,
            notified = persistedNotified
        )

        return DetectionOutcome(
            pendingTooLongDetected = true,
            forcedExpeditedUpload = true,
            showedNotification = shouldNotify,
            consecutiveStallCount = newStreak
        )
    }

    private suspend fun clearMonitorStateIfNeeded(
        currentStreak: Int,
        currentlyNotified: Boolean,
        cancelNotification: Boolean
    ) {
        if (currentStreak != 0 || currentlyNotified) {
            settingsRepository.updatePendingTooLongMonitorState(stallStreak = 0, notified = false)
        }
        if (cancelNotification) {
            notificationHelper.cancelPendingTooLong()
        }
    }
}
