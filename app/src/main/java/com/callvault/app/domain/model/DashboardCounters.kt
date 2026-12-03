package com.callvault.app.domain.model

data class DashboardCounters(
    val totalRecordings: Int = 0,
    val uploadedCount: Int = 0,
    val pendingCount: Int = 0,
    val failedCount: Int = 0,
    val uploadedTotalBytes: Long = 0L,
    val lastSuccessfulBackupTimestamp: Long? = null
) {
    val activeTotal: Int
        get() = uploadedCount + pendingCount + failedCount

    val backupPercentage: Float
        get() = if (activeTotal > 0) {
            (uploadedCount.toFloat() / activeTotal.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }

    val isAllProtected: Boolean
        get() = pendingCount == 0 && failedCount == 0
}

data class ActiveUploadProgress(
    val recordingId: Long,
    val uploadId: String,
    val originalFilename: String,
    val maskedFilename: String,
    val fileSize: Long,
    val bytesUploaded: Long
) {
    val progressFraction: Float?
        get() = if (fileSize > 0L && bytesUploaded > 0L) {
            (bytesUploaded.toFloat() / fileSize.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }

    val progressPercent: Int?
        get() = progressFraction?.let { fraction ->
            ((fraction * 100f).toInt()).coerceIn(1, 99)
        }
}
