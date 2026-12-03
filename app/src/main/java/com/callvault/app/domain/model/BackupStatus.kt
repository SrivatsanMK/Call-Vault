package com.callvault.app.domain.model

/**
 * Domain representation of backup states for call recordings.
 *
 * Each status requires an explicit icon and label pairing according to CallVault design rules:
 * - Detected: blue / search
 * - Waiting: amber / hourglass
 * - Uploading: blue / cloud-upload (animated)
 * - Completed: teal / check-circle
 * - Failed: red / error
 * - Retry Pending: amber / refresh
 */
enum class BackupStatus(val displayName: String) {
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
