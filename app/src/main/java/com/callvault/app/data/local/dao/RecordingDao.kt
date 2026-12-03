package com.callvault.app.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordingDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(recording: RecordingEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(recording: RecordingEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(recordings: List<RecordingEntity>): List<Long>

    @Update
    suspend fun update(recording: RecordingEntity)

    @Query("UPDATE recordings SET fileStatus = :status WHERE recordingId = :recordingId")
    suspend fun updateFileStatus(recordingId: Long, status: FileStatus)

    @Query("UPDATE recordings SET fileStatus = :status, checksum = :checksum WHERE recordingId = :recordingId")
    suspend fun updateStatusAndChecksum(recordingId: Long, status: FileStatus, checksum: String)

    @Query("UPDATE recordings SET fileStatus = :status, checksum = :checksum, readyAt = COALESCE(readyAt, :readyAt) WHERE recordingId = :recordingId")
    suspend fun updateStatusChecksumAndReadyAt(recordingId: Long, status: FileStatus, checksum: String, readyAt: Long)

    @Query("SELECT * FROM recordings WHERE recordingId = :recordingId LIMIT 1")
    fun getRecordingById(recordingId: Long): Flow<RecordingEntity?>

    @Query("SELECT * FROM recordings WHERE recordingId = :recordingId LIMIT 1")
    suspend fun getRecordingByIdDirect(recordingId: Long): RecordingEntity?

    @Query("SELECT * FROM recordings WHERE sourceKey = :sourceKey LIMIT 1")
    suspend fun getRecordingBySourceKey(sourceKey: String): RecordingEntity?

    @Query("SELECT * FROM recordings WHERE fileStatus = :status ORDER BY detectedTimestamp ASC")
    fun getRecordingsByStatus(status: FileStatus): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings WHERE fileStatus IN ('DETECTED', 'STABILIZING') ORDER BY detectedTimestamp ASC")
    suspend fun getStuckOrStabilizingRecordings(): List<RecordingEntity>

    @Query("SELECT COUNT(*) FROM recordings WHERE detectedTimestamp < :timestamp")
    suspend fun countRecordingsOlderThan(timestamp: Long): Int

    @Query("""
        SELECT COUNT(*) FROM recordings
        WHERE fileStatus = 'IGNORED'
          AND checksum IS NULL
          AND readyAt IS NULL
          AND detectedTimestamp < :firstEnabledTs
    """)
    fun observePreSetupSkippedCount(firstEnabledTs: Long): Flow<Int>

    @Query("""
        SELECT * FROM recordings
        WHERE fileStatus = 'IGNORED'
          AND checksum IS NULL
          AND readyAt IS NULL
          AND detectedTimestamp < :firstEnabledTs
        ORDER BY detectedTimestamp DESC
    """)
    suspend fun getPreSetupSkippedRecordings(firstEnabledTs: Long): List<RecordingEntity>

    @Query("""
        SELECT r.* FROM recordings r
        INNER JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.detectedTimestamp < :firstEnabledTs
          AND r.fileStatus = 'READY'
          AND u.uploadStatus IN ('WAITING', 'RETRY_PENDING')
          AND u.retryCount = 0
          AND u.uploadStartedAt IS NULL
    """)
    suspend fun getUnstartedPreSetupQueuedRecordings(firstEnabledTs: Long): List<RecordingEntity>

    @Query("SELECT * FROM recordings ORDER BY detectedTimestamp DESC")
    fun getAllRecordings(): Flow<List<RecordingEntity>>

    @Query("SELECT sourceKey FROM recordings")
    suspend fun getAllSourceKeys(): List<String>

    @Query("""
        SELECT r.* FROM recordings r
        LEFT JOIN uploads u ON r.recordingId = u.recordingId
        WHERE r.fileStatus = 'READY'
          AND u.uploadId IS NULL
        ORDER BY r.detectedTimestamp ASC
    """)
    suspend fun getReadyRecordingsWithoutUpload(): List<RecordingEntity>

    @Delete
    suspend fun delete(recording: RecordingEntity)

    @Query("DELETE FROM recordings")
    suspend fun deleteAll()
}
