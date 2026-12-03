package com.callvault.app.domain.model

import com.callvault.app.domain.repository.DriveRepository

/**
 * Domain-level typed errors for Google Drive REST API operations.
 * Provides user-facing messages for banners/snackbars and technical details
 * for troubleshooting and detail sheets.
 */
sealed class DriveError(
    val userMessage: String,
    val technicalDetails: String,
    cause: Throwable? = null
) : Exception(userMessage, cause) {

    data class NetworkError(
        val causeThrowable: Throwable
    ) : DriveError(
        userMessage = "Network error. Please check your internet connection.",
        technicalDetails = causeThrowable.localizedMessage ?: "Unknown network failure",
        cause = causeThrowable
    )

    data class AuthExpired(
        val details: String = "Google Drive authorization expired or revoked."
    ) : DriveError(
        userMessage = "Google Drive connection expired. Tap to reconnect.",
        technicalDetails = details
    )

    data class QuotaExceeded(
        val details: String = "Google Drive storage quota exceeded."
    ) : DriveError(
        userMessage = "Your Google Drive storage is full. Please free up space to continue.",
        technicalDetails = details
    )

    data class RateLimited(
        val retryAfterSeconds: Long? = null,
        val details: String = "Google Drive API rate limit reached."
    ) : DriveError(
        userMessage = "Upload rate limit reached. Backing off before retrying.",
        technicalDetails = details
    )

    data class ServerError(
        val code: Int,
        val details: String,
        val causeThrowable: Throwable? = null
    ) : DriveError(
        userMessage = "Google Drive encountered a temporary server error ($code). Will retry later.",
        technicalDetails = "HTTP $code: $details",
        cause = causeThrowable
    )

    data class FileUnreadable(
        val details: String
    ) : DriveError(
        userMessage = "Recording file was deleted or is unreadable.",
        technicalDetails = details
    )

    data class BadRequest(
        val code: Int = 400,
        val details: String
    ) : DriveError(
        userMessage = "Upload request was rejected (HTTP $code).",
        technicalDetails = "HTTP $code: $details"
    )

    data class FolderMissing(
        val folderId: String
    ) : DriveError(
        userMessage = "The ${DriveRepository.DRIVE_FOLDER_NAME} folder was not found on Google Drive.",
        technicalDetails = "Drive folder ID '$folderId' missing or moved to trash"
    )
}
