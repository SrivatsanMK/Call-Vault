package com.callvault.app.domain.source

import com.callvault.app.data.local.entity.SourceType

/**
 * Representation of a recording file discovered in storage during a scan.
 */
data class DiscoveredRecording(
    val sourceKey: String,
    val originalFilename: String,
    val contentUri: String,
    val fileSize: Long,
    val fileFormat: String,
    val detectedTimestamp: Long,
    val sourceType: SourceType,
    val isPending: Boolean = false
)

/**
 * Status of folder access permission and availability.
 */
enum class AccessState(val displayName: String) {
    OK("Accessible"),
    PERMISSION_REVOKED("Permission Revoked"),
    FOLDER_MISSING("Folder Missing or Deleted"),
    NO_PERMISSION("No Permission Granted");

    val isUsable: Boolean
        get() = this == OK
}

/**
 * Folder detected automatically from storage that contains verified call recordings.
 */
data class CandidateFolder(
    val displayName: String,
    val relativePath: String,
    val fileCount: Int,
    val latestFileTimestamp: Long,
    val isRecommended: Boolean = false,
    val safTreeUri: String? = null
)
