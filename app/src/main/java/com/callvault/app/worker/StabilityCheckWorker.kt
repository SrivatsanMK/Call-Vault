package com.callvault.app.worker

import android.content.Context
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Bug-5 fixes applied here:
 *  1. Reads and forwards the attempt counter so StabilityChecker can enforce
 *     MAX_STABILITY_ATTEMPTS without relying on WorkManager's own retry count
 *     (which is capped at the system maximum and resets on reboot).
 *  2. When verifyAndAdvance() returns false (file still growing or unreadable),
 *     we return Result.retry() ONLY — we do NOT also enqueue a new unique work
 *     with REPLACE.  Doing both was the double-schedule bug: WorkManager would
 *     schedule an immediate re-run AND the backoff retry, burning attempts twice
 *     as fast and causing race conditions.
 */
class StabilityCheckWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    @VisibleForTesting
    internal var entryPointOverride: WorkerEntryPoint? = null

    private fun resolveEntryPoint(): WorkerEntryPoint {
        return entryPointOverride ?: EntryPointAccessors.fromApplication(
            applicationContext,
            WorkerEntryPoint::class.java
        )
    }

    override suspend fun doWork(): Result {
        val recordingId = inputData.getLong("recording_id", -1L)
        if (recordingId <= 0) {
            return Result.failure()
        }

        // Bug-5: forward attempt counter so StabilityChecker can cap at MAX_STABILITY_ATTEMPTS.
        // Use runAttemptCount + 1 because WorkManager increments runAttemptCount upon each retry.
        val attempt = maxOf(inputData.getInt("attempt", 1), runAttemptCount + 1)

        val entryPoint = resolveEntryPoint()
        runCatching {
            entryPoint.backgroundActivityRepository().recordWorkerRun(WorkerRunType.STABILITY_CHECK)
        }
        val stabilityChecker = entryPoint.stabilityChecker()

        RedactingLogger.i("StabilityWorker", "Executing stability check for recording $recordingId (attempt=$attempt)")
        val success = try {
            stabilityChecker.verifyAndAdvance(
                recordingId = recordingId,
                attempt = attempt,
                isStoppedCheck = { isStopped }
            )
        } catch (e: CancellationException) {
            if (isStopped) {
                val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason.toString() else "PRE_API31"
                withContext(NonCancellable) {
                    runCatching {
                        entryPoint.pipelineEventLogger().log(
                            stage = PipelineStage.WORKER,
                            result = PipelineResult.STOPPED,
                            reasonCode = PipelineReasonCode.WORKER_STOPPED,
                            recordingId = recordingId,
                            details = "worker=StabilityCheckWorker stopReason=$reason"
                        )
                    }
                }
            }
            throw e
        }

        return if (success) {
            Result.success()
        } else {
            // Bug-5: return retry() ONLY. Do NOT also call WorkManager.enqueueUniqueWork()
            // with REPLACE — that is the double-schedule bug that was here before.
            // WorkManager's built-in backoff handles re-scheduling.
            Result.retry()
        }
    }
}
