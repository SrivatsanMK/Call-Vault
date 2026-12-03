package com.callvault.app.data.local.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface UploadDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(upload: UploadEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(upload: UploadEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(uploads: List<UploadEntity>)

    @Update
    suspend fun update(upload: UploadEntity)

    @Query("SELECT * FROM uploads WHERE uploadId = :uploadId LIMIT 1")
    fun getUploadById(uploadId: String): Flow<UploadEntity?>

    @Query("SELECT * FROM uploads WHERE uploadId = :uploadId LIMIT 1")
    suspend fun getUploadByIdSync(uploadId: String): UploadEntity?

    @Query("UPDATE uploads SET uploadStatus = :status, bytesUploaded = :bytesUploaded, uploadStartedAt = :startedAt WHERE uploadId = :uploadId")
    suspend fun updateUploadProgress(uploadId: String, status: UploadStatus, bytesUploaded: Long, startedAt: Long)

    @Query("""
        UPDATE uploads
        SET uploadStatus = 'UPLOADING',
            bytesUploaded = MAX(bytesUploaded, :bytesUploaded),
            uploadStartedAt = COALESCE(uploadStartedAt, :startedAt)
        WHERE uploadId = :uploadId
          AND uploadStatus IN ('WAITING', 'RETRY_PENDING')
    """)
    suspend fun markUploadingIfStillPending(uploadId: String, bytesUploaded: Long, startedAt: Long): Int

    @Query("UPDATE uploads SET resumableSessionUri = :sessionUri WHERE uploadId = :uploadId")
    suspend fun updateResumableSession(uploadId: String, sessionUri: String)

    @Query("UPDATE uploads SET bytesUploaded = :bytesUploaded WHERE uploadId = :uploadId")
    suspend fun updateBytesUploaded(uploadId: String, bytesUploaded: Long)

    @Query("UPDATE uploads SET uploadStatus = :status, nextRetryAt = CASE WHEN :status = 'WAITING' THEN NULL ELSE nextRetryAt END WHERE uploadId = :uploadId")
    suspend fun updateUploadStatus(uploadId: String, status: UploadStatus)

    @Query("""
        UPDATE uploads
        SET uploadStatus = 'RETRY_PENDING',
            retryCount = retryCount + 1,
            lastFailureAt = :lastFailureAt,
            nextRetryAt = :nextRetryAt,
            errorMessage = :errorMessage
        WHERE uploadId = :uploadId
    """)
    suspend fun scheduleRetry(
        uploadId: String,
        lastFailureAt: Long,
        nextRetryAt: Long,
        errorMessage: String
    )

    @Query("UPDATE uploads SET nextRetryAt = :nextRetryAt WHERE uploadId = :uploadId")
    suspend fun updateRetryNextAttemptAt(uploadId: String, nextRetryAt: Long)

    @Query("UPDATE uploads SET uploadStatus = 'COMPLETED', googleDriveFileId = :googleDriveFileId, uploadCompletedAt = :completedAt, errorMessage = NULL, nextRetryAt = NULL WHERE uploadId = :uploadId")
    suspend fun markCompleted(uploadId: String, googleDriveFileId: String, completedAt: Long)

    @Query("UPDATE uploads SET uploadEnqueuedAt = COALESCE(uploadEnqueuedAt, :enqueuedAt) WHERE recordingId = :recordingId")
    suspend fun markUploadEnqueuedIfNull(recordingId: Long, enqueuedAt: Long)

    @Query("UPDATE uploads SET uploadStartedAt = COALESCE(uploadStartedAt, :startedAt) WHERE uploadId = :uploadId")
    suspend fun markUploadStartedIfNull(uploadId: String, startedAt: Long)

    @Query("UPDATE uploads SET tokenReadyAt = COALESCE(tokenReadyAt, :tokenReadyAt) WHERE uploadId = :uploadId")
    suspend fun markTokenReadyIfNull(uploadId: String, tokenReadyAt: Long)

    @Query("UPDATE uploads SET folderReadyAt = COALESCE(folderReadyAt, :folderReadyAt) WHERE uploadId = :uploadId")
    suspend fun markFolderReadyIfNull(uploadId: String, folderReadyAt: Long)

    @Transaction
    @Query("""
        SELECT u.* FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE r.fileStatus = 'READY'
          AND (
              u.uploadStatus = 'WAITING'
              OR (u.uploadStatus = 'RETRY_PENDING' AND (u.nextRetryAt IS NULL OR u.nextRetryAt <= :now))
          )
        ORDER BY
            CASE WHEN u.retryCount = 0 THEN 0 ELSE 1 END ASC,
            CASE WHEN u.retryCount = 0 THEN r.detectedTimestamp ELSE COALESCE(u.nextRetryAt, 0) END ASC,
            r.detectedTimestamp ASC
        LIMIT 1
    """)
    suspend fun getNextPendingUpload(now: Long): UploadEntity?

    @Transaction
    @Query("""
        SELECT u.* FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE r.fileStatus = 'READY'
          AND u.uploadId NOT IN (:excludedUploadIds)
          AND (
              u.uploadStatus = 'WAITING'
              OR (u.uploadStatus = 'RETRY_PENDING' AND (u.nextRetryAt IS NULL OR u.nextRetryAt <= :now))
          )
        ORDER BY
            CASE WHEN u.retryCount = 0 THEN 0 ELSE 1 END ASC,
            CASE WHEN u.retryCount = 0 THEN r.detectedTimestamp ELSE COALESCE(u.nextRetryAt, 0) END ASC,
            r.detectedTimestamp ASC
        LIMIT 1
    """)
    suspend fun getNextPendingUploadExcluding(now: Long, excludedUploadIds: List<String>): UploadEntity?

    @Transaction
    @Query("""
        SELECT u.* FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE r.fileStatus = 'READY'
          AND (
              u.uploadStatus = 'WAITING'
              OR (u.uploadStatus = 'RETRY_PENDING' AND (u.nextRetryAt IS NULL OR u.nextRetryAt <= :now))
          )
          AND (
              CASE
                  WHEN u.uploadStatus = 'RETRY_PENDING' AND u.nextRetryAt IS NOT NULL THEN u.nextRetryAt
                  ELSE COALESCE(u.uploadEnqueuedAt, r.readyAt, r.detectedTimestamp)
              END
          ) > 0
        ORDER BY
            CASE
                WHEN u.uploadStatus = 'RETRY_PENDING' AND u.nextRetryAt IS NOT NULL THEN u.nextRetryAt
                ELSE COALESCE(u.uploadEnqueuedAt, r.readyAt, r.detectedTimestamp)
            END ASC
        LIMIT 1
    """)
    suspend fun getOldestEligiblePendingUpload(now: Long): UploadEntity?

    @Query("""
        SELECT COUNT(*) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus IN ('WAITING', 'RETRY_PENDING')
          AND r.fileStatus = 'READY'
    """)
    suspend fun getPendingUploadsCount(): Int

    @Query("""
        SELECT COUNT(*) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE r.fileStatus = 'READY'
          AND (
              u.uploadStatus = 'WAITING'
              OR (u.uploadStatus = 'RETRY_PENDING' AND (u.nextRetryAt IS NULL OR u.nextRetryAt <= :now))
          )
    """)
    suspend fun getDuePendingUploadsCount(now: Long): Int

    @Query("""
        SELECT MIN(u.nextRetryAt) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus = 'RETRY_PENDING'
          AND u.nextRetryAt IS NOT NULL
          AND r.fileStatus = 'READY'
    """)
    suspend fun getMinNextRetryAt(): Long?

    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM uploads u
            INNER JOIN recordings r ON u.recordingId = r.recordingId
            WHERE u.uploadStatus = 'RETRY_PENDING'
              AND (u.nextRetryAt IS NULL OR u.nextRetryAt <= :now)
              AND r.fileStatus = 'READY'
        )
    """)
    suspend fun hasDueRetryPending(now: Long): Boolean

    @Query("SELECT * FROM uploads WHERE uploadStatus = 'RETRY_PENDING'")
    suspend fun getRetryPendingUploads(): List<UploadEntity>

    @Query("""
        UPDATE uploads 
        SET uploadStatus = 'WAITING', nextRetryAt = NULL 
        WHERE uploadStatus = 'UPLOADING' 
          AND uploadStartedAt IS NOT NULL 
          AND uploadStartedAt < :cutoffTimestamp
    """)
    suspend fun resetStuckUploads(cutoffTimestamp: Long): Int

    @Query("""
        UPDATE uploads
        SET uploadStatus = :status,
            errorMessage = :errorMessage,
            nextRetryAt = CASE WHEN :status = 'WAITING' THEN NULL ELSE nextRetryAt END
        WHERE uploadId = :uploadId
    """)
    suspend fun updateStatusAndErrorWithoutIncrementingRetry(uploadId: String, status: UploadStatus, errorMessage: String?)

    @Query("UPDATE uploads SET uploadStatus = 'FAILED', errorMessage = :errorMessage, nextRetryAt = NULL WHERE uploadId = :uploadId")
    suspend fun markFailedWithFinalError(uploadId: String, errorMessage: String)

    @Query("UPDATE uploads SET uploadStatus = 'FAILED', errorMessage = :errorMessage, lastFailureAt = :lastFailureAt, nextRetryAt = NULL WHERE uploadId = :uploadId")
    suspend fun markFailedWithFailureTimestamp(uploadId: String, errorMessage: String, lastFailureAt: Long)

    @Query("SELECT * FROM uploads WHERE recordingId = :recordingId LIMIT 1")
    suspend fun getUploadByRecordingId(recordingId: Long): UploadEntity?

    @Query("SELECT * FROM uploads WHERE uploadStatus = :status")
    fun getUploadsByStatus(status: UploadStatus): Flow<List<UploadEntity>>

    @Query("""
        SELECT COUNT(*) FROM recordings r 
        INNER JOIN uploads u ON r.recordingId = u.recordingId 
        WHERE r.checksum = :checksum AND u.uploadStatus = 'COMPLETED'
    """)
    suspend fun countCompletedUploadsWithChecksum(checksum: String): Int

    // Dashboard metrics Flow queries
    @Query("SELECT COUNT(*) FROM recordings WHERE fileStatus != 'IGNORED'")
    fun getTotalRecordingsCount(): Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus = 'COMPLETED'
          AND r.fileStatus != 'IGNORED'
    """)
    fun getUploadedCount(): Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus != 'IGNORED'
          AND (
              u.uploadStatus IN ('DETECTED', 'WAITING', 'UPLOADING', 'RETRY_PENDING')
              OR (u.uploadId IS NULL AND r.fileStatus IN ('DETECTED', 'READY', 'STABILIZING'))
          )
    """)
    fun getPendingCount(): Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus = 'FAILED'
          AND r.fileStatus != 'IGNORED'
    """)
    fun getFailedCount(): Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus = 'COMPLETED'
          AND r.fileStatus != 'IGNORED'
          AND (:minTimestamp <= 0 OR r.detectedTimestamp >= :minTimestamp)
    """)
    fun getUploadedCountSince(minTimestamp: Long): Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus != 'IGNORED'
          AND (:minTimestamp <= 0 OR r.detectedTimestamp >= :minTimestamp)
          AND (
              u.uploadStatus IN ('DETECTED', 'WAITING', 'UPLOADING', 'RETRY_PENDING')
              OR (u.uploadId IS NULL AND r.fileStatus IN ('DETECTED', 'READY', 'STABILIZING'))
          )
    """)
    fun getPendingCountSince(minTimestamp: Long): Flow<Int>

    @Query("""
        SELECT COUNT(*) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus = 'FAILED'
          AND r.fileStatus != 'IGNORED'
          AND (:minTimestamp <= 0 OR r.detectedTimestamp >= :minTimestamp)
    """)
    fun getFailedCountSince(minTimestamp: Long): Flow<Int>

    @Query("""
        SELECT MAX(u.uploadCompletedAt) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus = 'COMPLETED'
          AND r.fileStatus != 'IGNORED'
    """)
    fun getLastSuccessfulBackupTimestamp(): Flow<Long?>

    @Query("""
        SELECT MAX(u.uploadCompletedAt) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus = 'COMPLETED'
          AND r.fileStatus != 'IGNORED'
          AND (:minTimestamp <= 0 OR r.detectedTimestamp >= :minTimestamp)
    """)
    fun getLastSuccessfulBackupTimestampSince(minTimestamp: Long): Flow<Long?>

    @Query("""
        SELECT COALESCE(SUM(r.fileSize), 0) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus = 'COMPLETED'
          AND r.fileStatus != 'IGNORED'
          AND (:minTimestamp <= 0 OR r.detectedTimestamp >= :minTimestamp)
    """)
    fun getUploadedTotalBytesSince(minTimestamp: Long): Flow<Long>

    @Transaction
    @Query("""
        SELECT r.* FROM recordings r
        INNER JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus != 'IGNORED'
          AND u.uploadStatus = 'UPLOADING'
        ORDER BY COALESCE(u.uploadStartedAt, r.detectedTimestamp) DESC
        LIMIT 1
    """)
    fun getActiveUploading(): Flow<RecordingWithUpload?>

    @Transaction
    @Query("""
        SELECT r.* FROM recordings r
        INNER JOIN uploads u ON r.recordingId = u.recordingId
        WHERE u.uploadStatus = 'COMPLETED'
          AND r.fileStatus != 'IGNORED'
          AND (:minTimestamp <= 0 OR r.detectedTimestamp >= :minTimestamp)
        ORDER BY COALESCE(u.uploadCompletedAt, r.detectedTimestamp) DESC
        LIMIT :limit
    """)
    fun getRecentCompletedBackups(minTimestamp: Long, limit: Int = 3): Flow<List<RecordingWithUpload>>

    // History queries with relations
    @Transaction
    @Query("""
        SELECT r.* FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus != 'IGNORED'
          AND (u.uploadId IS NOT NULL OR r.fileStatus IN ('DETECTED', 'READY', 'STABILIZING'))
        ORDER BY r.detectedTimestamp DESC, r.recordingId DESC
    """)
    fun getPagedHistory(): PagingSource<Int, RecordingWithUpload>

    @Transaction
    @Query("""
        SELECT r.* FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus != 'IGNORED'
          AND (
              (:status = 'WAITING' AND (
                  u.uploadStatus IN ('DETECTED', 'WAITING', 'UPLOADING', 'RETRY_PENDING')
                  OR (u.uploadId IS NULL AND r.fileStatus IN ('DETECTED', 'READY', 'STABILIZING'))
              ))
              OR (:status != 'WAITING' AND u.uploadStatus = :status)
          )
        ORDER BY r.detectedTimestamp DESC, r.recordingId DESC
    """)
    fun getPagedHistoryFiltered(status: UploadStatus): PagingSource<Int, RecordingWithUpload>

    @Transaction
    @Query("SELECT * FROM recordings ORDER BY detectedTimestamp DESC, recordingId DESC")
    fun getAllHistory(): Flow<List<RecordingWithUpload>>

    @Query("""
        UPDATE uploads 
        SET uploadStatus = 'RETRY_PENDING', errorMessage = NULL, retryCount = 0, nextRetryAt = NULL, lastFailureAt = NULL 
        WHERE uploadId = :uploadId
          AND uploadStatus NOT IN ('COMPLETED', 'UPLOADING')
    """)
    suspend fun retryUpload(uploadId: String)

    @Query("""
        UPDATE uploads 
        SET uploadStatus = 'RETRY_PENDING', errorMessage = NULL, retryCount = 0, nextRetryAt = NULL, lastFailureAt = NULL 
        WHERE uploadStatus = 'FAILED'
          AND recordingId IN (SELECT recordingId FROM recordings WHERE fileStatus != 'IGNORED')
    """)
    suspend fun retryAllFailed(): Int

    @Transaction
    @Query("""
        SELECT r.* FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus != 'IGNORED'
          AND (u.uploadId IS NOT NULL OR r.fileStatus IN ('DETECTED', 'READY', 'STABILIZING'))
          AND (
              :status IS NULL
              OR (:status = 'WAITING' AND (
                  u.uploadStatus IN ('DETECTED', 'WAITING', 'UPLOADING', 'RETRY_PENDING')
                  OR (u.uploadId IS NULL AND r.fileStatus IN ('DETECTED', 'READY', 'STABILIZING'))
              ))
              OR (:status != 'WAITING' AND u.uploadStatus = :status)
          )
          AND (:startDate IS NULL OR r.detectedTimestamp >= :startDate)
          AND (:endDate IS NULL OR r.detectedTimestamp <= :endDate)
        ORDER BY r.detectedTimestamp DESC, r.recordingId DESC
    """)
    fun getPagedHistoryWithFilters(
        status: UploadStatus?,
        startDate: Long?,
        endDate: Long?
    ): PagingSource<Int, RecordingWithUpload>

    @Query("SELECT COUNT(*) FROM recordings WHERE fileStatus = 'IGNORED'")
    fun getSkippedCount(): Flow<Int>

    @Transaction
    @Query("""
        SELECT r.* FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus = 'IGNORED'
          AND (:startDate IS NULL OR r.detectedTimestamp >= :startDate)
          AND (:endDate IS NULL OR r.detectedTimestamp <= :endDate)
        ORDER BY r.detectedTimestamp DESC, r.recordingId DESC
    """)
    fun getPagedSkippedHistory(
        startDate: Long?,
        endDate: Long?
    ): PagingSource<Int, RecordingWithUpload>

    @Query("DELETE FROM uploads WHERE recordingId = :recordingId")
    suspend fun deleteByRecordingId(recordingId: Long)

    @Query("DELETE FROM uploads")
    suspend fun deleteAll()
}
