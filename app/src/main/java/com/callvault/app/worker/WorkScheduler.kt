package com.callvault.app.worker

import android.content.Context
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object WorkScheduler {

    const val WORK_NAME_CONTENT_TRIGGER = "callvault_content_uri_trigger"
    const val WORK_NAME_RECONCILIATION = "callvault_periodic_reconciliation"
    const val WORK_NAME_EXPEDITED_SCAN = "callvault_expedited_manual_scan"
    const val WORK_NAME_EXISTING_BACKFILL = "callvault_existing_recordings_backfill"
    const val WORK_NAME_UPLOAD = "callvault_upload_worker"
    const val KEY_BACKFILL_EXISTING = "backfill_existing_recordings"

    const val CONTENT_TRIGGER_UPDATE_DELAY_SECONDS = 1L
    const val CONTENT_TRIGGER_MAX_DELAY_SECONDS = 8L
    const val RECONCILIATION_INTERVAL_MEDIASTORE_MINUTES = 30L
    const val RECONCILIATION_FLEX_MEDIASTORE_MINUTES = 10L
    const val RECONCILIATION_INTERVAL_SAF_MINUTES = 15L
    const val RECONCILIATION_FLEX_SAF_MINUTES = 5L
    const val UPLOAD_BACKOFF_INITIAL_SECONDS = 30L
    const val UPLOAD_BACKOFF_MAX_MINUTES = 15L
    // 30s * 2^4 = 8m (<= 15m); 30s * 2^5 = 16m (> 15m)
    const val MAX_EXPONENTIAL_BACKOFF_ATTEMPTS = 5

    @VisibleForTesting
    internal var onContentTriggerScheduledForTest: ((Context) -> Unit)? = null

    @VisibleForTesting
    internal var onReconciliationScheduledForTest: ((Context, Boolean, Long, Long, ExistingPeriodicWorkPolicy) -> Unit)? = null

    @VisibleForTesting
    internal var onReconciliationCancelledForTest: ((Context) -> Unit)? = null

    @VisibleForTesting
    internal var onExpeditedScanScheduledForTest: ((Context) -> Unit)? = null

    @VisibleForTesting
    internal var onExistingBackfillScheduledForTest: ((Context) -> Unit)? = null

    @VisibleForTesting
    internal var onExistingBackfillCancelledForTest: ((Context) -> Unit)? = null

    @VisibleForTesting
    internal var onUploadWorkScheduledForTest: ((Context, ExistingWorkPolicy) -> Unit)? = null

    fun scheduleAllWork(context: Context, settingsRepository: SettingsRepository? = null) {
        RedactingLogger.i("WorkScheduler", "Scheduling all background detection and upload workers")
        scheduleContentTriggerWorker(context)
        scheduleReconciliationWorkerAsync(context, settingsRepository)
        scheduleUploadWorkAsync(context, settingsRepository, isExpedited = true)
    }

    /**
     * Checks before startup rescheduling whether expected background workers survived across
     * process death. Surviving WorkManager jobs distinguish a benign Recents swipe or OEM
     * power-mode restart from an OS Force Stop (which cancels all JobScheduler/WorkManager tasks).
     */
    fun arePipelineWorkersPreserved(context: Context, settings: AppSettings): Boolean? {
        if (!shouldScheduleReconciliation(settings)) return null
        return try {
            val wm = WorkManager.getInstance(context)
            val triggerActive = wm.getWorkInfosForUniqueWork(WORK_NAME_CONTENT_TRIGGER)
                .get(2, TimeUnit.SECONDS)
                .any {
                    it.state == androidx.work.WorkInfo.State.ENQUEUED ||
                        it.state == androidx.work.WorkInfo.State.RUNNING ||
                        it.state == androidx.work.WorkInfo.State.BLOCKED
                }
            val reconActive = wm.getWorkInfosForUniqueWork(WORK_NAME_RECONCILIATION)
                .get(2, TimeUnit.SECONDS)
                .any {
                    it.state == androidx.work.WorkInfo.State.ENQUEUED ||
                        it.state == androidx.work.WorkInfo.State.RUNNING ||
                        it.state == androidx.work.WorkInfo.State.BLOCKED
                }
            triggerActive && reconActive
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Registers a single-shot JobScheduler/WorkManager content URI observer strictly on
     * [MediaStore.Audio.Media.EXTERNAL_CONTENT_URI] (1s settle update delay, 8s max coalesce delay).
     *
     * Re-enqueued after every run via [ExistingWorkPolicy.APPEND_OR_REPLACE] and re-registered
     * on process launch, device reboot (`BOOT_COMPLETED`), and app update (`MY_PACKAGE_REPLACED`).
     *
     * PLATFORM & OEM LIMITS THAT CAN STILL DELAY THIS TRIGGER:
     * 1. Deep Doze & App Standby Buckets: When idle in Deep Doze or throttled in Rare/Restricted
     *    buckets, JobScheduler batches content-URI jobs into periodic maintenance windows even if
     *    [CONTENT_TRIGGER_MAX_DELAY_SECONDS] is 8s, unless exempted from battery optimization.
     * 2. OEM Battery Management / Autostart Killers: Aggressive OEM skins (HyperOS/MIUI, One UI
     *    sleeping apps, ColorOS/Funtouch, EMUI) can freeze WorkManager jobs or suppress
     *    BOOT_COMPLETED/MY_PACKAGE_REPLACED broadcasts unless the user sets Battery to Unrestricted.
     * 3. MediaProvider Indexing Lag & SAF: Some dialers write private/non-indexed files before
     *    notifying MediaStore, and SAF (`DocumentsContract`) trees have no OS content-URI triggers
     *    at all — which is why app-foreground scans, manual expedited scans, and 15m reconciliation remain.
     */
    internal fun buildContentTriggerWorkRequest(): OneTimeWorkRequest {
        val constraints = Constraints.Builder()
            .addContentUriTrigger(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true // triggerForDescendants
            )
            .setTriggerContentUpdateDelay(CONTENT_TRIGGER_UPDATE_DELAY_SECONDS, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(CONTENT_TRIGGER_MAX_DELAY_SECONDS, TimeUnit.SECONDS)
            .build()

        return OneTimeWorkRequestBuilder<ContentUriTriggerWorker>()
            .setConstraints(constraints)
            .build()
    }

    fun scheduleContentTriggerWorker(context: Context) {
        onContentTriggerScheduledForTest?.let {
            it.invoke(context)
            return
        }
        val appContext = context.applicationContext ?: context
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                enqueueContentTriggerIfNotPending(appContext)
            }
        } else {
            enqueueContentTriggerIfNotPending(appContext)
        }
    }

    private fun enqueueContentTriggerIfNotPending(context: Context) {
        try {
            val wm = WorkManager.getInstance(context)
            // Avoid stacking duplicate queued trigger runs when a waiting or blocked observer already exists.
            val hasPendingObserver = runCatching {
                wm.getWorkInfosForUniqueWork(WORK_NAME_CONTENT_TRIGGER)
                    .get()
                    .any {
                        it.state == androidx.work.WorkInfo.State.ENQUEUED ||
                            it.state == androidx.work.WorkInfo.State.BLOCKED
                    }
            }.getOrDefault(false)
            if (hasPendingObserver) {
                RedactingLogger.d(
                    "WorkScheduler",
                    "ContentUriTriggerWorker already enqueued/blocked; skipping duplicate enqueue"
                )
                return
            }

            val request = buildContentTriggerWorkRequest()

            wm.enqueueUniqueWork(
                WORK_NAME_CONTENT_TRIGGER,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request
            )
            RedactingLogger.i(
                "WorkScheduler",
                "Enqueued single-shot ContentUriTriggerWorker (Audio URI only, updateDelay=${CONTENT_TRIGGER_UPDATE_DELAY_SECONDS}s, maxDelay=${CONTENT_TRIGGER_MAX_DELAY_SECONDS}s)"
            )
        } catch (e: Exception) {
            RedactingLogger.e("WorkScheduler", "Failed to enqueue ContentUriTriggerWorker", e)
        }
    }

    internal fun isSafFolderUri(selectedFolderUri: String?): Boolean =
        selectedFolderUri?.trim()?.startsWith("content://") == true

    internal fun shouldScheduleReconciliation(settings: AppSettings): Boolean =
        settings.backupEnabled && settings.isDriveConnected && settings.isFolderSelected

    internal fun buildReconciliationWorkRequest(isSaf: Boolean): PeriodicWorkRequest {
        val intervalMinutes = if (isSaf) {
            RECONCILIATION_INTERVAL_SAF_MINUTES
        } else {
            RECONCILIATION_INTERVAL_MEDIASTORE_MINUTES
        }
        val flexMinutes = if (isSaf) {
            RECONCILIATION_FLEX_SAF_MINUTES
        } else {
            RECONCILIATION_FLEX_MEDIASTORE_MINUTES
        }
        return PeriodicWorkRequestBuilder<ReconciliationWorker>(
            intervalMinutes, TimeUnit.MINUTES,
            flexMinutes, TimeUnit.MINUTES
        ).build()
    }

    /**
     * Periodic safety-net reconciliation scan:
     * - 30m (flex 10m) for MediaStore sources (already watched by 1s/8s content triggers).
     * - 15m (flex 5m) for SAF-chosen folders (which have no OS change notifications).
     *
     * Scheduled ONLY when backup is enabled AND Drive is connected AND a folder is selected.
     * Cancelled when any of those preconditions becomes false, and updated with
     * [ExistingPeriodicWorkPolicy.UPDATE] when the source type changes.
     */
    suspend fun scheduleReconciliationWorker(
        context: Context,
        settingsRepository: SettingsRepository? = null
    ) {
        try {
            val repo = settingsRepository ?: try {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    WorkerEntryPoint::class.java
                ).settingsRepository()
            } catch (_: Exception) {
                null
            }

            val settings = repo?.settings?.first()
            if (settings == null || !shouldScheduleReconciliation(settings)) {
                RedactingLogger.i(
                    "WorkScheduler",
                    "Reconciliation preconditions unmet (backup=${settings?.backupEnabled}, drive=${settings?.isDriveConnected}, folder=${settings?.isFolderSelected}); cancelling"
                )
                cancelReconciliationWorker(context)
                return
            }

            val isSaf = isSafFolderUri(settings.selectedFolderUri)
            val intervalMinutes = if (isSaf) {
                RECONCILIATION_INTERVAL_SAF_MINUTES
            } else {
                RECONCILIATION_INTERVAL_MEDIASTORE_MINUTES
            }
            val flexMinutes = if (isSaf) {
                RECONCILIATION_FLEX_SAF_MINUTES
            } else {
                RECONCILIATION_FLEX_MEDIASTORE_MINUTES
            }
            val policy = ExistingPeriodicWorkPolicy.UPDATE

            onReconciliationScheduledForTest?.let {
                it.invoke(context, isSaf, intervalMinutes, flexMinutes, policy)
                return
            }

            val request = buildReconciliationWorkRequest(isSaf = isSaf)
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME_RECONCILIATION,
                policy,
                request
            )
            RedactingLogger.i(
                "WorkScheduler",
                "Enqueued ${intervalMinutes}m (flex ${flexMinutes}m) periodic ReconciliationWorker (source=${if (isSaf) "SAF" else "MediaStore"})"
            )
        } catch (e: Exception) {
            RedactingLogger.e("WorkScheduler", "Failed to enqueue ReconciliationWorker", e)
        }
    }

    fun scheduleReconciliationWorkerAsync(
        context: Context,
        settingsRepository: SettingsRepository? = null,
        scope: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
    ) = scope.launch {
        scheduleReconciliationWorker(context, settingsRepository)
    }

    fun cancelReconciliationWorker(context: Context) {
        onReconciliationCancelledForTest?.let {
            it.invoke(context)
            return
        }
        try {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME_RECONCILIATION)
            RedactingLogger.i("WorkScheduler", "Cancelled periodic ReconciliationWorker")
        } catch (e: Exception) {
            RedactingLogger.e("WorkScheduler", "Failed to cancel ReconciliationWorker", e)
        }
    }

    internal fun buildExpeditedScanWorkRequest(): OneTimeWorkRequest {
        return OneTimeWorkRequestBuilder<ReconciliationWorker>()
            .setExpedited(androidx.work.OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
    }

    /**
     * Enqueues an expedited one-time scan (triggered from Dashboard manual refresh) so scanning
     * continues promptly even if the user navigates away before completion.
     */
    fun scheduleExpeditedScan(context: Context) {
        onExpeditedScanScheduledForTest?.let {
            it.invoke(context)
            return
        }
        try {
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME_EXPEDITED_SCAN,
                ExistingWorkPolicy.REPLACE,
                buildExpeditedScanWorkRequest()
            )
            RedactingLogger.i("WorkScheduler", "Enqueued expedited one-time ReconciliationWorker scan")
        } catch (e: Exception) {
            RedactingLogger.e("WorkScheduler", "Failed to enqueue expedited one-time scan", e)
        }
    }

    internal fun buildExistingBackfillWorkRequest(): OneTimeWorkRequest {
        return OneTimeWorkRequestBuilder<ReconciliationWorker>()
            .setInputData(workDataOf(KEY_BACKFILL_EXISTING to true))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
    }

    /**
     * Enqueues a dedicated one-time expedited backfill scan to restore skipped pre-setup
     * recordings and scan older files unbounded from epoch (`since = 0L`).
     */
    fun scheduleExistingBackfillScan(context: Context) {
        onExistingBackfillScheduledForTest?.let {
            it.invoke(context)
            return
        }
        try {
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME_EXISTING_BACKFILL,
                ExistingWorkPolicy.REPLACE,
                buildExistingBackfillWorkRequest()
            )
            RedactingLogger.i("WorkScheduler", "Enqueued existing-recordings backfill scan")
        } catch (e: Exception) {
            RedactingLogger.e("WorkScheduler", "Failed to enqueue existing-recordings backfill scan", e)
        }
    }

    fun cancelExistingBackfillScan(context: Context) {
        onExistingBackfillCancelledForTest?.let {
            it.invoke(context)
            return
        }
        try {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME_EXISTING_BACKFILL)
            RedactingLogger.i("WorkScheduler", "Cancelled existing-recordings backfill scan")
        } catch (e: Exception) {
            RedactingLogger.e("WorkScheduler", "Failed to cancel existing-recordings backfill scan", e)
        }
    }

    /**
     * Enqueues the main upload drain worker immediately (zero initialDelay, APPEND_OR_REPLACE by default).
     * Never puts [WORK_NAME_UPLOAD] into a delayed state; delayed per-item retries are scheduled
     * separately via [RetryScheduler.WORK_NAME_RETRY_WAKEUP].
     *
     * When the wifiOnly setting changes, callers pass [ExistingWorkPolicy.REPLACE]
     * to immediately apply the new network constraint.
     */
    internal fun buildUploadWorkRequest(
        wifiOnly: Boolean,
        isExpedited: Boolean = true
    ): OneTimeWorkRequest {
        val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(networkType)
            .setRequiresCharging(false)
            .build()

        val builder = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                UPLOAD_BACKOFF_INITIAL_SECONDS,
                TimeUnit.SECONDS
            )

        if (isExpedited) {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }

        return builder.build()
    }

    suspend fun scheduleUploadWork(
        context: Context,
        settingsRepository: SettingsRepository? = null,
        isExpedited: Boolean = true,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE
    ) {
        onUploadWorkScheduledForTest?.let {
            it.invoke(context, policy)
            return
        }
        try {
            val repo = settingsRepository ?: try {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    WorkerEntryPoint::class.java
                ).settingsRepository()
            } catch (e: Exception) {
                null
            }

            val settings = repo?.settings?.first()
            if (settings != null && !settings.backupEnabled) {
                RedactingLogger.d("WorkScheduler", "Skipping UploadWorker enqueue: backup is disabled")
                return
            }

            val effectiveWifiOnly = settings?.wifiOnly ?: false
            val request = buildUploadWorkRequest(
                wifiOnly = effectiveWifiOnly,
                isExpedited = isExpedited
            )

            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME_UPLOAD,
                policy,
                request
            )
            RedactingLogger.i(
                "WorkScheduler",
                "Enqueued UploadWorker immediately (wifiOnly=$effectiveWifiOnly, expedited=$isExpedited, policy=$policy)"
            )
        } catch (e: Exception) {
            RedactingLogger.e("WorkScheduler", "Failed to enqueue UploadWorker", e)
        }
    }

    /**
     * Non-suspending convenience for callers without an existing CoroutineScope.
     */
    fun scheduleUploadWorkAsync(
        context: Context,
        settingsRepository: SettingsRepository? = null,
        isExpedited: Boolean = true,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE,
        scope: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
    ) = scope.launch {
        scheduleUploadWork(context, settingsRepository, isExpedited, policy)
    }

    fun cancelUploadWork(context: Context) {
        try {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME_UPLOAD)
            RedactingLogger.i("WorkScheduler", "Cancelled UploadWorker")
        } catch (e: Exception) {
            RedactingLogger.e("WorkScheduler", "Failed to cancel UploadWorker", e)
        }
    }

    /**
     * Process-death / stale-worker safety check: resets stuck UPLOADING rows older than [maxAgeMinutes]
     * back to WAITING without burning retry slots.
     */
    suspend fun resetStuckUploads(
        uploadDao: UploadDao,
        maxAgeMinutes: Long = 15L,
        nowMillis: Long = System.currentTimeMillis()
    ): Int = withContext(Dispatchers.IO) {
        val cutoff = nowMillis - TimeUnit.MINUTES.toMillis(maxAgeMinutes)
        val resetCount = uploadDao.resetStuckUploads(cutoff)
        if (resetCount > 0) {
            RedactingLogger.w("WorkScheduler", "Reset $resetCount stuck UPLOADING rows (age>${maxAgeMinutes}m) to WAITING")
        }
        resetCount
    }
}
