package com.callvault.app.domain.model

data class DriveUploadResult(
    val googleDriveFileId: String,
    val finalFilename: String,
    val size: Long,
    val md5Checksum: String? = null
)

data class DriveFileMetadata(
    val id: String,
    val name: String,
    val size: Long = 0L,
    val md5Checksum: String? = null
)
