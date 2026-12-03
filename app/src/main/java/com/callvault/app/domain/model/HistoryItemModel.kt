package com.callvault.app.domain.model

import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadStatus

data class HistoryItemModel(
    val recordingId: Long,
    val uploadId: String?,
    val originalFilename: String,
    val maskedFilename: String,
    val localUri: String,
    val fileSize: Long,
    val fileFormat: String,
    val detectedTimestamp: Long,
    val uploadStatus: UploadStatus,
    val uploadCompletedAt: Long?,
    val googleDriveFileId: String?,
    val retryCount: Int,
    val errorMessage: String?,
    val sourceType: SourceType? = null,
    val fileModifiedAt: Long? = null,
    val detectedAt: Long? = null,
    val readyAt: Long? = null,
    val uploadEnqueuedAt: Long? = null,
    val uploadStartedAt: Long? = null,
    val tokenReadyAt: Long? = null,
    val folderReadyAt: Long? = null,
    val nextRetryAt: Long? = null,
    val lastFailureAt: Long? = null,
    val fileStatus: FileStatus = FileStatus.READY,
    val hasUploadRow: Boolean = uploadId != null,
    val lastChangedAt: Long? = null,
    val isDuplicateSkipped: Boolean = false,
    val hasChecksum: Boolean = true
)
