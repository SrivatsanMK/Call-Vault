package com.callvault.app.domain.scanner

import androidx.annotation.VisibleForTesting
import androidx.work.ExistingWorkPolicy
import com.callvault.app.data.local.dao.PendingSeenDao
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.PendingSeenEntity
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.DiscoveredRecording
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.domain.source.FolderMatcher
import com.callvault.app.util.RedactingLogger
import com.callvault.app.util.TimingLogger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RecordingScanner @Inject constructor(
    private val folderAccessManager: FolderAccessManager,
    private val recordingDao: RecordingDao,
    private val settingsRepository: SettingsRepository,
    private val stabilityChecker: StabilityChecker,
    private val pipelineEventLogger: PipelineEventLogger,
    private val pendingSeenDao: PendingSeenDao?,
    private val uploadDao: UploadDao?
) {

    constructor(
        folderAccessManager: FolderAccessManager,
        recordingDao: RecordingDao,
        settingsRepository: SettingsRepository,
        stabilityChecker: StabilityChecker,
        pipelineEventLogger: PipelineEventLogger
    ) : this(
        folderAccessManager = folderAccessManager,
        recordingDao = recordingDao,
        settingsRepository = settingsRepository,
        stabilityChecker = stabilityChecker,
        pipelineEventLogger = pipelineEventLogger,
        pendingSeenDao = null,
        uploadDao = null
    )

    constructor(
        folderAccessManager: FolderAccessManager,
        recordingDao: RecordingDao,
        settingsRepository: SettingsRepository,
        stabilityChecker: StabilityChecker
    ) : this(
        folderAccessManager = folderAccessManager,
        recordingDao = recordingDao,
        settingsRepository = settingsRepository,
        stabilityChecker = stabilityChecker,
        pipelineEventLogger = NoOpPipelineEventLogger,
        pendingSeenDao = null,
        uploadDao = null
    )

    data class BackfillSummary(
        val queuedCount: Int = 0,
        val deferredLiveCount: Int = 0,
        val duplicateOrMissingCount: Int = 0,
        val failedInvalidCount: Int = 0,
        val completed: Boolean = true
    )

    companion object {
        const val DELTA_SAFETY_WINDOW_MS = 10L * 60L * 1000L // 10 minutes
        const val FULL_SWEEP_LOOKBACK_MS = 7L * 24L * 60L * 60L * 1000L // 7 days
        const val IDLE_STABILIZING_RECHECK_MS = 15_000L
    }

    private data class DiscoveryBatchResult(
        val newCount: Int,
        val newlyInsertedStabilizing: List<Triple<Long, Boolean, SourceType>>,
        val idleRecheckIds: List<Long>,
        val shouldRunSweep: Boolean
    )

    private val scanMutex = Mutex()

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    /**
     * Executes an immediate scan against the active recording source.
     * Idempotent and thread-safe.
     * Returns the count of newly detected non-ignored files processed for stabilization.
     *
     * Bug-2 fix: backupFirstEnabledTimestamp is now recorded via EnableBackupUseCase /
     *   setBackupEnabled() BEFORE scanNow() is ever called, so the timestamp is always
     *   authoritative.  scanNow() re-reads settings AFTER ensuring the timestamp is
     *   written, so it never uses a stale snapshot from before backup was enabled.
     *
     * Bug-3 fix: if selectedFolderUri is null/blank the scanner returns 0 and sets
     *   AccessState.NO_PERMISSION.
     */
    suspend fun scanNow(): Int = withContext(ioDispatcher) {
        val batch = scanMutex.withLock {
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.SCAN,
                    result = PipelineResult.STARTED,
                    reasonCode = PipelineReasonCode.SCAN_STARTED
                )
            }
            val settings = settingsRepository.settings.first()
            if (!settings.backupEnabled) {
                RedactingLogger.i("RecordingScanner", "Skipping scan: Automatic backup is currently disabled")
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.SCAN,
                        result = PipelineResult.SKIPPED,
                        reasonCode = PipelineReasonCode.SCAN_FINISHED,
                        details = "discovered=0 new=0 skippedReason=backup_disabled"
                    )
                }
                return@withLock DiscoveryBatchResult(0, emptyList(), emptyList(), shouldRunSweep = false)
            }

            // Bug-3: no folder selected -> return early with NO_PERMISSION
            if (settings.selectedFolderUri.isNullOrBlank()) {
                RedactingLogger.i("RecordingScanner", "Skipping scan: no folder selected")
                folderAccessManager.updateAccessState(AccessState.NO_PERMISSION, backupEnabled = true)
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.SCAN,
                        result = PipelineResult.SKIPPED,
                        reasonCode = PipelineReasonCode.SCAN_FINISHED,
                        details = "discovered=0 new=0 skippedReason=no_folder_selected"
                    )
                }
                return@withLock DiscoveryBatchResult(0, emptyList(), emptyList(), shouldRunSweep = false)
            }

            // Bug-2: ensure the first-enabled timestamp is recorded BEFORE we decide
            // which files are "old".  setBackupEnabled already does this atomically, but
            // the scanner also guards here in case some legacy code path missed it.
            val freshSettings = if (settings.backupFirstEnabledTimestamp == 0L) {
                settingsRepository.recordBackupFirstEnabledTimestampIfZero()
                settingsRepository.settings.first()
            } else {
                settings
            }
            val firstEnabledTs = freshSettings.backupFirstEnabledTimestamp
            val now = currentTimeMillisProvider()
            val pendingIds = pendingSeenDao?.getAllMediaIds()?.toSet().orEmpty()
            val allKnownKeys = recordingDao.getAllSourceKeys()
            val knownSafIds = extractKnownSafIds(freshSettings.selectedFolderUri, allKnownKeys)
            val folderConfig = FolderConfig.fromSettings(freshSettings).copy(
                pendingMediaIds = pendingIds,
                knownSafDocumentIds = knownSafIds
            )

            val activeSource = folderAccessManager.getActiveSource()

            val accessState = activeSource.isAccessible(folderConfig)
            if (accessState != AccessState.OK) {
                RedactingLogger.w("RecordingScanner", "Active source inaccessible ($accessState); skipping scan without advancing lastScanTimestamp")
                folderAccessManager.updateAccessState(accessState, backupEnabled = true)
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.SCAN,
                        result = PipelineResult.SKIPPED,
                        reasonCode = PipelineReasonCode.SCAN_FINISHED,
                        details = "discovered=0 new=0 skippedReason=inaccessible_${accessState.name}"
                    )
                }
                return@withLock DiscoveryBatchResult(0, emptyList(), emptyList(), shouldRunSweep = false)
            }

            // Active source is accessible: ensure accessState is OK
            folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = true)

            // Track any matching IS_PENDING = 1 files in pending_seen before published scan
            val observedPendingIds = runCatching { activeSource.scanPendingMediaIds(folderConfig) }.getOrDefault(emptyList())
            for (pendingId in observedPendingIds) {
                rememberPendingMediaId(pendingId, now)
            }

            // Delta query: _ID > lastSeenMaxMediaId OR DATE_ADDED >= since OR DATE_MODIFIED >= since (10m safety window)
            val since = if (freshSettings.lastScanTimestamp > 0L) {
                (freshSettings.lastScanTimestamp - DELTA_SAFETY_WINDOW_MS).coerceAtLeast(0L)
            } else {
                0L
            }
            val primaryFiles = activeSource.scan(folderConfig, since)
            val safExtraFiles = collectSafExtraFiles(
                config = folderConfig,
                activeSource = activeSource,
                primaryFiles = primaryFiles,
                sinceTimestamp = since
            )
            val discoveredFiles = primaryFiles + safExtraFiles
            if (discoveredFiles.isEmpty()) {
                pendingSeenDao?.deleteOlderThan(now - FULL_SWEEP_LOOKBACK_MS)
                settingsRepository.setLastScanTimestamp(currentTimeMillisProvider())
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.SCAN,
                        result = PipelineResult.OK,
                        reasonCode = PipelineReasonCode.SCAN_FINISHED,
                        details = "discovered=0 new=0 ignoredOld=0 source=${activeSource::class.simpleName}"
                    )
                }
                return@withLock DiscoveryBatchResult(0, emptyList(), emptyList(), shouldRunSweep = true)
            }

            RedactingLogger.i("RecordingScanner", "Scanned storage: found ${discoveredFiles.size} candidate audio file(s)")

            var newCount = 0
            var ignoredOldCount = 0
            var maxPublishedMediaId = freshSettings.lastSeenMaxMediaId
            val seenSourceKeys = HashSet<String>(discoveredFiles.size)
            val newlyInsertedStabilizing = mutableListOf<Triple<Long, Boolean, SourceType>>()
            val idleRecheckIds = mutableListOf<Long>()

            for (item in discoveredFiles) {
                if (!seenSourceKeys.add(item.sourceKey)) {
                    continue
                }

                val mediaId = extractMediaStoreId(item)

                // Requirement 3: Pending files are remembered in pending_seen and NEVER uploaded until IS_PENDING = 0
                if (item.isPending) {
                    if (mediaId != null) {
                        rememberPendingMediaId(mediaId, now)
                    }
                    continue
                }

                // Published file: clear from pending_seen and advance published media ID watermark
                if (mediaId != null) {
                    if (mediaId in pendingIds || mediaId in observedPendingIds) {
                        pendingSeenDao?.deleteByMediaId(mediaId)
                    }
                    if (mediaId > maxPublishedMediaId) {
                        maxPublishedMediaId = mediaId
                    }
                }

                // Edge Case: Temporary / intermediate files (.tmp, .part) written before dialer rename
                if (FolderMatcher.isTemporaryFile(item.originalFilename)) {
                    RedactingLogger.i("RecordingScanner", "Skipping temporary file awaiting recorder rename")
                    continue
                }

                // Edge Case: Zero-byte published files (empty recordings or corrupted placeholders)
                if (item.fileSize <= 0L) {
                    RedactingLogger.w("RecordingScanner", "Skipping zero-byte candidate recording")
                    continue
                }

                // 1. Check if sourceKey is already tracked
                val existing = recordingDao.getRecordingBySourceKey(item.sourceKey)
                if (existing != null) {
                    if (existing.fileStatus == FileStatus.STABILIZING || existing.fileStatus == FileStatus.DETECTED) {
                        val sizeChanged = item.fileSize != existing.fileSize
                        val dateChanged = item.detectedTimestamp != existing.detectedTimestamp
                        if (sizeChanged || dateChanged) {
                            RedactingLogger.i("RecordingScanner", "Stabilizing recording changed on disk; updating and re-running stability for ID ${existing.recordingId}")
                            val changeNow = currentTimeMillisProvider()
                            val updated = existing.copy(
                                fileSize = item.fileSize,
                                detectedTimestamp = item.detectedTimestamp,
                                fileModifiedAt = item.detectedTimestamp,
                                lastChangedAt = changeNow,
                                unchangedAttemptCount = 0,
                                originalFilename = item.originalFilename,
                                localFileReference = item.contentUri
                            )
                            recordingDao.update(updated)
                            stabilityChecker.enqueueStabilityCheck(
                                recordingId = existing.recordingId,
                                delaySeconds = StabilityChecker.SLOW_PATH_DELAY_SECONDS,
                                policy = ExistingWorkPolicy.REPLACE
                            )
                        } else {
                            val idleAnchor = existing.lastChangedAt ?: existing.detectedAt ?: existing.detectedTimestamp
                            if (idleAnchor > 0L && (now - idleAnchor) >= IDLE_STABILIZING_RECHECK_MS) {
                                idleRecheckIds.add(existing.recordingId)
                            }
                        }
                    }
                    continue
                }

                // 2. Check "Only back up new recordings" policy
                val isOlderThanBackupEnabled = firstEnabledTs > 0L && item.detectedTimestamp < firstEnabledTs
                val shouldIgnore = !freshSettings.backupExistingRecordings && isOlderThanBackupEnabled

                val initialStatus = if (shouldIgnore) FileStatus.IGNORED else FileStatus.STABILIZING
                val detectedAt = currentTimeMillisProvider()

                val entity = createRecordingEntity(item, initialStatus, detectedAt)

                // Idempotent insertion with OnConflictStrategy.IGNORE
                val insertedId = recordingDao.insertIgnore(entity)
                if (insertedId > 0 && initialStatus == FileStatus.IGNORED) {
                    ignoredOldCount++
                    runCatching {
                        pipelineEventLogger.log(
                            stage = PipelineStage.DISCOVERY,
                            result = PipelineResult.IGNORED,
                            reasonCode = PipelineReasonCode.FILE_IGNORED_OLD,
                            recordingId = insertedId,
                            details = "format=${item.fileFormat} size=${item.fileSize} source=${item.sourceType.name}"
                        )
                    }
                } else if (insertedId > 0 && initialStatus == FileStatus.STABILIZING) {
                    newCount++
                    TimingLogger.logStep(
                        recordingId = insertedId,
                        step = "DETECTED",
                        fileModifiedAt = entity.fileModifiedAt,
                        eventAt = detectedAt
                    )
                    runCatching {
                        pipelineEventLogger.log(
                            stage = PipelineStage.DISCOVERY,
                            result = PipelineResult.OK,
                            reasonCode = PipelineReasonCode.FILE_DISCOVERED,
                            recordingId = insertedId,
                            details = "format=${item.fileFormat} size=${item.fileSize} source=${item.sourceType.name} pending=${item.isPending}"
                        )
                    }
                    newlyInsertedStabilizing.add(Triple(insertedId, item.isPending, item.sourceType))
                }
            }

            pendingSeenDao?.deleteOlderThan(now - FULL_SWEEP_LOOKBACK_MS)
            if (maxPublishedMediaId > freshSettings.lastSeenMaxMediaId) {
                settingsRepository.setLastSeenMaxMediaId(maxPublishedMediaId)
            }
            RedactingLogger.i("RecordingScanner", "Scan complete: $newCount new recording(s) queued for stabilization")
            settingsRepository.setLastScanTimestamp(currentTimeMillisProvider())
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.SCAN,
                    result = PipelineResult.OK,
                    reasonCode = PipelineReasonCode.SCAN_FINISHED,
                    details = "discovered=${discoveredFiles.size} new=$newCount ignoredOld=$ignoredOldCount source=${activeSource::class.simpleName}"
                )
            }
            DiscoveryBatchResult(newCount, newlyInsertedStabilizing, idleRecheckIds, shouldRunSweep = true)
        }

        // Run stabilization, direct upload hand-offs, and sweeps OUTSIDE scanMutex so future scans
        // and UI refreshes are never blocked behind sleeps or network transfers.
        for ((recordingId, isPending, sourceType) in batch.newlyInsertedStabilizing) {
            stabilityChecker.stabilizeFastPathOrFallback(
                recordingId = recordingId,
                isPending = isPending,
                sourceType = sourceType
            )
        }
        for (idleRecId in batch.idleRecheckIds) {
            stabilityChecker.enqueueStabilityCheck(
                recordingId = idleRecId,
                delaySeconds = 0L,
                policy = ExistingWorkPolicy.KEEP
            )
        }
        if (batch.shouldRunSweep) {
            stabilityChecker.sweepStuckStabilizingRecordings()
        }
        batch.newCount
    }

    /**
     * Requirement 4: Bounded full-folder safety-net sweep (last 7 days or since backup was enabled
     * if shorter) executed periodically by [com.callvault.app.worker.ReconciliationWorker].
     *
     * Cheap by design: fetches known sourceKeys in one DB query, performs zero hashing/opening for
     * known recordings, inserts any missing published recordings, and backfills WAITING upload rows
     * for any READY recording missing an upload row.
     */
    suspend fun runFullSweepSafetyNet(): Int = withContext(ioDispatcher) {
        val (recoveredCount, recoveredToStabilize) = scanMutex.withLock {
            val settings = settingsRepository.settings.first()
            if (!settings.backupEnabled || settings.selectedFolderUri.isNullOrBlank()) {
                return@withLock 0 to emptyList<Triple<Long, Boolean, SourceType>>()
            }

            val freshSettings = if (settings.backupFirstEnabledTimestamp == 0L) {
                settingsRepository.recordBackupFirstEnabledTimestampIfZero()
                settingsRepository.settings.first()
            } else {
                settings
            }
            val now = currentTimeMillisProvider()
            val firstEnabledTs = freshSettings.backupFirstEnabledTimestamp
            val sevenDaysAgo = (now - FULL_SWEEP_LOOKBACK_MS).coerceAtLeast(0L)
            val boundedSince = if (!freshSettings.backupExistingRecordings && firstEnabledTs > 0L) {
                maxOf(sevenDaysAgo, firstEnabledTs)
            } else {
                sevenDaysAgo
            }

            val existingKeysList = recordingDao.getAllSourceKeys()
            val knownKeys = HashSet<String>(existingKeysList.size).apply { addAll(existingKeysList) }
            val knownSafIds = extractKnownSafIds(freshSettings.selectedFolderUri, existingKeysList)
            val pendingIds = pendingSeenDao?.getAllMediaIds()?.toSet().orEmpty()

            val sweepConfig = FolderConfig.fromSettings(freshSettings).copy(
                lastScanTimestamp = 0L,
                lastSeenMaxMediaId = 0L,
                pendingMediaIds = pendingIds,
                knownSafDocumentIds = knownSafIds,
                fullSweep = true
            )

            val activeSource = folderAccessManager.getActiveSource()
            if (activeSource.isAccessible(sweepConfig) != AccessState.OK) {
                return@withLock 0 to emptyList<Triple<Long, Boolean, SourceType>>()
            }

            val observedPendingIds = runCatching { activeSource.scanPendingMediaIds(sweepConfig) }.getOrDefault(emptyList())
            for (pendingId in observedPendingIds) {
                rememberPendingMediaId(pendingId, now)
            }

            val primaryFiles = activeSource.scan(sweepConfig, boundedSince)
            val safExtraFiles = collectSafExtraFiles(
                config = sweepConfig,
                activeSource = activeSource,
                primaryFiles = primaryFiles,
                sinceTimestamp = boundedSince
            )
            val allFiles = primaryFiles + safExtraFiles

            var recoveredCount = 0
            var maxPublishedMediaId = freshSettings.lastSeenMaxMediaId
            val seenKeysInSweep = HashSet<String>(allFiles.size)
            val toStabilize = mutableListOf<Triple<Long, Boolean, SourceType>>()

            for (item in allFiles) {
                if (!seenKeysInSweep.add(item.sourceKey)) continue

                val mediaId = extractMediaStoreId(item)
                if (item.isPending) {
                    if (mediaId != null) rememberPendingMediaId(mediaId, now)
                    continue
                }
                if (mediaId != null) {
                    if (mediaId in pendingIds || mediaId in observedPendingIds) {
                        pendingSeenDao?.deleteByMediaId(mediaId)
                    }
                    if (mediaId > maxPublishedMediaId) {
                        maxPublishedMediaId = mediaId
                    }
                }

                // Known sourceKey -> skip immediately without hashing or probing
                if (item.sourceKey in knownKeys) continue
                if (item.fileSize <= 0L || FolderMatcher.isTemporaryFile(item.originalFilename)) continue

                val isOlderThanBackupEnabled = firstEnabledTs > 0L && item.detectedTimestamp < firstEnabledTs
                val shouldIgnore = !freshSettings.backupExistingRecordings && isOlderThanBackupEnabled
                val initialStatus = if (shouldIgnore) FileStatus.IGNORED else FileStatus.STABILIZING
                val detectedAt = currentTimeMillisProvider()

                val entity = createRecordingEntity(item, initialStatus, detectedAt)

                val insertedId = recordingDao.insertIgnore(entity)
                if (insertedId > 0L) {
                    knownKeys.add(item.sourceKey)
                    if (initialStatus == FileStatus.STABILIZING) {
                        recoveredCount++
                        runCatching {
                            pipelineEventLogger.log(
                                stage = PipelineStage.DISCOVERY,
                                result = PipelineResult.OK,
                                reasonCode = PipelineReasonCode.FILE_DISCOVERED,
                                recordingId = insertedId,
                                details = "source=safety_net_sweep format=${item.fileFormat} size=${item.fileSize}"
                            )
                        }
                        toStabilize.add(Triple(insertedId, false, item.sourceType))
                    } else {
                        runCatching {
                            pipelineEventLogger.log(
                                stage = PipelineStage.DISCOVERY,
                                result = PipelineResult.IGNORED,
                                reasonCode = PipelineReasonCode.FILE_IGNORED_OLD,
                                recordingId = insertedId,
                                details = "source=safety_net_sweep"
                            )
                        }
                    }
                }
            }

            // Repair any READY recording missing an upload row
            recoveredCount += repairReadyRecordingsWithoutUpload(now)

            if (maxPublishedMediaId > freshSettings.lastSeenMaxMediaId) {
                settingsRepository.setLastSeenMaxMediaId(maxPublishedMediaId)
            }
            recoveredCount to toStabilize
        }

        // Run stabilization & direct upload hand-off outside scanMutex so foreground scans stay responsive
        for ((recId, isPending, srcType) in recoveredToStabilize) {
            stabilityChecker.stabilizeFastPathOrFallback(
                recordingId = recId,
                isPending = isPending,
                sourceType = srcType
            )
        }
        recoveredCount
    }

    /**
     * Repairs any READY recordings missing an [UploadEntity] row and returns the number of due
     * pending uploads currently waiting in the queue.
     */
    suspend fun ensureReadyUploadsBackfilledAndCountDue(): Int = withContext(ioDispatcher) {
        val now = currentTimeMillisProvider()
        val backfilled = repairReadyRecordingsWithoutUpload(now)
        val dueCount = uploadDao?.getDuePendingUploadsCount(now) ?: 0
        maxOf(backfilled, dueCount)
    }

    fun enqueueImmediateStabilityCheck(recordingId: Long) {
        stabilityChecker.enqueueStabilityCheck(
            recordingId = recordingId,
            delaySeconds = 0L,
            policy = ExistingWorkPolicy.KEEP
        )
    }

    private suspend fun repairReadyRecordingsWithoutUpload(now: Long): Int {
        val dao = uploadDao ?: return 0
        val readyWithoutUpload = recordingDao.getReadyRecordingsWithoutUpload()
        if (readyWithoutUpload.isEmpty()) return 0
        var insertedCount = 0
        for (readyRec in readyWithoutUpload) {
            val inserted = dao.insertIgnore(
                UploadEntity(
                    uploadId = UUID.randomUUID().toString(),
                    recordingId = readyRec.recordingId,
                    uploadStatus = UploadStatus.WAITING,
                    uploadEnqueuedAt = now
                )
            )
            if (inserted > 0L) {
                insertedCount++
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.QUEUE,
                        result = PipelineResult.OK,
                        reasonCode = PipelineReasonCode.UPLOAD_QUEUED,
                        recordingId = readyRec.recordingId,
                        details = "source=safety_net_backfill"
                    )
                }
            }
        }
        return insertedCount
    }

    /**
     * Un-ignores previously skipped pre-setup recordings (leaving duplicates and processed/user-ignored
     * entries untouched) and runs an unbounded folder scan (`since = 0`) to queue every valid existing
     * recording in the configured folder when [AppSettings.backupExistingRecordings] is enabled.
     */
    suspend fun backfillExistingRecordings(
        isStoppedCheck: () -> Boolean = { false }
    ): BackfillSummary = withContext(ioDispatcher) {
        scanMutex.withLock {
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.SCAN,
                    result = PipelineResult.STARTED,
                    reasonCode = PipelineReasonCode.SCAN_STARTED,
                    details = "mode=existing_backfill"
                )
            }

            val initialSettings = settingsRepository.settings.first()
            if (!initialSettings.backupExistingRecordings) {
                settingsRepository.setExistingBackfillPending(false)
                return@withLock BackfillSummary(completed = true)
            }
            if (!initialSettings.backupEnabled || initialSettings.selectedFolderUri.isNullOrBlank()) {
                return@withLock BackfillSummary(completed = false)
            }

            val freshSettings = if (initialSettings.backupFirstEnabledTimestamp == 0L) {
                settingsRepository.recordBackupFirstEnabledTimestampIfZero()
                settingsRepository.settings.first()
            } else {
                initialSettings
            }
            val folderConfig = FolderConfig.fromSettings(freshSettings).copy(
                lastScanTimestamp = 0L,
                lastSeenMaxMediaId = 0L,
                knownSafDocumentIds = null,
                fullSweep = true
            )
            val activeSource = folderAccessManager.getActiveSource()
            val accessState = activeSource.isAccessible(folderConfig)
            if (accessState != AccessState.OK) {
                folderAccessManager.updateAccessState(accessState, backupEnabled = true)
                return@withLock BackfillSummary(completed = false)
            }
            folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = true)

            val firstEnabledTs = freshSettings.backupFirstEnabledTimestamp
            val counts = BackfillCounters()
            var abortedEarly = false

            // Phase 1: Restore & verify previously ignored pre-setup rows
            if (firstEnabledTs > 0L) {
                val skippedRows = recordingDao.getPreSetupSkippedRecordings(firstEnabledTs)
                for ((idx, row) in skippedRows.withIndex()) {
                    if (isStoppedCheck() || !isBackfillStillActive(idx)) {
                        abortedEarly = true
                        break
                    }
                    recordingDao.update(
                        row.copy(
                            fileStatus = FileStatus.STABILIZING,
                            unchangedAttemptCount = 0
                        )
                    )
                    verifyAndAccumulateBackfill(row.recordingId, counts)
                }
            }

            // Phase 2: Unbounded folder scan (`since = 0L`) for any older files never scanned before
            val now = currentTimeMillisProvider()
            var discoveredTotal = 0
            var maxPublishedMediaId = freshSettings.lastSeenMaxMediaId
            if (!abortedEarly) {
                val pendingIds = pendingSeenDao?.getAllMediaIds()?.toSet().orEmpty()
                val observedPendingIds = runCatching { activeSource.scanPendingMediaIds(folderConfig) }.getOrDefault(emptyList())
                for (pendingId in observedPendingIds) {
                    rememberPendingMediaId(pendingId, now)
                }

                val unboundedConfig = folderConfig.copy(pendingMediaIds = pendingIds)
                val primaryFiles = activeSource.scan(unboundedConfig, 0L)
                val safSource = folderAccessManager.getSafSourceIfApplicable(unboundedConfig, activeSource)
                val safExtraFiles = if (safSource != null && safSource.isAccessible(unboundedConfig) == AccessState.OK) {
                    val primaryKeys = primaryFiles.mapTo(mutableSetOf()) { it.sourceKey }
                    val primarySignatures = primaryFiles.mapTo(mutableSetOf()) { it.originalFilename to it.fileSize }
                    safSource.scan(unboundedConfig, 0L).filter {
                        it.sourceKey !in primaryKeys && (it.originalFilename to it.fileSize) !in primarySignatures
                    }
                } else {
                    emptyList()
                }

                val discoveredFiles = primaryFiles + safExtraFiles
                discoveredTotal = discoveredFiles.size
                val knownKeys = recordingDao.getAllSourceKeys().toHashSet()
                val seenKeys = HashSet<String>(discoveredFiles.size)

                for ((idx, item) in discoveredFiles.withIndex()) {
                    if (isStoppedCheck() || !isBackfillStillActive(idx)) {
                        abortedEarly = true
                        break
                    }
                    if (!seenKeys.add(item.sourceKey)) continue

                    val mediaId = extractMediaStoreId(item)
                    if (item.isPending) {
                        if (mediaId != null) rememberPendingMediaId(mediaId, now)
                        continue
                    }
                    if (mediaId != null) {
                        if (mediaId in pendingIds || mediaId in observedPendingIds) {
                            pendingSeenDao?.deleteByMediaId(mediaId)
                        }
                        if (mediaId > maxPublishedMediaId) {
                            maxPublishedMediaId = mediaId
                        }
                    }

                    if (item.sourceKey in knownKeys) continue
                    if (item.fileSize <= 0L || FolderMatcher.isTemporaryFile(item.originalFilename)) continue

                    val detectedAt = currentTimeMillisProvider()
                    val entity = createRecordingEntity(item, FileStatus.STABILIZING, detectedAt)
                    val insertedId = recordingDao.insertIgnore(entity)
                    if (insertedId > 0L) {
                        knownKeys.add(item.sourceKey)
                        runCatching {
                            pipelineEventLogger.log(
                                stage = PipelineStage.DISCOVERY,
                                result = PipelineResult.OK,
                                reasonCode = PipelineReasonCode.FILE_DISCOVERED,
                                recordingId = insertedId,
                                details = "source=existing_backfill format=${item.fileFormat} size=${item.fileSize}"
                            )
                        }
                        verifyAndAccumulateBackfill(insertedId, counts)
                    }
                }
            }

            if (counts.queuedCount > 0) {
                stabilityChecker.notifyBatchNewRecordingsIfEnabled(counts.queuedCount)
            }
            if (!abortedEarly) {
                stabilityChecker.sweepStuckStabilizingRecordings()
                pendingSeenDao?.deleteOlderThan(now - FULL_SWEEP_LOOKBACK_MS)
                settingsRepository.setLastScanTimestamp(currentTimeMillisProvider())
                settingsRepository.setExistingBackfillPending(false)
            }
            if (maxPublishedMediaId > freshSettings.lastSeenMaxMediaId) {
                settingsRepository.setLastSeenMaxMediaId(maxPublishedMediaId)
            }

            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.SCAN,
                    result = if (abortedEarly) PipelineResult.STOPPED else PipelineResult.OK,
                    reasonCode = PipelineReasonCode.SCAN_FINISHED,
                    details = "mode=existing_backfill discovered=$discoveredTotal queued=${counts.queuedCount} deferred=${counts.deferredLiveCount} dupOrMissing=${counts.duplicateOrMissingCount} invalid=${counts.failedInvalidCount} completed=${!abortedEarly}"
                )
            }
            BackfillSummary(
                queuedCount = counts.queuedCount,
                deferredLiveCount = counts.deferredLiveCount,
                duplicateOrMissingCount = counts.duplicateOrMissingCount,
                failedInvalidCount = counts.failedInvalidCount,
                completed = !abortedEarly
            )
        }
    }

    private data class BackfillCounters(
        var queuedCount: Int = 0,
        var deferredLiveCount: Int = 0,
        var duplicateOrMissingCount: Int = 0,
        var failedInvalidCount: Int = 0
    )

    private suspend fun verifyAndAccumulateBackfill(
        recordingId: Long,
        counts: BackfillCounters
    ) {
        when (
            stabilityChecker.verifyAndEnqueueHistoricalRecording(
                recordingId = recordingId,
                isPending = false,
                notifyIndividually = false
            )
        ) {
            StabilityChecker.HistoricalVerifyOutcome.QUEUED -> counts.queuedCount++
            StabilityChecker.HistoricalVerifyOutcome.DEFERRED_LIVE_STABILIZATION -> counts.deferredLiveCount++
            StabilityChecker.HistoricalVerifyOutcome.DUPLICATE_IGNORED,
            StabilityChecker.HistoricalVerifyOutcome.MISSING_IGNORED -> counts.duplicateOrMissingCount++
            StabilityChecker.HistoricalVerifyOutcome.FAILED_INVALID -> counts.failedInvalidCount++
            StabilityChecker.HistoricalVerifyOutcome.SKIPPED -> Unit
        }
    }

    private suspend fun isBackfillStillActive(iterationIndex: Int): Boolean {
        if (iterationIndex % 16 != 0) return true
        val latest = settingsRepository.settings.first()
        return latest.backupEnabled && latest.backupExistingRecordings
    }

    private fun createRecordingEntity(
        item: DiscoveredRecording,
        initialStatus: FileStatus,
        detectedAt: Long
    ) = RecordingEntity(
        originalFilename = item.originalFilename,
        localFileReference = item.contentUri,
        fileSize = item.fileSize,
        fileFormat = item.fileFormat,
        detectedTimestamp = item.detectedTimestamp,
        fileStatus = initialStatus,
        sourceType = item.sourceType,
        sourceKey = item.sourceKey,
        fileModifiedAt = item.detectedTimestamp,
        detectedAt = detectedAt,
        lastChangedAt = detectedAt,
        unchangedAttemptCount = 0
    )

    private suspend fun collectSafExtraFiles(
        config: FolderConfig,
        activeSource: com.callvault.app.domain.source.RecordingSource,
        primaryFiles: List<DiscoveredRecording>,
        sinceTimestamp: Long
    ): List<DiscoveredRecording> {
        val safSource = folderAccessManager.getSafSourceIfApplicable(config, activeSource)
            ?: return emptyList()
        if (safSource.isAccessible(config) != AccessState.OK) return emptyList()
        val knownKeys = primaryFiles.mapTo(mutableSetOf()) { it.sourceKey }
        val knownSignatures = primaryFiles.mapTo(mutableSetOf()) { it.originalFilename to it.fileSize }
        return safSource.scan(config, sinceTimestamp).filter { safItem ->
            safItem.sourceKey !in knownKeys &&
                (safItem.originalFilename to safItem.fileSize) !in knownSignatures
        }
    }

    private fun extractKnownSafIds(folderUri: String?, sourceKeys: List<String>): Set<String>? {
        val isSafFolder = folderUri?.startsWith("content://") == true
        if (!isSafFolder && sourceKeys.none { it.startsWith("saf_") }) {
            return null
        }
        return sourceKeys.asSequence()
            .filter { it.startsWith("saf_") }
            .mapTo(mutableSetOf()) { it.removePrefix("saf_") }
    }

    private fun extractMediaStoreId(item: DiscoveredRecording): Long? {
        if (item.sourceType != SourceType.MEDIASTORE) return null
        return item.sourceKey.removePrefix("ms_").toLongOrNull()
    }

    private suspend fun rememberPendingMediaId(mediaId: Long, now: Long) {
        if (mediaId <= 0L) return
        pendingSeenDao?.upsert(
            PendingSeenEntity(
                mediaId = mediaId,
                firstSeenAt = now,
                lastSeenAt = now,
                sourceType = SourceType.MEDIASTORE.name
            )
        )
    }
}
