package com.callvault.app.domain.source

import android.net.Uri
import androidx.core.net.toUri
import com.callvault.app.domain.model.AppSettings

/**
 * Immutable configuration representing the user's selected recordings folder.
 * Passed at call time to RecordingSource methods so workers and background services
 * never rely on mutable singleton state.
 */
data class FolderConfig(
    val folderUri: String? = null,
    val targetRelativePath: String? = null,
    val treeUri: Uri? = null,
    val lastScanTimestamp: Long = 0L,
    val lastSeenMaxMediaId: Long = 0L,
    val pendingMediaIds: Set<Long> = emptySet(),
    val knownSafDocumentIds: Set<String>? = null,
    val fullSweep: Boolean = false
) {
    companion object {
        fun fromSettings(settings: AppSettings): FolderConfig {
            return fromUriString(settings.selectedFolderUri).copy(
                lastScanTimestamp = settings.lastScanTimestamp,
                lastSeenMaxMediaId = settings.lastSeenMaxMediaId
            )
        }

        fun fromUriString(uriStr: String?): FolderConfig {
            if (uriStr.isNullOrBlank()) return FolderConfig()
            return if (uriStr.startsWith("content://")) {
                val parsedUri = try { uriStr.toUri() } catch (_: Exception) { null }
                val relPath = FolderMatcher.extractRelativePathFromSafUri(uriStr)
                FolderConfig(
                    folderUri = uriStr,
                    targetRelativePath = relPath,
                    treeUri = parsedUri
                )
            } else {
                FolderConfig(
                    folderUri = uriStr,
                    targetRelativePath = uriStr,
                    treeUri = null
                )
            }
        }
    }
}
