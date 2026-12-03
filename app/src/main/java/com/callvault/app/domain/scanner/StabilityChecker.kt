package com.callvault.app.domain.scanner

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import com.callvault.app.util.TimingLogger
import com.callvault.app.worker.StabilityCheckWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StabilityChecker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val recordingDao: RecordingDao,
    private val uploadDao: UploadDao,
    private val settingsRepository: SettingsRepository,
    private val notificationHelper: NotificationHelper,
    private val googleAuthManager: GoogleAuthManager,
    private val driveRepository: DriveRepository,
    private val uploadProcessor: UploadProcessor,
    private val pipelineEventLogger: PipelineEventLogger
) {

    constructor(
        context: Context,
        recordingDao: RecordingDao,
        uploadDao: UploadDao,
        settingsRepository: SettingsRepository,
        notificationHelper: NotificationHelper,
        googleAuthManager: GoogleAuthManager,
        driveRepository: DriveRepository,
        uploadProcessor: UploadProcessor
    ) : this(
        context = context,
        recordingDao = recordingDao,
        uploadDao = uploadDao,
        settingsRepository = settingsRepository,
        notificationHelper = notificationHelper,
        googleAuthManager = googleAuthManager,
        driveRepository = driveRepository,
        uploadProcessor = uploadProcessor,
        pipelineEventLogger = NoOpPipelineEventLogger
    )

    @VisibleForTesting
    internal data class FileSample(
        val exists: Boolean,
        val sizeBytes: Long,
        val lastModifiedMillis: Long,
        val isPending: Boolean = false
    )

    internal enum class FastPathResult {
        READY,
        DUPLICATE_IGNORED,
        DELETED_IGNORED,
        FALLBACK_SCHEDULED,
        SKIPPED
    }

    internal enum class HistoricalVerifyOutcome {
        QUEUED,
        DUPLICATE_IGNORED,
        DEFERRED_LIVE_STABILIZATION,
        FAILED_INVALID,
        MISSING_IGNORED,
        SKIPPED
    }

    companion object {
        /** Bug-5: maximum number of non-growing stability check attempts (~5 min at 10s each). */
        const val MAX_STABILITY_ATTEMPTS = 30
        const val STALE_STABILIZING_TIMEOUT_MS = 15L * 60L * 1000L
        const val STILL_RECORDING_WINDOW_MS = 60L * 1000L
        const val MAX_ACTIVE_RECORDING_DURATION_MS = 4L * 60L * 60L * 1000L
        const val GROWING_POLL_INTERVAL_MS = 5_000L
        const val GROWING_WORKER_RECHECK_DELAY_SECONDS = 5L
        const val IS_PENDING_RECHECK_DELAY_SECONDS = 15L
        const val HISTORICAL_SETTLED_AGE_MS = STILL_RECORDING_WINDOW_MS
        const val MIN_VALID_AUDIO_BYTES = LocalAudioValidator.MIN_VALID_AUDIO_BYTES
        const val FAILURE_REASON_UNREADABLE = LocalAudioValidator.FAILURE_REASON_UNREADABLE
        const val FAILURE_REASON_INVALID_AUDIO = LocalAudioValidator.FAILURE_REASON_INVALID_AUDIO

        const val FAST_PATH_SAMPLE_INTERVAL_MS = 1_500L
        const val FAST_PATH_MAX_WAIT_MS = 15_000L
        const val MEDIASTORE_REQUIRED_SAMPLES = 2
        const val SAF_REQUIRED_SAMPLES = 3
        const val SLOW_PATH_DELAY_SECONDS = 10L
        private const val DELETED_CONSECUTIVE_MISSES = 2

        val STANDARD_DURATION_FORMATS = LocalAudioValidator.STANDARD_DURATION_FORMATS
    }

    @VisibleForTesting
    internal var maxGrowingInProcessPollsPerRun: Int = 12

    @VisibleForTesting
    internal var onStabilityCheckEnqueued: ((Long, Long) -> Unit)? = null

    @VisibleForTesting
    internal var onStabilityCheckEnqueuedWithPolicy: ((Long, Long, ExistingWorkPolicy) -> Unit)? = null

    @VisibleForTesting
    internal var onUploadWorkScheduled: (() -> Unit)? = null

    @VisibleForTesting
    internal var fileProbeOverride: ((String, SourceType) -> FileSample)? = null

    @VisibleForTesting
    internal var canOpenReadableOverride: ((String) -> Boolean)? = null

    @VisibleForTesting
    internal var durationExtractorOverride: ((String) -> Long)? = null

    @VisibleForTesting
    internal var fullOpenStreamCheckOverride: ((String) -> Boolean)? = null

    @VisibleForTesting
    internal var checksumOverride: ((String) -> String?)? = null

    @VisibleForTesting
    internal var delayProvider: suspend (Long) -> Unit = { ms -> delay(ms) }

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    private val inFlightStabilizations = java.util.Collections.synchronizedSet(mutableSetOf<Long>())

    /**
     * In-process fast-path stabilization loop executed inside the same worker run that detected
     * the recording.
     *
     * Launches parallel async pre-warming for the silent access token and cached Drive folder ID
     * right away so they complete while the file stabilizes, computes SHA-256 once in parallel
     * with pre-warming, and immediately hands off to [UploadProcessor] in the same coroutine.
     */
    internal suspend fun stabilizeFastPathOrFallback(
        recordingId: Long,
        isPending: Boolean = false,
        sourceType: SourceType = SourceType.MEDIASTORE
    ): FastPathResult = withContext(ioDispatcher) {
        if (!inFlightStabilizations.add(recordingId)) {
            return@withContext FastPathResult.SKIPPED
        }
        try {
            stabilizeFastPathOrFallbackInternal(
                recordingId = recordingId,
                isPending = isPending,
                sourceType = sourceType
            )
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                inFlightStabilizations.remove(recordingId)
            }
        }
    }

    private suspend fun stabilizeFastPathOrFallbackInternal(
        recordingId: Long,
        isPending: Boolean,
        sourceType: SourceType
    ): FastPathResult {
        var recording = recordingDao.getRecordingByIdDirect(recordingId)
            ?: return FastPathResult.SKIPPED
        if (recording.fileStatus != FileStatus.STABILIZING) {
            return FastPathResult.SKIPPED
        }

        if (isPending) {
            RedactingLogger.i("StabilityChecker", "Recording $recordingId is IS_PENDING=1; falling back to StabilityCheckWorker")
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.STABILITY,
                    result = PipelineResult.RETRY_SCHEDULED,
                    reasonCode = PipelineReasonCode.FILE_STILL_GROWING,
                    recordingId = recordingId,
                    details = "phase=fast_path reason=is_pending"
                )
            }
            enqueueStabilityCheck(recordingId, delaySeconds = SLOW_PATH_DELAY_SECONDS)
            return FastPathResult.FALLBACK_SCHEDULED
        }

        if (fileProbeOverride == null && !hasUsableResolverOrLocalFile(recording.localFileReference)) {
            enqueueStabilityCheck(recordingId, delaySeconds = SLOW_PATH_DELAY_SECONDS)
            return FastPathResult.FALLBACK_SCHEDULED
        }

        val requiredIdentical = if (sourceType == SourceType.SAF) {
            SAF_REQUIRED_SAMPLES
        } else {
            MEDIASTORE_REQUIRED_SAMPLES
        }

        return coroutineScope {
            val (tokenDeferred, folderDeferred) = launchPrewarmTasks()

            // Fast-skip 3s-4.5s sleep for already-settled historical recordings (>60s old on disk)
            // so backlogged/missed small files upload immediately without artificial per-file sleeps.
            val checkNow = currentTimeMillisProvider()
            val baselineMod = maxOf(recording.fileModifiedAt ?: 0L, recording.detectedTimestamp)
            if (baselineMod > 0L && (checkNow - baselineMod) >= HISTORICAL_SETTLED_AGE_MS) {
                val immediateSample = probeFile(recording.localFileReference, sourceType)
                val probeEffectiveMod = if (immediateSample.lastModifiedMillis > 0L) {
                    immediateSample.lastModifiedMillis
                } else {
                    baselineMod
                }
                if (immediateSample.exists &&
                    !immediateSample.isPending &&
                    immediateSample.sizeBytes > 0L &&
                    (checkNow - probeEffectiveMod) >= HISTORICAL_SETTLED_AGE_MS
                ) {
                    persistLatestSampleIfChanged(
                        recording,
                        immediateSample.sizeBytes,
                        immediateSample.lastModifiedMillis
                    )?.let { recording = it }

                    val checksum = verifyAndComputeSinglePassChecksum(recording)
                    if (checksum != null) {
                        val result = finalizeReadyAndHandOff(
                            recording = recording,
                            checksum = checksum,
                            prewarmedToken = tokenDeferred,
                            prewarmedFolderId = folderDeferred
                        )
                        return@coroutineScope result
                    }
                }
            }

            var elapsedMs = 0L
            var previousSample: FileSample? = null
            var consecutiveIdentical = 0
            var consecutiveMissing = 0
            var lastKnownSize = recording.fileSize
            var lastKnownModified = recording.fileModifiedAt ?: recording.detectedTimestamp

            while (elapsedMs < FAST_PATH_MAX_WAIT_MS) {
                delayProvider(FAST_PATH_SAMPLE_INTERVAL_MS)
                elapsedMs += FAST_PATH_SAMPLE_INTERVAL_MS

                val sample = probeFile(recording.localFileReference, sourceType)

                if (!sample.exists) {
                    consecutiveMissing++
                    consecutiveIdentical = 0
                    previousSample = null
                    if (consecutiveMissing >= DELETED_CONSECUTIVE_MISSES) {
                        tokenDeferred.cancel()
                        folderDeferred.cancel()
                        RedactingLogger.w("StabilityChecker", "Recording $recordingId missing during fast path; marking IGNORED")
                        recordingDao.updateFileStatus(recordingId, FileStatus.IGNORED)
                        runCatching {
                            pipelineEventLogger.log(
                                stage = PipelineStage.STABILITY,
                                result = PipelineResult.FAILED,
                                reasonCode = PipelineReasonCode.STABILITY_GAVE_UP,
                                recordingId = recordingId,
                                details = "reason=missing_during_fast_path"
                            )
                        }
                        return@coroutineScope FastPathResult.DELETED_IGNORED
                    }
                    continue
                }

                consecutiveMissing = 0

                if (sample.isPending) {
                    tokenDeferred.cancel()
                    folderDeferred.cancel()
                    RedactingLogger.i("StabilityChecker", "Recording $recordingId is IS_PENDING=1 during fast path; falling back to StabilityCheckWorker")
                    persistLatestSampleIfChanged(recording, lastKnownSize, lastKnownModified)
                    runCatching {
                        pipelineEventLogger.log(
                            stage = PipelineStage.STABILITY,
                            result = PipelineResult.RETRY_SCHEDULED,
                            reasonCode = PipelineReasonCode.FILE_STILL_GROWING,
                            recordingId = recordingId,
                            details = "phase=fast_path reason=is_pending_probe"
                        )
                    }
                    enqueueStabilityCheck(recordingId, delaySeconds = SLOW_PATH_DELAY_SECONDS)
                    return@coroutineScope FastPathResult.FALLBACK_SCHEDULED
                }

                if (sample.sizeBytes > 0L) {
                    lastKnownSize = sample.sizeBytes
                }
                if (sample.lastModifiedMillis > 0L) {
                    lastKnownModified = sample.lastModifiedMillis
                }

                val matchesPrevious = sample.sizeBytes > 0L &&
                    previousSample != null &&
                    previousSample.exists &&
                    !previousSample.isPending &&
                    sample.sizeBytes == previousSample.sizeBytes &&
                    sample.lastModifiedMillis == previousSample.lastModifiedMillis

                consecutiveIdentical = if (matchesPrevious) consecutiveIdentical + 1 else 1
                previousSample = sample

                if (consecutiveIdentical >= requiredIdentical) {
                    persistLatestSampleIfChanged(recording, lastKnownSize, lastKnownModified)?.let { recording = it }

                    val checksum = verifyAndComputeSinglePassChecksum(recording)
                    if (checksum != null) {
                        val result = finalizeReadyAndHandOff(
                            recording = recording,
                            checksum = checksum,
                            prewarmedToken = tokenDeferred,
                            prewarmedFolderId = folderDeferred
                        )
                        return@coroutineScope result
                    }
                }
            }

            // Fast-path window (15s) elapsed while still changing or incomplete; fall back to WorkManager
            tokenDeferred.cancel()
            folderDeferred.cancel()
            persistLatestSampleIfChanged(recording, lastKnownSize, lastKnownModified)
            RedactingLogger.i("StabilityChecker", "Fast path did not settle within 15s for recording $recordingId; falling back to StabilityCheckWorker")
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.STABILITY,
                    result = PipelineResult.RETRY_SCHEDULED,
                    reasonCode = PipelineReasonCode.FILE_STILL_GROWING,
                    recordingId = recordingId,
                    details = "phase=fast_path reason=still_changing_15s bytes=$lastKnownSize"
                )
            }
            enqueueStabilityCheck(recordingId, delaySeconds = SLOW_PATH_DELAY_SECONDS)
            FastPathResult.FALLBACK_SCHEDULED
        }
    }

    /**
     * Enqueues a WorkManager initial delay for the slow-path stability check.
     * Uses WorkManager initialDelay instead of blocking threads or sleeping.
     */
    fun enqueueStabilityCheck(
        recordingId: Long,
        delaySeconds: Long = SLOW_PATH_DELAY_SECONDS,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
    ) {
        onStabilityCheckEnqueuedWithPolicy?.invoke(recordingId, delaySeconds, policy)
        onStabilityCheckEnqueued?.let {
            it.invoke(recordingId, delaySeconds)
            return
        }

        val workRequest = buildStabilityWorkRequest(recordingId, delaySeconds)

        WorkManager.getInstance(context).enqueueUniqueWork(
            "stability_check_$recordingId",
            policy,
            workRequest
        )
        RedactingLogger.i("StabilityChecker", "Enqueued stability check for recording $recordingId (delay=${delaySeconds}s, policy=${policy.name})")
    }

    internal fun buildStabilityWorkRequest(
        recordingId: Long,
        delaySeconds: Long = SLOW_PATH_DELAY_SECONDS
    ) = OneTimeWorkRequestBuilder<StabilityCheckWorker>()
        .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
        .setBackoffCriteria(
            androidx.work.BackoffPolicy.LINEAR,
            SLOW_PATH_DELAY_SECONDS, TimeUnit.SECONDS
        )
        .setInputData(
            workDataOf(
                "recording_id" to recordingId,
                "attempt" to 1
            )
        )
        .build()

    /**
     * Returns true when [recording] had size or lastModified activity within the last
     * [STILL_RECORDING_WINDOW_MS] (60s) and has not exceeded the 4-hour maximum active call cap.
     */
    internal fun isStillBeingRecorded(
        recording: RecordingEntity,
        sample: FileSample?,
        now: Long = currentTimeMillisProvider()
    ): Boolean {
        val detectedOrigin = recording.detectedAt ?: recording.detectedTimestamp
        if ((now - detectedOrigin) >= MAX_ACTIVE_RECORDING_DURATION_MS) {
            return false
        }

        if (sample != null && sample.exists && sample.isPending) {
            return true
        }

        val changedThisSample = sample != null &&
            sample.exists &&
            sample.sizeBytes > 0L &&
            (
                sample.sizeBytes != recording.fileSize ||
                    (
                        sample.lastModifiedMillis > 0L &&
                            recording.fileModifiedAt != null &&
                            recording.fileModifiedAt > 0L &&
                            sample.lastModifiedMillis != recording.fileModifiedAt
                        )
                )
        if (changedThisSample) {
            return true
        }

        if (sample != null && (!sample.exists || (sample.sizeBytes <= 0L && !sample.isPending))) {
            return false
        }

        val recentChangeAnchor = recording.lastChangedAt
        if (recentChangeAnchor != null && (now - recentChangeAnchor) in 0L..STILL_RECORDING_WINDOW_MS) {
            return true
        }

        val modTs = sample?.lastModifiedMillis?.takeIf { it > 0L } ?: recording.fileModifiedAt
        val baselineTs = recording.detectedAt ?: recording.detectedTimestamp
        return modTs != null &&
            modTs > baselineTs &&
            (now - modTs) in 0L..STILL_RECORDING_WINDOW_MS
    }

    /**
     * Sweeps any recordings stuck in DETECTED or STABILIZING.
     * Recordings actively changing within the last 60s are protected for up to 4 hours;
     * the 15-minute stuck timeout counts only time unchanged or unreadable.
     */
    suspend fun sweepStuckStabilizingRecordings(): Int = withContext(ioDispatcher) {
        val candidates = recordingDao.getStuckOrStabilizingRecordings()
        var resolvedCount = 0
        for (recording in candidates) {
            val now = currentTimeMillisProvider()
            val totalAge = now - (recording.detectedAt ?: recording.detectedTimestamp)
            if (totalAge >= MAX_ACTIVE_RECORDING_DURATION_MS) {
                resolveStuckRecording(recording, forceResolve = true)
                resolvedCount++
                continue
            }

            val sample = probeFile(recording.localFileReference, recording.sourceType)
            if (isStillBeingRecorded(recording, sample, now)) {
                persistGrowingSampleIfChanged(recording, sample, now)
                continue
            }

            if (isUnchangedBeyondTimeout(recording, now)) {
                resolveStuckRecording(recording, preSample = sample, forceResolve = false)
                resolvedCount++
            }
        }
        resolvedCount
    }

    private fun isUnchangedBeyondTimeout(
        recording: RecordingEntity,
        now: Long = currentTimeMillisProvider()
    ): Boolean {
        val unchangedSince = recording.lastChangedAt
            ?: recording.detectedAt
            ?: recording.detectedTimestamp
        return (now - unchangedSince) >= STALE_STABILIZING_TIMEOUT_MS
    }

    private suspend fun persistGrowingSampleIfChanged(
        recording: RecordingEntity,
        sample: FileSample,
        now: Long
    ): RecordingEntity {
        val sizeChanged = sample.sizeBytes > 0L && sample.sizeBytes != recording.fileSize
        val modChanged = sample.lastModifiedMillis > 0L && sample.lastModifiedMillis != recording.fileModifiedAt
        val shouldRefreshChangeAnchor = sizeChanged || modChanged || recording.lastChangedAt == null
        val updated = recording.copy(
            fileSize = if (sample.sizeBytes > 0L) sample.sizeBytes else recording.fileSize,
            detectedTimestamp = if (sample.lastModifiedMillis > 0L) sample.lastModifiedMillis else recording.detectedTimestamp,
            fileModifiedAt = if (sample.lastModifiedMillis > 0L) sample.lastModifiedMillis else recording.fileModifiedAt,
            lastChangedAt = if (shouldRefreshChangeAnchor) now else recording.lastChangedAt,
            unchangedAttemptCount = 0
        )
        recordingDao.update(updated)
        return updated
    }

    private suspend fun isOlderThanSetupPolicy(recording: RecordingEntity): Boolean {
        val settings = settingsRepository.settings.first()
        return !settings.backupExistingRecordings &&
            settings.backupFirstEnabledTimestamp > 0L &&
            recording.detectedTimestamp < settings.backupFirstEnabledTimestamp
    }

    private suspend fun resolveStuckRecording(
        recording: RecordingEntity,
        preSample: FileSample? = null,
        forceResolve: Boolean = false
    ) {
        val now = currentTimeMillisProvider()
        val sample = preSample ?: probeFile(recording.localFileReference, recording.sourceType)
        if (!forceResolve && isStillBeingRecorded(recording, sample, now)) {
            persistGrowingSampleIfChanged(recording, sample, now)
            return
        }

        if (isOlderThanSetupPolicy(recording)) {
            RedactingLogger.w(
                "StabilityChecker",
                "Recording ${recording.recordingId} older than backup setup; marking IGNORED"
            )
            recordingDao.updateFileStatus(recording.recordingId, FileStatus.IGNORED)
            uploadDao.deleteByRecordingId(recording.recordingId)
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.DISCOVERY,
                    result = PipelineResult.IGNORED,
                    reasonCode = PipelineReasonCode.FILE_IGNORED_OLD,
                    recordingId = recording.recordingId,
                    details = "reason=older_than_setup_sweep"
                )
            }
            return
        }

        // Before declaring a stuck/timed-out recording FAILED, check whether it has now settled
        // on disk with valid audio metadata/stream and can be promoted directly to READY/uploaded.
        var latestRecording = recording
        if (sample.exists && !sample.isPending && sample.sizeBytes > 0L) {
            persistLatestSampleIfChanged(
                recording = recording,
                latestSize = sample.sizeBytes,
                latestModified = sample.lastModifiedMillis
            )?.let { latestRecording = it }
            val recovered = attemptFinalizeStableRecording(latestRecording)
            if (recovered == true) {
                RedactingLogger.i(
                    "StabilityChecker",
                    "Recovered stuck recording ${recording.recordingId} as READY/queued instead of failing"
                )
                return
            }
        }

        val reason = diagnoseStabilizationFailureReason(latestRecording, sample)
        markStabilizationFailed(
            recordingId = recording.recordingId,
            reason = reason,
            notifyOnFailure = true,
            now = now
        )
        RedactingLogger.w(
            "StabilityChecker",
            "Moved stuck recording ${recording.recordingId} to FAILED: $reason"
        )
    }

    private suspend fun markStabilizationFailed(
        recordingId: Long,
        reason: String,
        notifyOnFailure: Boolean,
        now: Long = currentTimeMillisProvider()
    ) {
        recordingDao.updateFileStatus(recordingId, FileStatus.READY)
        val existingUpload = uploadDao.getUploadByRecordingId(recordingId)
        if (existingUpload == null) {
            uploadDao.insertIgnore(
                UploadEntity(
                    uploadId = UUID.randomUUID().toString(),
                    recordingId = recordingId,
                    uploadStatus = UploadStatus.FAILED,
                    lastFailureAt = now,
                    errorMessage = reason
                )
            )
        } else {
            uploadDao.markFailedWithFailureTimestamp(existingUpload.uploadId, reason, now)
        }
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.STABILITY,
                result = PipelineResult.FAILED,
                reasonCode = PipelineReasonCode.STABILITY_GAVE_UP,
                recordingId = recordingId,
                details = reason
            )
        }
        if (notifyOnFailure) {
            notificationHelper.showUploadFailed(reason)
        }
    }

    private fun diagnoseStabilizationFailureReason(
        recording: RecordingEntity,
        sample: FileSample
    ): String = LocalAudioValidator.diagnoseFailureReason(
        fileFormat = recording.fileFormat,
        exists = sample.exists,
        sizeBytes = sample.sizeBytes,
        canOpen = { canOpenForReading(recording.localFileReference) },
        extractDuration = { extractDurationMs(recording.localFileReference) },
        hasValidTrack = {
            LocalAudioValidator.hasValidAudioTrackWithExtractor(context, recording.localFileReference)
        }
    )

    /**
     * Executes slow-path verification of audio completeness and duplicate validation,
     * pre-warming token/folder in parallel with SHA-256 and handing off immediately to [UploadProcessor].
     *
     * Recordings actively changing within the last 60s are polled ~every 5s in-process and do not
     * consume attempts or trip the 15-minute stuck timeout (up to 4 hours total active duration).
     */
    suspend fun verifyAndAdvance(
        recordingId: Long,
        attempt: Int = 1,
        isStoppedCheck: () -> Boolean = { false }
    ): Boolean = withContext(ioDispatcher) {
        var recording = recordingDao.getRecordingByIdDirect(recordingId) ?: return@withContext true
        if (recording.fileStatus != FileStatus.STABILIZING && recording.fileStatus != FileStatus.DETECTED) {
            return@withContext true
        }

        var now = currentTimeMillisProvider()
        val detectedOrigin = recording.detectedAt ?: recording.detectedTimestamp
        if ((now - detectedOrigin) >= MAX_ACTIVE_RECORDING_DURATION_MS) {
            resolveStuckRecording(recording, forceResolve = true)
            return@withContext true
        }

        var sample = probeFile(recording.localFileReference, recording.sourceType)
        var activelyGrowing = isStillBeingRecorded(recording, sample, now)

        if (activelyGrowing) {
            recording = persistGrowingSampleIfChanged(recording, sample, now)
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.STABILITY,
                    result = PipelineResult.RETRY_SCHEDULED,
                    reasonCode = PipelineReasonCode.FILE_STILL_GROWING,
                    recordingId = recordingId,
                    details = "phase=in_process_5s bytes=${recording.fileSize}"
                )
            }

            var pollCount = 0
            while (!isStoppedCheck() && pollCount < maxGrowingInProcessPollsPerRun) {
                delayProvider(GROWING_POLL_INTERVAL_MS)
                pollCount++
                now = currentTimeMillisProvider()
                sample = probeFile(recording.localFileReference, recording.sourceType)

                val changedDuringPoll = sample.exists &&
                    sample.sizeBytes > 0L &&
                    (
                        sample.sizeBytes != recording.fileSize ||
                            (
                                sample.lastModifiedMillis > 0L &&
                                    recording.fileModifiedAt != null &&
                                    recording.fileModifiedAt > 0L &&
                                    sample.lastModifiedMillis != recording.fileModifiedAt
                                )
                        )

                if (changedDuringPoll) {
                    recording = persistGrowingSampleIfChanged(recording, sample, now)
                    continue
                }

                if (!sample.exists || sample.sizeBytes <= 0L || sample.isPending) {
                    break
                }

                // File remained unchanged across the 5s interval -> check readability/duration/checksum
                val settled = attemptFinalizeStableRecording(recording)
                if (settled != null) {
                    return@withContext settled
                }

                if (!isStillBeingRecorded(recording, sample, now)) {
                    break
                }
            }

            now = currentTimeMillisProvider()
            activelyGrowing = isStillBeingRecorded(recording, sample, now)
            if (activelyGrowing) {
                if (sample.isPending) {
                    recording = persistGrowingSampleIfChanged(recording, sample, now)
                }
                val recheckDelaySeconds = if (sample.isPending) {
                    IS_PENDING_RECHECK_DELAY_SECONDS
                } else {
                    GROWING_WORKER_RECHECK_DELAY_SECONDS
                }
                // Use APPEND_OR_REPLACE so an active StabilityCheckWorker never cancels itself mid-flight.
                enqueueStabilityCheck(
                    recordingId = recordingId,
                    delaySeconds = recheckDelaySeconds,
                    policy = ExistingWorkPolicy.APPEND_OR_REPLACE
                )
                return@withContext true
            }
        }

        val currentSize = if (sample.exists) sample.sizeBytes else -1L
        val effectiveUnchangedAttempts = if (recording.unchangedAttemptCount > 0) {
            recording.unchangedAttemptCount + 1
        } else {
            attempt
        }

        if (effectiveUnchangedAttempts > MAX_STABILITY_ATTEMPTS || isUnchangedBeyondTimeout(recording, now)) {
            resolveStuckRecording(recording, preSample = sample)
            return@withContext true
        }

        if (!sample.exists || currentSize <= 0L) {
            if (effectiveUnchangedAttempts >= MAX_STABILITY_ATTEMPTS) {
                resolveStuckRecording(recording, sample)
                return@withContext true
            }
            recordingDao.update(recording.copy(unchangedAttemptCount = effectiveUnchangedAttempts))
            RedactingLogger.w("StabilityChecker", "Recording file size <= 0 on unchanged attempt $effectiveUnchangedAttempts; will retry")
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.STABILITY,
                    result = PipelineResult.RETRY_SCHEDULED,
                    reasonCode = PipelineReasonCode.FILE_STILL_GROWING,
                    recordingId = recordingId,
                    details = "attempt=$effectiveUnchangedAttempts reason=empty_or_missing"
                )
            }
            return@withContext false
        }

        if (sample.isPending) {
            if (effectiveUnchangedAttempts >= MAX_STABILITY_ATTEMPTS) {
                resolveStuckRecording(recording, sample)
                return@withContext true
            }
            recordingDao.update(recording.copy(unchangedAttemptCount = effectiveUnchangedAttempts))
            RedactingLogger.i("StabilityChecker", "Recording $recordingId still IS_PENDING=1 on attempt $effectiveUnchangedAttempts; will retry")
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.STABILITY,
                    result = PipelineResult.RETRY_SCHEDULED,
                    reasonCode = PipelineReasonCode.FILE_STILL_GROWING,
                    recordingId = recordingId,
                    details = "attempt=$effectiveUnchangedAttempts reason=is_pending"
                )
            }
            return@withContext false
        }

        val finalized = attemptFinalizeStableRecording(recording)
        if (finalized != null) {
            return@withContext finalized
        }

        if (effectiveUnchangedAttempts >= MAX_STABILITY_ATTEMPTS) {
            resolveStuckRecording(recording, sample)
            return@withContext true
        }
        recordingDao.update(recording.copy(unchangedAttemptCount = effectiveUnchangedAttempts))
        false
    }

    private suspend fun attemptFinalizeStableRecording(recording: RecordingEntity): Boolean? {
        val headerStatus = LocalAudioValidator.inspectHeader(
            context = context,
            recording = recording,
            canOpen = ::canOpenForReading,
            extractDuration = ::extractDurationMs
        )
        if (headerStatus == LocalAudioValidator.HeaderStatus.Unreadable ||
            headerStatus == LocalAudioValidator.HeaderStatus.InvalidStandardDuration
        ) {
            return null
        }

        return coroutineScope {
            val (tokenDeferred, folderDeferred) = launchPrewarmTasks()
            val checksum = (
                LocalAudioValidator.resolveChecksumForHeader(
                    context = context,
                    recording = recording,
                    headerStatus = headerStatus,
                    fullOpenStreamCheck = fullOpenStreamCheckOverride,
                    computeSha256 = ::computeChecksum,
                    computeFullReadSha256 = ::computeChecksumWithFullReadVerification
                ) as? LocalAudioValidator.ValidationResult.Valid
                )?.checksum

            if (checksum == null) {
                tokenDeferred.cancel()
                folderDeferred.cancel()
                return@coroutineScope null
            }

            finalizeReadyAndHandOff(
                recording = recording,
                checksum = checksum,
                prewarmedToken = tokenDeferred,
                prewarmedFolderId = folderDeferred
            )
            true
        }
    }

    private fun kotlinx.coroutines.CoroutineScope.launchPrewarmTasks():
        Pair<Deferred<SilentTokenResult>, Deferred<Result<String>>> {
        val tokenDeferred = async(ioDispatcher) {
            try {
                val settings = settingsRepository.settings.first()
                if (!settings.backupEnabled || !uploadProcessor.isNetworkSatisfied(settings.wifiOnly)) {
                    SilentTokenResult.NetworkError("Pre-warm skipped due to backup/network constraints")
                } else {
                    googleAuthManager.getSilentAccessToken(context)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SilentTokenResult.NetworkError(e.localizedMessage ?: "Pre-warm token error", e)
            }
        }

        val folderDeferred = async(ioDispatcher) {
            try {
                val settings = settingsRepository.settings.first()
                val cachedFolderId = settings.driveFolderId
                if (!cachedFolderId.isNullOrBlank()) {
                    Result.success(cachedFolderId)
                } else if (!settings.backupEnabled || !uploadProcessor.isNetworkSatisfied(settings.wifiOnly)) {
                    Result.failure(DriveError.NetworkError(IOException("Pre-warm skipped due to backup/network constraints")))
                } else {
                    when (val tokenRes = tokenDeferred.await()) {
                        is SilentTokenResult.Token -> driveRepository.getOrResolveBackupFolder(tokenRes.token)
                        is SilentTokenResult.NeedsConsent -> Result.failure(DriveError.AuthExpired(tokenRes.message))
                        is SilentTokenResult.NetworkError -> Result.failure(
                            DriveError.NetworkError(tokenRes.cause ?: IOException(tokenRes.message))
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        return tokenDeferred to folderDeferred
    }

    /**
     * Verifies and queues an existing recording during historical backfill without sleeping 3s-4.5s
     * when the file is already settled on disk (> [STILL_RECORDING_WINDOW_MS] since last modification).
     * Files still pending or modified within the last 60s are delegated to live [stabilizeFastPathOrFallback].
     */
    internal suspend fun verifyAndEnqueueHistoricalRecording(
        recordingId: Long,
        isPending: Boolean = false,
        notifyIndividually: Boolean = false
    ): HistoricalVerifyOutcome = withContext(ioDispatcher) {
        var recording = recordingDao.getRecordingByIdDirect(recordingId)
            ?: return@withContext HistoricalVerifyOutcome.MISSING_IGNORED
        if (recording.fileStatus != FileStatus.STABILIZING && recording.fileStatus != FileStatus.DETECTED) {
            return@withContext HistoricalVerifyOutcome.SKIPPED
        }

        if (isPending) {
            stabilizeFastPathOrFallback(
                recordingId = recordingId,
                isPending = true,
                sourceType = recording.sourceType
            )
            return@withContext HistoricalVerifyOutcome.DEFERRED_LIVE_STABILIZATION
        }

        if (fileProbeOverride == null && !hasUsableResolverOrLocalFile(recording.localFileReference)) {
            stabilizeFastPathOrFallback(
                recordingId = recordingId,
                isPending = false,
                sourceType = recording.sourceType
            )
            return@withContext HistoricalVerifyOutcome.DEFERRED_LIVE_STABILIZATION
        }

        val sample = probeFile(recording.localFileReference, recording.sourceType)
        if (!sample.exists) {
            recordingDao.updateFileStatus(recordingId, FileStatus.IGNORED)
            return@withContext HistoricalVerifyOutcome.MISSING_IGNORED
        }

        val now = currentTimeMillisProvider()
        val effectiveLastModified = sample.lastModifiedMillis
            .takeIf { it > 0L }
            ?: recording.fileModifiedAt
            ?: recording.detectedTimestamp
        val recentlyModified = effectiveLastModified > 0L &&
            (now - effectiveLastModified) in 0L..STILL_RECORDING_WINDOW_MS

        if (sample.isPending || sample.sizeBytes <= 0L || recentlyModified) {
            persistLatestSampleIfChanged(
                recording = recording,
                latestSize = sample.sizeBytes,
                latestModified = sample.lastModifiedMillis
            )
            stabilizeFastPathOrFallback(
                recordingId = recordingId,
                isPending = sample.isPending,
                sourceType = recording.sourceType
            )
            return@withContext HistoricalVerifyOutcome.DEFERRED_LIVE_STABILIZATION
        }

        persistLatestSampleIfChanged(
            recording = recording,
            latestSize = sample.sizeBytes,
            latestModified = sample.lastModifiedMillis
        )?.let { recording = it }

        val validation = LocalAudioValidator.validateAndComputeChecksum(
            context = context,
            recording = recording,
            canOpen = ::canOpenForReading,
            extractDuration = ::extractDurationMs,
            fullOpenStreamCheck = fullOpenStreamCheckOverride,
            computeSha256 = ::computeChecksum,
            computeFullReadSha256 = ::computeChecksumWithFullReadVerification
        )
        return@withContext when (validation) {
            is LocalAudioValidator.ValidationResult.Invalid -> {
                markStabilizationFailed(
                    recordingId = recordingId,
                    reason = validation.reason,
                    notifyOnFailure = notifyIndividually,
                    now = now
                )
                HistoricalVerifyOutcome.FAILED_INVALID
            }
            is LocalAudioValidator.ValidationResult.Valid -> {
                val resolvedSize = validation.actualSizeBytes?.takeIf { it > 0L } ?: recording.fileSize
                if (resolvedSize != recording.fileSize) {
                    val updated = recording.copy(fileSize = resolvedSize)
                    recordingDao.update(updated)
                    recording = updated
                }
                val queued = queueVerifiedRecording(
                    recording = recording,
                    checksum = validation.checksum,
                    queueSource = "existing_backfill",
                    notifyNewRecording = notifyIndividually
                )
                if (queued == null) {
                    HistoricalVerifyOutcome.DUPLICATE_IGNORED
                } else {
                    HistoricalVerifyOutcome.QUEUED
                }
            }
        }
    }

    internal suspend fun notifyBatchNewRecordingsIfEnabled(count: Int) {
        if (count <= 0) return
        val settings = settingsRepository.settings.first()
        if (settings.notifyNewRecordings) {
            notificationHelper.showNewRecordingDetected(count)
        }
    }

    /**
     * Marks [recording] as READY (or IGNORED if duplicate checksum) and ensures a WAITING
     * [UploadEntity] row exists, returning null when the recording is skipped as a duplicate.
     */
    private suspend fun queueVerifiedRecording(
        recording: RecordingEntity,
        checksum: String,
        queueSource: String,
        notifyNewRecording: Boolean
    ): UploadEntity? {
        val recordingId = recording.recordingId
        val completedCount = uploadDao.countCompletedUploadsWithChecksum(checksum)
        if (completedCount > 0) {
            RedactingLogger.i("StabilityChecker", "Duplicate completed upload found with matching SHA-256 checksum")
            recordingDao.updateStatusAndChecksum(recordingId, FileStatus.IGNORED, checksum)
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.STABILITY,
                    result = PipelineResult.IGNORED,
                    reasonCode = PipelineReasonCode.STABILITY_OK,
                    recordingId = recordingId,
                    details = "reason=duplicate_checksum"
                )
            }
            return null
        }

        val readyAt = currentTimeMillisProvider()
        recordingDao.updateStatusChecksumAndReadyAt(recordingId, FileStatus.READY, checksum, readyAt)
        TimingLogger.logStep(
            recordingId = recordingId,
            step = "READY",
            fileModifiedAt = recording.fileModifiedAt,
            eventAt = readyAt
        )
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.STABILITY,
                result = PipelineResult.OK,
                reasonCode = PipelineReasonCode.STABILITY_OK,
                recordingId = recordingId,
                details = "bytes=${recording.fileSize}"
            )
        }

        val upload = UploadEntity(
            uploadId = UUID.randomUUID().toString(),
            recordingId = recordingId,
            uploadStatus = UploadStatus.WAITING
        )
        uploadDao.insertIgnore(upload)
        val persistedUpload = uploadDao.getUploadByRecordingId(recordingId) ?: upload
        RedactingLogger.i("StabilityChecker", "Recording confirmed READY; queued for upload ($queueSource)")

        if (notifyNewRecording) {
            val settings = settingsRepository.settings.first()
            if (settings.notifyNewRecordings) {
                notificationHelper.showNewRecordingDetected(1)
            }
        }

        val uploadEnqueuedAt = currentTimeMillisProvider()
        uploadDao.markUploadEnqueuedIfNull(recordingId, uploadEnqueuedAt)
        TimingLogger.logStep(
            recordingId = recordingId,
            step = "UPLOAD_ENQUEUED",
            fileModifiedAt = recording.fileModifiedAt,
            eventAt = uploadEnqueuedAt
        )
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.QUEUE,
                result = PipelineResult.OK,
                reasonCode = PipelineReasonCode.UPLOAD_QUEUED,
                recordingId = recordingId,
                details = "source=$queueSource"
            )
        }
        return persistedUpload
    }

    /**
     * Marks [recording] as READY (or IGNORED if duplicate checksum), creates the WAITING [UploadEntity],
     * and hands off immediately to [UploadProcessor] in the SAME coroutine when settings/network allow.
     * Enqueues expedited [com.callvault.app.worker.UploadWorker] (zero delay) as safety net for any
     * deferred/retried or remaining queued items.
     */
    private suspend fun finalizeReadyAndHandOff(
        recording: RecordingEntity,
        checksum: String,
        prewarmedToken: Deferred<SilentTokenResult>,
        prewarmedFolderId: Deferred<Result<String>>
    ): FastPathResult {
        val persistedUpload = queueVerifiedRecording(
            recording = recording,
            checksum = checksum,
            queueSource = "stability_handoff",
            notifyNewRecording = true
        ) ?: run {
            prewarmedToken.cancel()
            prewarmedFolderId.cancel()
            return FastPathResult.DUPLICATE_IGNORED
        }

        val settings = settingsRepository.settings.first()

        val shouldScheduleSafetyNet: Boolean = if (
            settings.backupEnabled && uploadProcessor.isNetworkSatisfied(settings.wifiOnly)
        ) {
            val outcome = uploadProcessor.processUpload(
                uploadId = persistedUpload.uploadId,
                prewarmedToken = prewarmedToken,
                prewarmedFolderId = prewarmedFolderId,
                notifyOnComplete = true,
                notifyOnFailure = true,
                enforceBackupAndNetworkSettings = true
            )
            when (outcome) {
                is UploadProcessor.UploadItemResult.Completed -> {
                    uploadDao.getDuePendingUploadsCount(currentTimeMillisProvider()) > 0
                }
                is UploadProcessor.UploadItemResult.AuthOrQuotaBlocked -> false
                is UploadProcessor.UploadItemResult.Failed -> {
                    uploadDao.getDuePendingUploadsCount(currentTimeMillisProvider()) > 0
                }
                is UploadProcessor.UploadItemResult.RetryScheduled -> {
                    scheduleRetryWakeup()
                    uploadDao.getDuePendingUploadsCount(currentTimeMillisProvider()) > 0
                }
                is UploadProcessor.UploadItemResult.DeferredToQueue -> {
                    if (outcome.isAlreadyInProgress) {
                        uploadDao.getDuePendingUploadsCount(currentTimeMillisProvider()) > 0
                    } else {
                        outcome.shouldRetryWorker
                    }
                }
            }
        } else {
            prewarmedToken.cancel()
            prewarmedFolderId.cancel()
            settings.backupEnabled
        }

        if (shouldScheduleSafetyNet) {
            scheduleExpeditedSafetyNetWorker()
        }

        return FastPathResult.READY
    }

    private suspend fun scheduleRetryWakeup() {
        com.callvault.app.worker.RetryScheduler.scheduleNextWakeup(
            context = context,
            uploadDao = uploadDao,
            settingsRepository = settingsRepository,
            nowMillis = currentTimeMillisProvider(),
            pipelineEventLogger = pipelineEventLogger
        )
    }

    private suspend fun scheduleExpeditedSafetyNetWorker() {
        onUploadWorkScheduled?.let {
            it.invoke()
            return
        }
        com.callvault.app.worker.WorkScheduler.scheduleUploadWork(
            context = context,
            settingsRepository = settingsRepository,
            isExpedited = true
        )
    }

    /**
     * Verifies audio readability and returns SHA-256 checksum in a single pass where possible.
     * Reuses an existing [RecordingEntity.checksum] so SHA-256 is computed at most once.
     */
    private fun verifyAndComputeSinglePassChecksum(recording: RecordingEntity): String? {
        val result = LocalAudioValidator.validateAndComputeChecksum(
            context = context,
            recording = recording,
            canOpen = ::canOpenForReading,
            extractDuration = ::extractDurationMs,
            fullOpenStreamCheck = fullOpenStreamCheckOverride,
            computeSha256 = ::computeChecksum,
            computeFullReadSha256 = ::computeChecksumWithFullReadVerification
        )
        return (result as? LocalAudioValidator.ValidationResult.Valid)?.checksum
    }

    private fun computeChecksumWithFullReadVerification(fileRef: String): String? {
        checksumOverride?.let { return it.invoke(fileRef) }
        return LocalAudioValidator.computeChecksumWithFullReadVerification(context, fileRef)
    }

    private suspend fun persistLatestSampleIfChanged(
        recording: RecordingEntity,
        latestSize: Long,
        latestModified: Long
    ): RecordingEntity? {
        val sizeChanged = latestSize > 0L && latestSize != recording.fileSize
        val modChanged = latestModified > 0L && latestModified != recording.fileModifiedAt
        if (!sizeChanged && !modChanged) return null

        val now = currentTimeMillisProvider()
        val updated = recording.copy(
            fileSize = if (latestSize > 0L) latestSize else recording.fileSize,
            detectedTimestamp = if (latestModified > 0L) latestModified else recording.detectedTimestamp,
            fileModifiedAt = if (latestModified > 0L) latestModified else recording.fileModifiedAt,
            lastChangedAt = now,
            unchangedAttemptCount = 0
        )
        recordingDao.update(updated)
        return updated
    }

    private fun parseUriOrNull(fileRef: String): Uri? {
        if (fileRef.isBlank()) return null
        return runCatching<Uri?> { fileRef.toUri() }.getOrNull()
    }

    private fun hasUsableResolverOrLocalFile(fileRef: String): Boolean {
        val uri = parseUriOrNull(fileRef) ?: return false
        if (uri.scheme == "file") return true
        return try {
            context.contentResolver != null
        } catch (_: NullPointerException) {
            false
        }
    }

    private fun probeFile(fileRef: String, sourceType: SourceType): FileSample {
        fileProbeOverride?.let { return it.invoke(fileRef, sourceType) }

        val uri = parseUriOrNull(fileRef)
            ?: return FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
        if (uri.scheme == "file") {
            val file = File(uri.path ?: "")
            return if (file.exists() && file.isFile) {
                FileSample(
                    exists = true,
                    sizeBytes = file.length(),
                    lastModifiedMillis = file.lastModified(),
                    isPending = false
                )
            } else {
                FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
            }
        }

        val resolver = try {
            context.contentResolver
        } catch (_: NullPointerException) {
            return FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
        } ?: return FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)

        var rowFound = false
        var cursorSize = -1L
        var lastModifiedMs = 0L
        var isPending = false

        try {
            val projection = if (sourceType == SourceType.SAF) {
                arrayOf(
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                )
            } else {
                arrayOf(
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.IS_PENDING
                )
            }

            resolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    rowFound = true
                    if (sourceType == SourceType.SAF) {
                        val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                        val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        if (sizeIdx >= 0) cursorSize = cursor.getLong(sizeIdx)
                        if (modIdx >= 0) lastModifiedMs = cursor.getLong(modIdx)
                    } else {
                        val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                        val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                        val pendIdx = cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                        if (sizeIdx >= 0) cursorSize = cursor.getLong(sizeIdx)
                        if (modIdx >= 0) lastModifiedMs = cursor.getLong(modIdx) * 1000L
                        if (pendIdx >= 0) isPending = cursor.getInt(pendIdx) != 0
                    }
                }
            }
        } catch (e: SecurityException) {
            RedactingLogger.e("StabilityChecker", "SecurityException querying file during stability probe", e)
            return FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
        } catch (e: FileNotFoundException) {
            RedactingLogger.w("StabilityChecker", "File not found querying during stability probe")
            return FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
        } catch (e: Exception) {
            RedactingLogger.w("StabilityChecker", "Query fallback to file descriptor during stability probe")
        }

        val statSize = try {
            resolver.openFileDescriptor(uri, "r")?.use { pfd -> pfd.statSize } ?: -1L
        } catch (e: SecurityException) {
            RedactingLogger.e("StabilityChecker", "SecurityException reading file; likely deleted", e)
            return FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
        } catch (e: FileNotFoundException) {
            return FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
        } catch (e: Exception) {
            RedactingLogger.e("StabilityChecker", "Cannot read file descriptor during stability check", e)
            -1L
        }

        val exists = statSize >= 0L || rowFound
        if (!exists) {
            return FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
        }

        val effectiveSize = maxOf(statSize, cursorSize)
        return FileSample(
            exists = true,
            sizeBytes = effectiveSize,
            lastModifiedMillis = lastModifiedMs,
            isPending = isPending
        )
    }

    private fun canOpenForReading(fileRef: String): Boolean {
        canOpenReadableOverride?.let { return it.invoke(fileRef) }
        return LocalAudioValidator.canOpenForReading(context, fileRef)
    }

    private fun extractDurationMs(fileRef: String): Long {
        durationExtractorOverride?.let { return it.invoke(fileRef) }
        return LocalAudioValidator.extractDurationMs(context, fileRef)
    }

    private fun computeChecksum(fileRef: String): String? {
        checksumOverride?.let { return it.invoke(fileRef) }
        return LocalAudioValidator.computeChecksum(context, fileRef)
    }
}
