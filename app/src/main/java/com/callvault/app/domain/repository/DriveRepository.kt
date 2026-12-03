package com.callvault.app.domain.repository

import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult

interface DriveRepository {

    companion object {
        const val DRIVE_FOLDER_NAME = "Call Vault"
        const val MULTIPART_THRESHOLD_BYTES = 5L * 1024L * 1024L

        fun folderBrowseUrl(driveFolderId: String?): String =
            if (!driveFolderId.isNullOrBlank()) {
                "https://drive.google.com/drive/folders/$driveFolderId"
            } else {
                "https://drive.google.com/drive/u/0/my-drive"
            }
    }

    /**
     * Finds, migrates, or creates the dedicated [DRIVE_FOLDER_NAME] backup folder on Google Drive,
     * verifying any cached ID on Drive (used by startup legacy-folder migration).
     */
    suspend fun ensureBackupFolder(accessToken: String): Result<String>

    /**
     * Fast folder resolution for uploads: reuses cached DataStore folder ID without a Drive API
     * round-trip; only searches/creates on Drive when no folder ID is cached yet.
     */
    suspend fun getOrResolveBackupFolder(accessToken: String): Result<String> =
        ensureBackupFolder(accessToken)

    /**
     * Lazily re-verifies a cached folder ID after Drive returns 404, clearing stale cache and
     * recreating [DRIVE_FOLDER_NAME] if missing or trashed.
     */
    suspend fun invalidateAndRecreateBackupFolder(
        accessToken: String,
        staleFolderId: String? = null
    ): Result<String> = ensureBackupFolder(accessToken)

    /**
     * Checks if a file with the given name already exists in the backup folder.
     */
    suspend fun findFileByName(
        accessToken: String,
        folderId: String,
        filename: String
    ): Result<DriveFileMetadata?>

    /**
     * Uploads a file using single-request multipart upload (`uploadType=multipart`) for small files
     * (< 5 MB) or resumable chunked upload (`uploadType=resumable`) for >= 5 MB / existing sessions.
     */
    suspend fun uploadFile(
        accessToken: String,
        folderId: String,
        localFileReference: String,
        filename: String,
        mimeType: String,
        fileSize: Long,
        existingSessionUri: String? = null,
        onSessionInitiated: suspend (sessionUri: String) -> Unit = {},
        onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Result<DriveUploadResult> {
        return if (fileSize in 1 until MULTIPART_THRESHOLD_BYTES && existingSessionUri.isNullOrBlank()) {
            uploadFileMultipart(
                accessToken = accessToken,
                folderId = folderId,
                localFileReference = localFileReference,
                filename = filename,
                mimeType = mimeType,
                fileSize = fileSize,
                onProgress = onProgress
            )
        } else {
            uploadFileResumable(
                accessToken = accessToken,
                folderId = folderId,
                localFileReference = localFileReference,
                filename = filename,
                mimeType = mimeType,
                fileSize = fileSize,
                existingSessionUri = existingSessionUri,
                onSessionInitiated = onSessionInitiated,
                onProgress = onProgress
            )
        }
    }

    /**
     * Uploads a local recording file in a single `uploadType=multipart` HTTP request.
     */
    suspend fun uploadFileMultipart(
        accessToken: String,
        folderId: String,
        localFileReference: String,
        filename: String,
        mimeType: String,
        fileSize: Long,
        onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Result<DriveUploadResult>

    /**
     * Uploads a local recording file using the Google Drive resumable upload protocol.
     * Handles chunking (multiples of 256KB), session persistence, and status inquiry/resumption.
     */
    suspend fun uploadFileResumable(
        accessToken: String,
        folderId: String,
        localFileReference: String,
        filename: String,
        mimeType: String,
        fileSize: Long,
        existingSessionUri: String? = null,
        onSessionInitiated: suspend (sessionUri: String) -> Unit = {},
        onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Result<DriveUploadResult>
}
