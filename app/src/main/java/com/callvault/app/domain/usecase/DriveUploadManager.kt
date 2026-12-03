package com.callvault.app.domain.usecase

import android.content.Context
import android.net.Uri
import com.callvault.app.R
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.util.MimeResolver
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DriveUploadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val driveRepository: DriveRepository,
    private val googleAuthManager: GoogleAuthManager,
    private val uploadProcessor: UploadProcessor
) {

    companion object {
        private const val TAG = "DriveUploadManager"
    }

    /**
     * Uploads a single recording end-to-end to Google Drive via shared [UploadProcessor].
     */
    suspend fun uploadRecording(uploadId: String): Result<DriveUploadResult> {
        return when (val outcome = uploadProcessor.processUpload(
            uploadId = uploadId,
            enforceBackupAndNetworkSettings = false
        )) {
            is UploadProcessor.UploadItemResult.Completed -> Result.success(outcome.result)
            is UploadProcessor.UploadItemResult.DeferredToQueue -> Result.failure(IllegalStateException(outcome.reason))
            is UploadProcessor.UploadItemResult.RetryScheduled -> Result.failure(outcome.error ?: Exception("Upload scheduled for retry"))
            is UploadProcessor.UploadItemResult.AuthOrQuotaBlocked -> Result.failure(DriveError.AuthExpired("Upload paused due to auth or quota"))
            is UploadProcessor.UploadItemResult.Failed -> Result.failure(outcome.error ?: Exception("Upload failed"))
        }
    }

    /**
     * Debug-only test upload to verify Google Drive end-to-end integration.
     * Generates a small sample audio payload and uploads it into the CallVault folder.
     */
    suspend fun uploadTestFile(): Result<DriveUploadResult> = withContext(Dispatchers.IO) {
        try {
            val tokenResult = googleAuthManager.getSilentAccessToken(context)
            val token = when (tokenResult) {
                is SilentTokenResult.Token -> tokenResult.token
                else -> return@withContext Result.failure(DriveError.AuthExpired("Please connect your Google Drive account first"))
            }

            val folderId = driveRepository.getOrResolveBackupFolder(token).getOrThrow()

            // Create temporary test file in app cache
            val testFile = File(context.cacheDir, "callvault_test_${System.currentTimeMillis()}.m4a")
            val testBytes = context.getString(
                R.string.troubleshooting_debug_test_payload,
                context.getString(R.string.app_name),
                System.currentTimeMillis()
            ).toByteArray(Charsets.UTF_8)
            FileOutputStream(testFile).use { it.write(testBytes) }

            val uri: Uri? = Uri.fromFile(testFile)
            val mimeType = MimeResolver.resolveMimeType(
                contentResolver = context.contentResolver,
                uri = uri,
                filename = testFile.name
            )
            val localRef = uri?.toString() ?: testFile.toURI().toString()

            val result = driveRepository.uploadFile(
                accessToken = token,
                folderId = folderId,
                localFileReference = localRef,
                filename = testFile.name,
                mimeType = mimeType,
                fileSize = testBytes.size.toLong()
            )

            testFile.delete()
            result
        } catch (e: Exception) {
            RedactingLogger.e(TAG, "Debug test upload failed", e)
            Result.failure(e)
        }
    }
}
