package com.callvault.app.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * Tracks the Google Drive upload lifecycle for a specific RecordingEntity.
 * Foreign key cascade delete guarantees cleanup when a recording is deleted.
 *
 * Bug-4 fix: added a UNIQUE index on recordingId so that StabilityChecker's
 *   uploadDao.insertIgnore() is truly idempotent — a second insert for the same
 *   recording silently no-ops instead of creating a duplicate upload row.
 */
@Entity(
    tableName = "uploads",
    foreignKeys = [
        ForeignKey(
            entity = RecordingEntity::class,
            parentColumns = ["recordingId"],
            childColumns = ["recordingId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["recordingId"], unique = true),  // Bug-4: unique so insertIgnore is idempotent
        Index(value = ["uploadStatus"]),
        Index(value = ["uploadCompletedAt"])
    ]
)
data class UploadEntity(
    @PrimaryKey
    val uploadId: String = UUID.randomUUID().toString(),
    val recordingId: Long,
    val googleDriveFileId: String? = null,
    val uploadStatus: UploadStatus,
    val uploadStartedAt: Long? = null,
    val uploadCompletedAt: Long? = null,
    val retryCount: Int = 0,
    val errorMessage: String? = null,
    val resumableSessionUri: String? = null,
    val bytesUploaded: Long = 0L,
    val uploadEnqueuedAt: Long? = null,
    val tokenReadyAt: Long? = null,
    val folderReadyAt: Long? = null,
    val nextRetryAt: Long? = null,
    val lastFailureAt: Long? = null
)
