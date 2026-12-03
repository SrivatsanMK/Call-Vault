package com.callvault.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Represents a local call recording file detected by CallVault.
 *
 * Indexed on sourceKey to ensure idempotent detection across restarts and scans.
 */
@Entity(
    tableName = "recordings",
    indices = [
        Index(value = ["sourceKey"], unique = true),
        Index(value = ["detectedTimestamp"])
    ]
)
data class RecordingEntity(
    @PrimaryKey(autoGenerate = true)
    val recordingId: Long = 0,
    val originalFilename: String,
    val localFileReference: String, // String: content URI
    val fileSize: Long,
    val fileFormat: String,
    val detectedTimestamp: Long,
    val fileStatus: FileStatus,
    val checksum: String? = null,
    val sourceType: SourceType,
    val sourceKey: String, // Stable identity (e.g. MediaStore ID + size + dateModified, or SAF document ID)
    val fileModifiedAt: Long? = null,
    val detectedAt: Long? = null,
    val readyAt: Long? = null,
    val lastChangedAt: Long? = null,
    val unchangedAttemptCount: Int = 0
)
