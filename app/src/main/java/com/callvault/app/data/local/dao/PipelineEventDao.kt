package com.callvault.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.UploadStatus
import kotlinx.coroutines.flow.Flow

data class PendingQueueCandidate(
    val recordingId: Long,
    val uploadStatus: UploadStatus,
    val nextRetryAt: Long?,
    val retryCount: Int,
    val uploadEnqueuedAt: Long?,
    val readyAt: Long?,
    val detectedTimestamp: Long
)

@Dao
interface PipelineEventDao {

    @Insert
    suspend fun insert(event: PipelineEventEntity): Long

    @Query("DELETE FROM pipeline_events WHERE timestamp < :cutoffTimestamp")
    suspend fun deleteOlderThan(cutoffTimestamp: Long): Int

    @Query("""
        DELETE FROM pipeline_events
        WHERE id NOT IN (
            SELECT id FROM pipeline_events
            ORDER BY timestamp DESC, id DESC
            LIMIT :maxRows
        )
    """)
    suspend fun trimToMaxRows(maxRows: Int): Int

    @Transaction
    suspend fun insertAndPrune(
        event: PipelineEventEntity,
        cutoffTimestamp: Long,
        maxRows: Int
    ): Long {
        val insertedId = insert(event)
        deleteOlderThan(cutoffTimestamp)
        trimToMaxRows(maxRows)
        return insertedId
    }

    @Query("SELECT * FROM pipeline_events ORDER BY timestamp DESC, id DESC LIMIT :limit")
    fun observeRecentEvents(limit: Int = 100): Flow<List<PipelineEventEntity>>

    @Query("SELECT * FROM pipeline_events ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getRecentEventsSync(limit: Int = 100): List<PipelineEventEntity>

    @Query("SELECT * FROM pipeline_events WHERE recordingId = :recordingId ORDER BY timestamp DESC, id DESC")
    fun observeEventsForRecording(recordingId: Long): Flow<List<PipelineEventEntity>>

    @Query("SELECT * FROM pipeline_events WHERE recordingId = :recordingId ORDER BY timestamp ASC, id ASC")
    suspend fun getEventsForRecordingChronological(recordingId: Long): List<PipelineEventEntity>

    @Query("""
        SELECT MAX(timestamp) FROM pipeline_events
        WHERE reasonCode IN ('TRIGGER_FIRED', 'TRIGGER_SKIPPED_UNRELATED', 'TRIGGER_FALLBACK_SCAN')
    """)
    fun observeLastTriggerTimestamp(): Flow<Long?>

    @Query("""
        SELECT MAX(timestamp) FROM pipeline_events
        WHERE stage IN ('TRIGGER', 'SCAN', 'WORKER', 'UPLOAD')
    """)
    suspend fun getLastBackgroundActivityTimestamp(): Long?

    @Query("SELECT COUNT(*) FROM pipeline_events")
    suspend fun getCount(): Int

    @Query("DELETE FROM pipeline_events")
    suspend fun deleteAll()

    // Cross-table read-only diagnostic queries (kept off UploadDao/RecordingDao to preserve test doubles)
    @Transaction
    @Query("SELECT * FROM recordings ORDER BY detectedTimestamp DESC LIMIT :limit")
    fun observeLatestRecordingsWithUpload(limit: Int = 50): Flow<List<RecordingWithUpload>>

    @Query("""
        SELECT COUNT(*) FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus != 'IGNORED'
          AND (
              u.uploadStatus IN ('DETECTED', 'WAITING', 'UPLOADING', 'RETRY_PENDING')
              OR (u.uploadId IS NULL AND r.fileStatus IN ('DETECTED', 'READY', 'STABILIZING'))
          )
    """)
    fun observePendingCount(): Flow<Int>

    @Query("""
        SELECT MIN(r.detectedTimestamp) FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus != 'IGNORED'
          AND (
              u.uploadStatus IN ('DETECTED', 'WAITING', 'UPLOADING', 'RETRY_PENDING')
              OR (u.uploadId IS NULL AND r.fileStatus IN ('DETECTED', 'READY', 'STABILIZING'))
          )
    """)
    fun observeOldestPendingDetectedAt(): Flow<Long?>

    @Query("""
        SELECT MAX(u.uploadCompletedAt) FROM uploads u
        INNER JOIN recordings r ON u.recordingId = r.recordingId
        WHERE u.uploadStatus = 'COMPLETED'
          AND r.fileStatus != 'IGNORED'
    """)
    fun observeLastSuccessfulUploadTimestamp(): Flow<Long?>

    @Query("""
        SELECT MIN(
            CASE
                WHEN u.uploadStatus = 'RETRY_PENDING' THEN COALESCE(u.nextRetryAt, u.lastFailureAt, u.uploadEnqueuedAt, r.readyAt, r.detectedTimestamp)
                ELSE COALESCE(u.uploadEnqueuedAt, r.readyAt, r.detectedTimestamp)
            END
        )
        FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus = 'READY'
          AND (
              u.uploadId IS NULL
              OR u.uploadStatus = 'WAITING'
              OR (u.uploadStatus = 'RETRY_PENDING' AND (u.nextRetryAt IS NULL OR u.nextRetryAt <= :now))
          )
    """)
    suspend fun getOldestReadyPendingEligibleTimestamp(now: Long): Long?

    @Transaction
    @Query("SELECT * FROM recordings WHERE recordingId = :recordingId LIMIT 1")
    fun observeRecordingWithUploadById(recordingId: Long): Flow<RecordingWithUpload?>

    @Query("""
        SELECT r.recordingId FROM recordings r
        INNER JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus != 'IGNORED'
          AND u.uploadStatus = 'UPLOADING'
        ORDER BY COALESCE(u.uploadStartedAt, r.detectedTimestamp) DESC, r.recordingId DESC
        LIMIT 1
    """)
    fun observeActiveUploadingRecordingId(): Flow<Long?>

    @Query("""
        SELECT r.recordingId,
               COALESCE(u.uploadStatus, 'WAITING') AS uploadStatus,
               u.nextRetryAt,
               COALESCE(u.retryCount, 0) AS retryCount,
               u.uploadEnqueuedAt,
               r.readyAt,
               r.detectedTimestamp
        FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus = 'READY'
          AND (
              u.uploadId IS NULL
              OR u.uploadStatus IN ('WAITING', 'RETRY_PENDING')
          )
    """)
    fun observePendingQueueCandidates(): Flow<List<PendingQueueCandidate>>
}
