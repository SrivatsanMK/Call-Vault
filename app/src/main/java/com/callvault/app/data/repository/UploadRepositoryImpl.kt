package com.callvault.app.data.repository

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.ActiveUploadProgress
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.util.RedactingLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class UploadRepositoryImpl @Inject constructor(
    private val recordingDao: RecordingDao,
    private val uploadDao: UploadDao,
    private val settingsRepository: SettingsRepository,
    private val pipelineEventLogger: PipelineEventLogger
) : UploadRepository {

    constructor(
        recordingDao: RecordingDao,
        uploadDao: UploadDao,
        settingsRepository: SettingsRepository
    ) : this(recordingDao, uploadDao, settingsRepository, NoOpPipelineEventLogger)

    override suspend fun saveUpload(upload: UploadEntity) {
        uploadDao.insert(upload)
    }

    override suspend fun updateUpload(upload: UploadEntity) {
        uploadDao.update(upload)
    }

    override val dashboardCounters: Flow<DashboardCounters> = settingsRepository.settings
        .map { settings ->
            if (settings.backupExistingRecordings) 0L else settings.backupFirstEnabledTimestamp
        }
        .distinctUntilChanged()
        .flatMapLatest { minTimestamp ->
            combine(
                uploadDao.getUploadedCountSince(minTimestamp),
                uploadDao.getPendingCountSince(minTimestamp),
                uploadDao.getFailedCountSince(minTimestamp),
                uploadDao.getUploadedTotalBytesSince(minTimestamp),
                uploadDao.getLastSuccessfulBackupTimestampSince(minTimestamp)
            ) { uploaded, pending, failed, uploadedBytes, lastBackup ->
                DashboardCounters(
                    totalRecordings = uploaded + pending + failed,
                    uploadedCount = uploaded,
                    pendingCount = pending,
                    failedCount = failed,
                    uploadedTotalBytes = uploadedBytes,
                    lastSuccessfulBackupTimestamp = lastBackup
                )
            }
        }

    override val activeUploadProgress: Flow<ActiveUploadProgress?> =
        uploadDao.getActiveUploading().map { row ->
            val rec = row?.recording ?: return@map null
            val upload = row.upload ?: return@map null
            val extension = rec.originalFilename.substringAfterLast('.', "m4a")
            ActiveUploadProgress(
                recordingId = rec.recordingId,
                uploadId = upload.uploadId,
                originalFilename = rec.originalFilename,
                maskedFilename = "Recording_${rec.recordingId}.$extension",
                fileSize = rec.fileSize,
                bytesUploaded = upload.bytesUploaded
            )
        }

    override val recentCompletedBackups: Flow<List<HistoryItemModel>> = settingsRepository.settings
        .map { settings ->
            if (settings.backupExistingRecordings) 0L else settings.backupFirstEnabledTimestamp
        }
        .distinctUntilChanged()
        .flatMapLatest { minTimestamp ->
            uploadDao.getRecentCompletedBackups(minTimestamp, limit = 3).map { rows ->
                rows.map { it.toHistoryItemModel() }
            }
        }

    override val lastBackupTimestamp: Flow<Long?> = settingsRepository.settings
        .map { settings ->
            if (settings.backupExistingRecordings) 0L else settings.backupFirstEnabledTimestamp
        }
        .distinctUntilChanged()
        .flatMapLatest { minTimestamp ->
            uploadDao.getLastSuccessfulBackupTimestampSince(minTimestamp)
        }

    override val skippedCount: Flow<Int> =
        uploadDao.getSkippedCount()

    override val failedRecordingsCount: Flow<Int> =
        uploadDao.getFailedCount()

    override fun getPagedHistory(
        filterStatus: UploadStatus?,
        startDate: Long?,
        endDate: Long?
    ): Flow<PagingData<HistoryItemModel>> {
        return Pager(
            config = PagingConfig(
                pageSize = 20,
                prefetchDistance = 10,
                enablePlaceholders = false,
                initialLoadSize = 40
            ),
            pagingSourceFactory = {
                uploadDao.getPagedHistoryWithFilters(filterStatus, startDate, endDate)
            }
        ).flow.map { pagingData ->
            pagingData.map { it.toHistoryItemModel() }
        }
    }

    override fun getPagedSkippedHistory(
        startDate: Long?,
        endDate: Long?
    ): Flow<PagingData<HistoryItemModel>> {
        return Pager(
            config = PagingConfig(
                pageSize = 20,
                prefetchDistance = 10,
                enablePlaceholders = false,
                initialLoadSize = 40
            ),
            pagingSourceFactory = {
                uploadDao.getPagedSkippedHistory(startDate, endDate)
            }
        ).flow.map { pagingData ->
            pagingData.map { it.toHistoryItemModel() }
        }
    }

    override suspend fun retryUpload(uploadId: String) {
        val upload = uploadDao.getUploadByIdSync(uploadId) ?: return
        if (upload.uploadStatus == UploadStatus.COMPLETED || upload.uploadStatus == UploadStatus.UPLOADING) {
            return
        }
        uploadDao.retryUpload(uploadId)
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.QUEUE,
                result = PipelineResult.OK,
                reasonCode = PipelineReasonCode.UPLOAD_QUEUED,
                recordingId = upload.recordingId,
                details = "source=manual_retry_single"
            )
        }
    }

    override suspend fun retryOrQueueRecording(recordingId: Long): Boolean {
        val existingUpload = uploadDao.getUploadByRecordingId(recordingId)
        if (existingUpload != null) {
            if (existingUpload.uploadStatus == UploadStatus.COMPLETED || existingUpload.uploadStatus == UploadStatus.UPLOADING) {
                return false
            }
            retryUpload(existingUpload.uploadId)
            return true
        }
        val recording = recordingDao.getRecordingByIdDirect(recordingId) ?: return false
        return when (recording.fileStatus) {
            FileStatus.READY -> {
                val now = System.currentTimeMillis()
                uploadDao.insertIgnore(
                    UploadEntity(
                        uploadId = UUID.randomUUID().toString(),
                        recordingId = recordingId,
                        uploadStatus = UploadStatus.WAITING,
                        uploadEnqueuedAt = now
                    )
                )
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.QUEUE,
                        result = PipelineResult.OK,
                        reasonCode = PipelineReasonCode.UPLOAD_QUEUED,
                        recordingId = recordingId,
                        details = "source=manual_retry_backfill"
                    )
                }
                true
            }
            FileStatus.IGNORED -> {
                if (isDuplicateSkipped(recording, hasUpload = false)) {
                    false
                } else {
                    backUpSkippedRecording(recordingId)
                    true
                }
            }
            FileStatus.DETECTED, FileStatus.STABILIZING -> false
        }
    }

    override suspend fun retryAllFailedUploads(): Int {
        val count = uploadDao.retryAllFailed()
        if (count > 0) {
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.QUEUE,
                    result = PipelineResult.OK,
                    reasonCode = PipelineReasonCode.UPLOAD_QUEUED,
                    details = "source=manual_retry_all count=$count"
                )
            }
        }
        return count
    }

    override suspend fun ignoreUpload(uploadId: String) {
        val upload = uploadDao.getUploadByIdSync(uploadId)
        if (upload != null) {
            ignoreRecording(upload.recordingId)
        }
    }

    override suspend fun ignoreRecording(recordingId: Long) {
        val existingUpload = uploadDao.getUploadByRecordingId(recordingId)
        if (existingUpload?.uploadStatus == UploadStatus.UPLOADING) {
            return
        }
        recordingDao.updateFileStatus(recordingId, FileStatus.IGNORED)
    }

    override suspend fun unignoreUpload(uploadId: String) {
        val upload = uploadDao.getUploadByIdSync(uploadId) ?: return
        restoreIgnoredRecording(upload.recordingId)
    }

    override suspend fun unignoreRecording(recordingId: Long) {
        restoreIgnoredRecording(recordingId)
    }

    private suspend fun restoreIgnoredRecording(recordingId: Long) {
        requeueIgnoredRecording(
            recordingId = recordingId,
            forceRetryExisting = false,
            eventSource = "undo_ignore"
        )
    }

    override suspend fun backUpSkippedRecording(recordingId: Long) {
        requeueIgnoredRecording(
            recordingId = recordingId,
            forceRetryExisting = true,
            eventSource = "back_up_skipped"
        )
    }

    private suspend fun requeueIgnoredRecording(
        recordingId: Long,
        forceRetryExisting: Boolean,
        eventSource: String
    ) {
        val now = System.currentTimeMillis()
        val existingRec = recordingDao.getRecordingByIdDirect(recordingId)
        val existingUpload = uploadDao.getUploadByRecordingId(recordingId)
        if (existingRec != null && isDuplicateSkipped(existingRec, existingUpload != null)) {
            return
        }
        if (existingRec != null) {
            recordingDao.update(
                existingRec.copy(
                    fileStatus = FileStatus.READY,
                    // Preserve honest verification timestamps: only backfill readyAt when checksum was verified.
                    readyAt = existingRec.readyAt ?: if (!existingRec.checksum.isNullOrBlank()) now else null
                )
            )
        } else {
            recordingDao.updateFileStatus(recordingId, FileStatus.READY)
        }
        if (existingUpload == null) {
            uploadDao.insertIgnore(
                UploadEntity(
                    uploadId = UUID.randomUUID().toString(),
                    recordingId = recordingId,
                    uploadStatus = UploadStatus.WAITING,
                    uploadEnqueuedAt = now
                )
            )
        } else if (
            existingUpload.uploadStatus == UploadStatus.COMPLETED &&
            !existingUpload.googleDriveFileId.isNullOrBlank()
        ) {
            // Preserve already completed Drive backup rather than forcing a duplicate upload
        } else if (existingUpload.uploadStatus == UploadStatus.UPLOADING) {
            // Do not clobber an active upload back to WAITING
        } else if (forceRetryExisting && existingUpload.uploadStatus != UploadStatus.WAITING) {
            uploadDao.retryUpload(existingUpload.uploadId)
        }
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.QUEUE,
                result = PipelineResult.OK,
                reasonCode = PipelineReasonCode.UPLOAD_QUEUED,
                recordingId = recordingId,
                details = "source=$eventSource"
            )
        }
    }

    private fun isDuplicateSkipped(recording: RecordingEntity, hasUpload: Boolean): Boolean {
        return recording.fileStatus == FileStatus.IGNORED &&
            !recording.checksum.isNullOrBlank() &&
            recording.readyAt == null &&
            !hasUpload
    }

    override suspend fun revertUnstartedPreSetupUploads(firstEnabledTs: Long): Int {
        if (firstEnabledTs <= 0L) return 0
        val candidates = recordingDao.getUnstartedPreSetupQueuedRecordings(firstEnabledTs)
        var reverted = 0
        for (recording in candidates) {
            uploadDao.deleteByRecordingId(recording.recordingId)
            recordingDao.update(
                recording.copy(
                    fileStatus = FileStatus.IGNORED,
                    checksum = null,
                    readyAt = null
                )
            )
            reverted++
        }
        return reverted
    }

    override suspend fun clearAll() {
        uploadDao.deleteAll()
        recordingDao.deleteAll()
    }

    override suspend fun seedFakeData() {
        if (!com.callvault.app.BuildConfig.DEBUG) {
            RedactingLogger.w("Database", "seedFakeData ignored in release build")
            return
        }
        RedactingLogger.i("Database", "Seeding debug fake recordings and uploads")
        clearAll()

        val now = System.currentTimeMillis()
        val oneHour = 3600_000L
        val oneDay = 86400_000L

        val fakeItems = listOf(
            FakeSeedItem(
                filename = "Call_Recording_Mom_+15551234567.m4a",
                timestamp = now - 25 * 60_000L,
                size = 3_450_000L,
                status = UploadStatus.COMPLETED,
                completedAt = now - 23 * 60_000L,
                driveId = "1aBcDeFgHiJkLmNoP"
            ),
            FakeSeedItem(
                filename = "Client_Discussion_John_Smith.m4a",
                timestamp = now - 2 * oneHour,
                size = 8_920_000L,
                status = UploadStatus.UPLOADING,
                bytesUploaded = 4_200_000L
            ),
            FakeSeedItem(
                filename = "Call_Dental_Office_Appointment.m4a",
                timestamp = now - 5 * oneHour,
                size = 1_820_000L,
                status = UploadStatus.WAITING
            ),
            FakeSeedItem(
                filename = "Call_Bank_Customer_Support.wav",
                timestamp = now - oneDay - 3 * oneHour,
                size = 12_400_000L,
                status = UploadStatus.FAILED,
                error = "Google Drive temporary rate limit reached. Will retry automatically."
            ),
            FakeSeedItem(
                filename = "Project_Sync_Engineering_Team.m4a",
                timestamp = now - oneDay - 6 * oneHour,
                size = 15_230_000L,
                status = UploadStatus.COMPLETED,
                completedAt = now - oneDay - 5 * oneHour,
                driveId = "2bCdEfGhIjKlMnOpQ"
            ),
            FakeSeedItem(
                filename = "Apartment_Landlord_Repair_Notice.m4a",
                timestamp = now - 2 * oneDay,
                size = 2_150_000L,
                status = UploadStatus.RETRY_PENDING,
                error = "Network timed out waiting for connection."
            ),
            FakeSeedItem(
                filename = "Doctor_Prescription_Followup.m4a",
                timestamp = now - 3 * oneDay,
                size = 4_350_000L,
                status = UploadStatus.COMPLETED,
                completedAt = now - 3 * oneDay + 2 * 60_000L,
                driveId = "3cDeFgHiJkLmNoPqR"
            )
        )

        fakeItems.forEachIndexed { index, item ->
            val fileModAt = item.timestamp
            val detectedAt = fileModAt + 6_000L
            val readyAt = fileModAt + 44_000L
            val enqueuedAt = fileModAt + 45_000L
            val hasStarted = item.status == UploadStatus.UPLOADING ||
                item.status == UploadStatus.COMPLETED ||
                item.status == UploadStatus.FAILED ||
                item.status == UploadStatus.RETRY_PENDING
            val startedAt = if (hasStarted) fileModAt + 71_000L else null
            val tokenReadyAt = if (hasStarted) fileModAt + 72_000L else null
            val folderReadyAt = if (hasStarted) fileModAt + 73_000L else null

            val recId = recordingDao.insert(
                RecordingEntity(
                    originalFilename = item.filename,
                    localFileReference = "content://media/external/audio/media/fake_${index + 1}",
                    fileSize = item.size,
                    fileFormat = item.filename.substringAfterLast('.', "m4a"),
                    detectedTimestamp = item.timestamp,
                    fileStatus = FileStatus.READY,
                    checksum = "fake_sha256_${index + 1}",
                    sourceType = SourceType.MEDIASTORE,
                    sourceKey = "mediastore_fake_${index + 1}",
                    fileModifiedAt = fileModAt,
                    detectedAt = detectedAt,
                    readyAt = readyAt
                )
            )

            uploadDao.insert(
                UploadEntity(
                    uploadId = UUID.randomUUID().toString(),
                    recordingId = recId,
                    googleDriveFileId = item.driveId,
                    uploadStatus = item.status,
                    uploadStartedAt = startedAt,
                    uploadCompletedAt = item.completedAt,
                    errorMessage = item.error,
                    bytesUploaded = item.bytesUploaded,
                    uploadEnqueuedAt = enqueuedAt,
                    tokenReadyAt = tokenReadyAt,
                    folderReadyAt = folderReadyAt
                )
            )
        }
    }

    private data class FakeSeedItem(
        val filename: String,
        val timestamp: Long,
        val size: Long,
        val status: UploadStatus,
        val completedAt: Long? = null,
        val driveId: String? = null,
        val error: String? = null,
        val bytesUploaded: Long = 0L
    )

}

internal fun RecordingWithUpload.toHistoryItemModel(): HistoryItemModel {
    val extension = recording.originalFilename.substringAfterLast('.', "m4a")
    val masked = "Recording_${recording.recordingId}.$extension"
    val hasChecksum = !recording.checksum.isNullOrBlank()
    val isDuplicateSkipped = recording.fileStatus == FileStatus.IGNORED &&
        hasChecksum &&
        recording.readyAt == null &&
        upload == null

    return HistoryItemModel(
        recordingId = recording.recordingId,
        uploadId = upload?.uploadId,
        originalFilename = recording.originalFilename,
        maskedFilename = masked,
        localUri = recording.localFileReference,
        fileSize = recording.fileSize,
        fileFormat = recording.fileFormat,
        detectedTimestamp = recording.detectedTimestamp,
        uploadStatus = upload?.uploadStatus ?: if (recording.fileStatus == FileStatus.READY) {
            UploadStatus.WAITING
        } else {
            UploadStatus.DETECTED
        },
        uploadCompletedAt = upload?.uploadCompletedAt,
        googleDriveFileId = upload?.googleDriveFileId,
        retryCount = upload?.retryCount ?: 0,
        errorMessage = upload?.errorMessage,
        sourceType = recording.sourceType,
        fileModifiedAt = recording.fileModifiedAt,
        detectedAt = recording.detectedAt,
        readyAt = recording.readyAt,
        uploadEnqueuedAt = upload?.uploadEnqueuedAt,
        uploadStartedAt = upload?.uploadStartedAt,
        tokenReadyAt = upload?.tokenReadyAt,
        folderReadyAt = upload?.folderReadyAt,
        nextRetryAt = upload?.nextRetryAt,
        lastFailureAt = upload?.lastFailureAt,
        fileStatus = recording.fileStatus,
        hasUploadRow = upload != null,
        lastChangedAt = recording.lastChangedAt,
        isDuplicateSkipped = isDuplicateSkipped,
        hasChecksum = hasChecksum
    )
}
