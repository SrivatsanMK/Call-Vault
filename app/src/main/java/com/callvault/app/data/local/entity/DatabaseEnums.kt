package com.callvault.app.data.local.entity

/**
 * File stabilization status of detected recording files before uploading.
 */
enum class FileStatus {
    DETECTED,
    STABILIZING,
    READY,
    IGNORED
}

/**
 * Storage source type where the recording was located.
 */
enum class SourceType {
    MEDIASTORE,
    SAF
}

/**
 * Cloud upload pipeline status.
 */
enum class UploadStatus(val displayName: String) {
    DETECTED("Detected"),
    WAITING("Waiting"),
    UPLOADING("Uploading"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    RETRY_PENDING("Retry Pending");

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED

    val isPendingOrActive: Boolean
        get() = this == DETECTED || this == WAITING || this == UPLOADING || this == RETRY_PENDING
}
