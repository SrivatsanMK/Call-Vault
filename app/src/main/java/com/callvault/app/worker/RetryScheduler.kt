package com.callvault.app.worker

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates per-recording retry wakeups using a single unique WorkManager OneTimeWork
 * ([WORK_NAME_RETRY_WAKEUP]) pinned to `MIN(nextRetryAt)` across RETRY_PENDING recordings.
 */
@Singleton
class RetryScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val uploadDao: UploadDao,
    private val settingsRepository: SettingsRepository,
    private val pipelineEventLogger: PipelineEventLogger
) {

    constructor(
        context: Context,
        uploadDao: UploadDao,
        settingsRepository: SettingsRepository
    ) : this(context, uploadDao, settingsRepository, NoOpPipelineEventLogger)

    data class WakeupScheduleResult(
        val initialDelayMillis: Long,
        val wifiOnly: Boolean
    )

    // Internal test hook (delegated by UploadWorker and tests)
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var onWakeupScheduledForTest: ((WakeupScheduleResult?) -> Unit)? = null

    /**
     * Recalculates [nextRetryAt] or failure exhaustion for pending [UploadStatus.RETRY_PENDING]
     * items when retry settings are edited, then reschedules the single wakeup worker.
     *
     * When [newRetryEnabled] is false, already-scheduled [UploadStatus.RETRY_PENDING] items keep
     * their scheduled attempt and will fail finally if that attempt fails.
     */
    suspend fun recalculateForRetrySettingsChange(
        newRetryEnabled: Boolean,
        newScheduleMinutes: List<Int>
    ): WakeupScheduleResult? = withContext(Dispatchers.IO) {
        if (newRetryEnabled) {
            val now = currentTimeMillisProvider()
            val retryPending = uploadDao.getRetryPendingUploads()
            for (item in retryPending) {
                if (item.uploadStatus != UploadStatus.RETRY_PENDING) continue
                // Manual "Retry" resets retryCount = 0 and nextRetryAt = null for immediate upload.
                if (item.retryCount <= 0 && item.nextRetryAt == null) continue

                val scheduleIndex = (item.retryCount - 1).coerceAtLeast(0)
                if (scheduleIndex >= newScheduleMinutes.size) {
                    val reason = cleanExistingReason(item.errorMessage)
                        ?: "Retry limit reached after ${item.retryCount} retries"
                    val finalMessage = "Gave up after ${item.retryCount} retries: $reason"
                    uploadDao.markFailedWithFailureTimestamp(
                        uploadId = item.uploadId,
                        errorMessage = finalMessage,
                        lastFailureAt = item.lastFailureAt ?: now
                    )
                } else {
                    val baseFailureAt = item.lastFailureAt ?: now
                    val updatedNextRetryAt = baseFailureAt + newScheduleMinutes[scheduleIndex] * 60_000L
                    uploadDao.updateRetryNextAttemptAt(item.uploadId, updatedNextRetryAt)
                }
            }
        }
        scheduleNextWakeup()
    }

    /**
     * Computes `MIN(nextRetryAt)` over `RETRY_PENDING` recordings and enqueues ONE unique
     * `OneTimeWork` ([WORK_NAME_RETRY_WAKEUP], [ExistingWorkPolicy.REPLACE]) with the computed
     * initial delay and active network constraint (`UNMETERED` if Wi-Fi only, else `CONNECTED`).
     *
     * If any `RETRY_PENDING` recording's `nextRetryAt` is already in the past (or null),
     * the delay is clamped to 0 so it runs immediately once network constraints are satisfied.
     */
    suspend fun scheduleNextWakeup(
        fallbackDelayMillis: Long? = null,
        allowWaitingWakeup: Boolean = true
    ): WakeupScheduleResult? = withContext(Dispatchers.IO) {
        val now = currentTimeMillisProvider()
        val settings = settingsRepository.settings.first()
        scheduleNextWakeupInternal(
            context = context,
            uploadDao = uploadDao,
            settings = settings,
            now = now,
            fallbackDelayMillis = fallbackDelayMillis,
            allowWaitingWakeup = allowWaitingWakeup,
            onScheduledForTest = onWakeupScheduledForTest,
            pipelineEventLogger = pipelineEventLogger
        )
    }

    companion object {
        private const val TAG = "RetryScheduler"
        const val WORK_NAME_RETRY_WAKEUP = "upload_retry_wakeup"
        const val WAITING_SAFETY_WAKEUP_DELAY_MS = 30_000L

        fun buildWakeupWorkRequest(
            wifiOnly: Boolean,
            initialDelayMillis: Long
        ): OneTimeWorkRequest {
            val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(networkType)
                .build()

            val builder = OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkScheduler.UPLOAD_BACKOFF_INITIAL_SECONDS,
                    TimeUnit.SECONDS
                )
            if (initialDelayMillis > 0L) {
                builder.setInitialDelay(initialDelayMillis, TimeUnit.MILLISECONDS)
            }
            return builder.build()
        }

        suspend fun scheduleNextWakeup(
            context: Context,
            uploadDao: UploadDao,
            settingsRepository: SettingsRepository,
            nowMillis: Long = System.currentTimeMillis(),
            fallbackDelayMillis: Long? = null,
            allowWaitingWakeup: Boolean = true,
            pipelineEventLogger: PipelineEventLogger = NoOpPipelineEventLogger
        ): WakeupScheduleResult? = withContext(Dispatchers.IO) {
            val settings = settingsRepository.settings.first()
            scheduleNextWakeupInternal(
                context = context,
                uploadDao = uploadDao,
                settings = settings,
                now = nowMillis,
                fallbackDelayMillis = fallbackDelayMillis,
                allowWaitingWakeup = allowWaitingWakeup,
                onScheduledForTest = null,
                pipelineEventLogger = pipelineEventLogger
            )
        }

        private suspend fun scheduleNextWakeupInternal(
            context: Context,
            uploadDao: UploadDao,
            settings: AppSettings,
            now: Long,
            fallbackDelayMillis: Long? = null,
            allowWaitingWakeup: Boolean = true,
            onScheduledForTest: ((WakeupScheduleResult?) -> Unit)?,
            pipelineEventLogger: PipelineEventLogger = NoOpPipelineEventLogger
        ): WakeupScheduleResult? {
            if (!settings.backupEnabled) {
                cancelWakeup(context)
                onScheduledForTest?.invoke(null)
                return null
            }

            val minNextRetryAt = uploadDao.getMinNextRetryAt()
            val hasDueRetry = uploadDao.hasDueRetryPending(now)

            val retryDelayMillis: Long? = when {
                hasDueRetry -> 0L
                minNextRetryAt != null -> (minNextRetryAt - now).coerceAtLeast(0L)
                else -> null
            }
            val waitingSafetyDelayMillis: Long? = if (
                allowWaitingWakeup &&
                retryDelayMillis == null &&
                fallbackDelayMillis == null &&
                uploadDao.getDuePendingUploadsCount(now) > 0
            ) {
                WAITING_SAFETY_WAKEUP_DELAY_MS
            } else {
                null
            }
            val delayMillis = listOfNotNull(
                retryDelayMillis,
                fallbackDelayMillis?.coerceAtLeast(0L),
                waitingSafetyDelayMillis
            ).minOrNull()
            if (delayMillis == null) {
                cancelWakeup(context)
                onScheduledForTest?.invoke(null)
                return null
            }

            val request = buildWakeupWorkRequest(
                wifiOnly = settings.wifiOnly,
                initialDelayMillis = delayMillis
            )

            try {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    WORK_NAME_RETRY_WAKEUP,
                    ExistingWorkPolicy.REPLACE,
                    request
                )
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.SCHEDULER,
                        result = PipelineResult.OK,
                        reasonCode = PipelineReasonCode.WORK_RESCHEDULED,
                        details = "work=retry_wakeup delayMs=$delayMillis wifiOnly=${settings.wifiOnly}"
                    )
                }
                RedactingLogger.i(
                    TAG,
                    "Scheduled $WORK_NAME_RETRY_WAKEUP (delayMs=$delayMillis, wifiOnly=${settings.wifiOnly})"
                )
            } catch (e: Exception) {
                RedactingLogger.w(TAG, "Could not enqueue $WORK_NAME_RETRY_WAKEUP", e)
            }

            val result = WakeupScheduleResult(
                initialDelayMillis = delayMillis,
                wifiOnly = settings.wifiOnly
            )
            onScheduledForTest?.invoke(result)
            return result
        }

        fun cancelWakeup(context: Context) {
            try {
                WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME_RETRY_WAKEUP)
            } catch (e: Exception) {
                RedactingLogger.w(TAG, "Could not cancel $WORK_NAME_RETRY_WAKEUP", e)
            }
        }

        private fun cleanExistingReason(errorMessage: String?): String? {
            if (errorMessage.isNullOrBlank()) return null
            val prefixRegex = Regex("""^Gave up after \d+ retries:\s*""")
            return errorMessage.replaceFirst(prefixRegex, "").trim().takeIf { it.isNotEmpty() }
        }
    }
}
