package com.callvault.app.worker

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import com.callvault.app.R
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Persistent Google Drive upload worker safety net.
 * Loops inside doWork() until eligible items are drained, delegating per-item uploads to [UploadProcessor].
 */
@HiltWorker
class UploadWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted private val params: WorkerParameters,
    private val uploadDao: UploadDao,
    private val settingsRepository: SettingsRepository,
    private val notificationHelper: NotificationHelper,
    private val uploadProcessor: UploadProcessor,
    private val backgroundActivityRepository: BackgroundActivityRepository,
    private val retryScheduler: RetryScheduler,
    private val pipelineEventLogger: PipelineEventLogger
) : CoroutineWorker(appContext, params) {

    constructor(
        appContext: Context,
        params: WorkerParameters,
        uploadDao: UploadDao,
        settingsRepository: SettingsRepository,
        notificationHelper: NotificationHelper,
        uploadProcessor: UploadProcessor,
        backgroundActivityRepository: BackgroundActivityRepository,
        retryScheduler: RetryScheduler
    ) : this(
        appContext = appContext,
        params = params,
        uploadDao = uploadDao,
        settingsRepository = settingsRepository,
        notificationHelper = notificationHelper,
        uploadProcessor = uploadProcessor,
        backgroundActivityRepository = backgroundActivityRepository,
        retryScheduler = retryScheduler,
        pipelineEventLogger = NoOpPipelineEventLogger
    )

    companion object {
        private const val TAG = "UploadWorker"
    }

    @VisibleForTesting
    internal var networkMeteredProvider: (() -> Boolean)?
        get() = uploadProcessor.networkMeteredProvider
        set(value) {
            uploadProcessor.networkMeteredProvider = value
        }

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long
        get() = uploadProcessor.currentTimeMillisProvider
        set(value) {
            uploadProcessor.currentTimeMillisProvider = value
            retryScheduler.currentTimeMillisProvider = value
        }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = notificationHelper.createUploadForegroundNotification(
            progressPercent = -1,
            title = appContext.getString(
                R.string.upload_foreground_notification_title,
                appContext.getString(R.string.app_name)
            ),
            message = appContext.getString(R.string.upload_foreground_notification_msg)
        )
        return ForegroundInfo(
            NotificationHelper.NOTIFICATION_ID_FOREGROUND_UPLOAD,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runCatching {
            backgroundActivityRepository.recordWorkerRun(WorkerRunType.UPLOAD)
        }
        val settings = settingsRepository.settings.first()
        if (!settings.backupEnabled) {
            RedactingLogger.i(TAG, "Automatic backup is toggled OFF; canceling queue execution")
            return@withContext Result.success()
        }

        var uploadedCount = 0
        var completionNotified = false
        var foregroundPromoted = false
        var infrastructureWakeupDelayMinutes: Long? = null
        var pausedForAuthOrQuota = false
        val skippedInProgressIds = mutableSetOf<String>()

        try {
            if (!uploadProcessor.isNetworkSatisfied(settings.wifiOnly)) {
                RedactingLogger.i(TAG, "Network constraints not met (wifiOnly=${settings.wifiOnly}); will retry when satisfied")
                logNetworkSkip(settings.wifiOnly)
                val (result, wakeupMinutes) = handleInfrastructureRetry()
                infrastructureWakeupDelayMinutes = wakeupMinutes
                return@withContext result
            }

            // Reset orphaned UPLOADING rows left behind if a previous worker was killed without cleanup
            if (uploadProcessor.activeUploadIdsSnapshot().isEmpty()) {
                WorkScheduler.resetStuckUploads(
                    uploadDao = uploadDao,
                    maxAgeMinutes = 3L,
                    nowMillis = currentTimeMillisProvider()
                )
            }

            runCatching {
                settingsRepository.setLastUploadRunTimestamp(currentTimeMillisProvider())
            }

            while (!isStopped) {
                val latestSettings = settingsRepository.settings.first()
                if (!latestSettings.backupEnabled) {
                    RedactingLogger.i(TAG, "Automatic backup disabled mid-run; stopping queue")
                    pausedForAuthOrQuota = true
                    break
                }
                if (!uploadProcessor.isNetworkSatisfied(latestSettings.wifiOnly)) {
                    RedactingLogger.i(TAG, "Network constraints no longer met; pausing queue for retry")
                    logNetworkSkip(latestSettings.wifiOnly)
                    val (result, wakeupMinutes) = handleInfrastructureRetry()
                    infrastructureWakeupDelayMinutes = wakeupMinutes
                    return@withContext result
                }

                val now = currentTimeMillisProvider()
                val excludedIds = (uploadProcessor.activeUploadIdsSnapshot() + skippedInProgressIds).toList()
                val upload = if (excludedIds.isEmpty()) {
                    uploadDao.getNextPendingUpload(now)
                } else {
                    uploadDao.getNextPendingUploadExcluding(now, excludedIds)
                } ?: break

                val outcome = uploadProcessor.processUpload(
                    uploadId = upload.uploadId,
                    isStoppedCheck = { isStopped },
                    promoteForeground = {
                        if (!foregroundPromoted) {
                            try {
                                setForeground(getForegroundInfo())
                                foregroundPromoted = true
                            } catch (e: Exception) {
                                RedactingLogger.e(TAG, "Could not set foreground service info", e)
                            }
                        }
                    },
                    notifyOnComplete = false,
                    notifyOnFailure = true,
                    enforceBackupAndNetworkSettings = true
                )

                when (outcome) {
                    is UploadProcessor.UploadItemResult.Completed -> {
                        uploadedCount++
                    }
                    is UploadProcessor.UploadItemResult.RetryScheduled -> {
                        // Item is now waiting for its own nextRetryAt; continue draining eligible queue items.
                    }
                    is UploadProcessor.UploadItemResult.DeferredToQueue -> {
                        if (outcome.isAlreadyInProgress) {
                            skippedInProgressIds.add(upload.uploadId)
                            continue
                        }
                        if (!outcome.shouldRetryWorker) {
                            pausedForAuthOrQuota = true
                            return@withContext Result.success()
                        }
                        val (result, wakeupMinutes) = handleInfrastructureRetry()
                        infrastructureWakeupDelayMinutes = wakeupMinutes
                        return@withContext result
                    }
                    is UploadProcessor.UploadItemResult.AuthOrQuotaBlocked -> {
                        pausedForAuthOrQuota = true
                        return@withContext Result.success()
                    }
                    is UploadProcessor.UploadItemResult.Failed -> {
                        // Permanently failed item; continue draining remaining queue items
                    }
                }
            }
        } catch (e: CancellationException) {
            RedactingLogger.w(TAG, "UploadWorker coroutine was cancelled", e)
            val isTimeout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                stopReason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT ||
                    stopReason == WorkInfo.STOP_REASON_TIMEOUT
            } else {
                false
            }
            if (isTimeout) {
                RedactingLogger.w(TAG, "Foreground service timeout detected on cancellation. Scheduling continuation.")
                WorkScheduler.scheduleUploadWorkAsync(
                    appContext,
                    settingsRepository,
                    isExpedited = true,
                    policy = ExistingWorkPolicy.APPEND_OR_REPLACE
                )
            }
            throw e
        } finally {
            withContext(NonCancellable) {
                if (foregroundPromoted) {
                    notificationHelper.cancelUploadForeground()
                    RedactingLogger.i(TAG, "Upload queue drained/exiting; stopping foreground notification")
                }
                if (uploadedCount > 0 && !completionNotified) {
                    completionNotified = true
                    notificationHelper.showUploadCompleted(uploadedCount)
                }
                if (isStopped) {
                    val stopCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason.toString() else "PRE_API31"
                    runCatching {
                        pipelineEventLogger.log(
                            stage = PipelineStage.WORKER,
                            result = PipelineResult.STOPPED,
                            reasonCode = PipelineReasonCode.WORKER_STOPPED,
                            details = "worker=UploadWorker stopReason=$stopCode"
                        )
                    }
                }
                val fallbackMs = infrastructureWakeupDelayMinutes?.let { TimeUnit.MINUTES.toMillis(it) }
                retryScheduler.scheduleNextWakeup(
                    fallbackDelayMillis = fallbackMs,
                    allowWaitingWakeup = !pausedForAuthOrQuota
                )
            }
        }

        Result.success()
    }

    private suspend fun logNetworkSkip(wifiOnly: Boolean) {
        val code = if (!uploadProcessor.isNetworkConnected()) {
            PipelineReasonCode.UPLOAD_SKIPPED_NO_NETWORK
        } else {
            PipelineReasonCode.UPLOAD_SKIPPED_WIFI_ONLY
        }
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.UPLOAD,
                result = PipelineResult.SKIPPED,
                reasonCode = code,
                details = "worker=UploadWorker wifiOnly=$wifiOnly"
            )
        }
    }

    /**
     * Reserves Result.retry() for global infrastructure/network problems only.
     * Once worker backoff attempts hit [WorkScheduler.MAX_EXPONENTIAL_BACKOFF_ATTEMPTS], returns
     * Result.success() so main [WorkScheduler.WORK_NAME_UPLOAD] is never left delayed or blocked,
     * handing the delayed wakeup off to [RetryScheduler.WORK_NAME_RETRY_WAKEUP].
     */
    private suspend fun handleInfrastructureRetry(): Pair<Result, Long?> {
        if (runAttemptCount >= WorkScheduler.MAX_EXPONENTIAL_BACKOFF_ATTEMPTS) {
            RedactingLogger.i(
                TAG,
                "Infrastructure retry reached ${WorkScheduler.MAX_EXPONENTIAL_BACKOFF_ATTEMPTS} attempts; offloading ${WorkScheduler.UPLOAD_BACKOFF_MAX_MINUTES}m wakeup to RetryScheduler so main upload work stays immediate"
            )
            return Result.success() to WorkScheduler.UPLOAD_BACKOFF_MAX_MINUTES
        }
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.SCHEDULER,
                result = PipelineResult.OK,
                reasonCode = PipelineReasonCode.WORK_RESCHEDULED,
                details = "work=UploadWorker backoffAttempt=$runAttemptCount"
            )
        }
        // Always arm RetryScheduler with a durable 15m safety net during exponential backoff so
        // waiting uploads are never stranded without a wakeup if Result.retry() is throttled.
        return Result.retry() to WorkScheduler.UPLOAD_BACKOFF_MAX_MINUTES
    }
}
