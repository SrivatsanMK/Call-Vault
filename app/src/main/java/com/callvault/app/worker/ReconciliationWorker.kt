package com.callvault.app.worker

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.callvault.app.R
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Reconciliation & manual expedited scan worker.
 *
 * Used both as:
 * 1. The periodic safety-net reconciliation scan (30m flex 10m for MediaStore; 15m flex 5m for
 *    SAF-chosen folders that lack OS change push notifications, plus EXPIRED auth auto-recovery).
 * 2. An expedited one-time scan triggered from the Dashboard refresh button.
 */
class ReconciliationWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    @VisibleForTesting
    internal var entryPointOverride: WorkerEntryPoint? = null

    @VisibleForTesting
    internal var uploadEnqueueOverride: (suspend (Context, SettingsRepository, ExistingWorkPolicy) -> Unit)? = null

    @VisibleForTesting
    internal var backfillContinuationOverride: ((Context) -> Unit)? = null

    private fun resolveEntryPoint(): WorkerEntryPoint {
        return entryPointOverride ?: EntryPointAccessors.fromApplication(
            applicationContext,
            WorkerEntryPoint::class.java
        )
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val entryPoint = resolveEntryPoint()
        val notification = entryPoint.notificationHelper().createUploadForegroundNotification(
            progressPercent = -1,
            title = applicationContext.getString(R.string.app_name),
            message = applicationContext.getString(R.string.scan_foreground_notification_msg)
        )
        return ForegroundInfo(
            NotificationHelper.NOTIFICATION_ID_FOREGROUND_SCAN,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    override suspend fun doWork(): Result {
        RedactingLogger.i("ReconciliationWorker", "Executing reconciliation scan")

        val entryPoint = resolveEntryPoint()
        runCatching {
            entryPoint.backgroundActivityRepository().recordWorkerRun(WorkerRunType.RECONCILIATION)
        }
        val scanner = entryPoint.recordingScanner()
        val settingsRepository = entryPoint.settingsRepository()
        val authManager = entryPoint.googleAuthManager()
        val notificationHelper = entryPoint.notificationHelper()
        val uploadDao = entryPoint.uploadDao()

        val settings = settingsRepository.settings.first()
        var recoveredFromExpired = false
        val isExplicitBackfill = inputData.getBoolean(WorkScheduler.KEY_BACKFILL_EXISTING, false)
        val shouldRunBackfill = settings.backupEnabled &&
            settings.backupExistingRecordings &&
            (isExplicitBackfill || settings.existingBackfillPending)
        var backfillQueuedAny = false

        val initialAuthState = authManager.awaitInitialized()

        // Keep silent auth auto-recovery strictly limited to EXPIRED state
        if (initialAuthState == AuthState.EXPIRED && settings.isDriveConnected) {
            RedactingLogger.i("ReconciliationWorker", "AuthState is EXPIRED; trying silent token auto-recovery")
            when (authManager.getSilentAccessToken(applicationContext)) {
                is SilentTokenResult.Token -> {
                    RedactingLogger.i("ReconciliationWorker", "Silent token auto-recovery succeeded")
                    authManager.setAuthState(AuthState.CONNECTED)
                    notificationHelper.cancelAuthRequired()
                    recoveredFromExpired = true
                }
                is SilentTokenResult.NeedsConsent -> {
                    RedactingLogger.w("ReconciliationWorker", "Silent token auto-recovery requires user consent")
                }
                is SilentTokenResult.NetworkError -> {
                    RedactingLogger.w("ReconciliationWorker", "Silent token auto-recovery hit transient error; will retry next cycle")
                }
            }
        }

        val scanResult = try {
            if (shouldRunBackfill) {
                val summary = scanner.backfillExistingRecordings(isStoppedCheck = { isStopped })
                backfillQueuedAny = summary.queuedCount > 0
                if (!summary.completed && isStopped) {
                    val latestSettings = settingsRepository.settings.first()
                    if (latestSettings.backupEnabled &&
                        latestSettings.backupExistingRecordings &&
                        latestSettings.existingBackfillPending
                    ) {
                        RedactingLogger.i(
                            "ReconciliationWorker",
                            "Existing backfill interrupted before completion; scheduling continuation"
                        )
                        scheduleExistingBackfillContinuation()
                    }
                }
            } else if (!isExplicitBackfill) {
                scanner.scanNow()
                scanner.runFullSweepSafetyNet()
            }
            Result.success()
        } catch (e: CancellationException) {
            if (isStopped) {
                val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason.toString() else "PRE_API31"
                withContext(NonCancellable) {
                    runCatching {
                        entryPoint.pipelineEventLogger().log(
                            stage = PipelineStage.WORKER,
                            result = PipelineResult.STOPPED,
                            reasonCode = PipelineReasonCode.WORKER_STOPPED,
                            details = "worker=ReconciliationWorker stopReason=$reason"
                        )
                    }
                    if (shouldRunBackfill) {
                        runCatching {
                            val latestSettings = settingsRepository.settings.first()
                            if (latestSettings.backupEnabled &&
                                latestSettings.backupExistingRecordings &&
                                latestSettings.existingBackfillPending
                            ) {
                                scheduleExistingBackfillContinuation()
                            }
                        }
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            RedactingLogger.e("ReconciliationWorker", "Error during reconciliation scan", e)
            Result.retry()
        }

        // Recover orphaned UPLOADING rows before running stall detectors so they become visible immediately
        runCatching {
            entryPoint.uploadWatchdog().resetOrphanedUploadingIfIdle()
        }

        val pendingOutcome = runCatching {
            entryPoint.pendingTooLongDetector().checkAndRecover()
        }.getOrDefault(com.callvault.app.domain.usecase.PendingTooLongDetector.DetectionOutcome())

        val watchdogKicked = if (pendingOutcome.forcedExpeditedUpload) {
            true
        } else {
            runCatching {
                entryPoint.uploadWatchdog().checkAndKickIfStalled()
            }.getOrDefault(false)
        }

        val latestSettings = settingsRepository.settings.first()
        val currentAuthState = authManager.awaitInitialized()
        if (recoveredFromExpired && latestSettings.backupEnabled) {
            enqueueUploadQueue(
                settingsRepository = settingsRepository,
                policy = ExistingWorkPolicy.APPEND_OR_REPLACE
            )
        } else if (!watchdogKicked &&
            latestSettings.backupEnabled &&
            currentAuthState == AuthState.CONNECTED
        ) {
            if (backfillQueuedAny || uploadDao.getDuePendingUploadsCount(System.currentTimeMillis()) > 0) {
                enqueueUploadQueue(
                    settingsRepository = settingsRepository,
                    policy = ExistingWorkPolicy.KEEP
                )
            } else {
                RetryScheduler.scheduleNextWakeup(
                    context = applicationContext,
                    uploadDao = uploadDao,
                    settingsRepository = settingsRepository
                )
            }
        }

        return scanResult
    }

    private fun scheduleExistingBackfillContinuation() {
        backfillContinuationOverride?.let {
            it.invoke(applicationContext)
            return
        }
        WorkScheduler.scheduleExistingBackfillScan(applicationContext)
    }

    private suspend fun enqueueUploadQueue(
        settingsRepository: SettingsRepository,
        policy: ExistingWorkPolicy
    ) {
        uploadEnqueueOverride?.let {
            it.invoke(applicationContext, settingsRepository, policy)
            return
        }
        WorkScheduler.scheduleUploadWork(
            context = applicationContext,
            settingsRepository = settingsRepository,
            isExpedited = true,
            policy = policy
        )
    }
}
