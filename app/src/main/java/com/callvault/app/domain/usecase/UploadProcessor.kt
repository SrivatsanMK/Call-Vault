package com.callvault.app.domain.usecase

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.scanner.LocalAudioValidator
import com.callvault.app.util.MimeResolver
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import com.callvault.app.util.TimingLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shared per-item Google Drive upload processor used by both direct post-READY hand-off
 * (inside [com.callvault.app.domain.scanner.StabilityChecker]) and queued background execution
 * (inside [com.callvault.app.worker.UploadWorker] / [DriveUploadManager]).
 */
@Singleton
class UploadProcessor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val uploadDao: UploadDao,
    private val recordingDao: RecordingDao,
    private val driveRepository: DriveRepository,
    private val googleAuthManager: GoogleAuthManager,
    private val settingsRepository: SettingsRepository,
    private val notificationHelper: NotificationHelper,
    private val pipelineEventLogger: PipelineEventLogger
) {

    constructor(
        context: Context,
        uploadDao: UploadDao,
        recordingDao: RecordingDao,
        driveRepository: DriveRepository,
        googleAuthManager: GoogleAuthManager,
        settingsRepository: SettingsRepository,
        notificationHelper: NotificationHelper
    ) : this(
        context = context,
        uploadDao = uploadDao,
        recordingDao = recordingDao,
        driveRepository = driveRepository,
        googleAuthManager = googleAuthManager,
        settingsRepository = settingsRepository,
        notificationHelper = notificationHelper,
        pipelineEventLogger = NoOpPipelineEventLogger
    )

    sealed interface UploadItemResult {
        data class Completed(val result: DriveUploadResult) : UploadItemResult
        data class DeferredToQueue(
            val reason: String,
            val shouldRetryWorker: Boolean = true,
            val isAlreadyInProgress: Boolean = false
        ) : UploadItemResult
        data class RetryScheduled(
            val nextRetryAt: Long,
            val retryCount: Int,
            val error: Throwable? = null
        ) : UploadItemResult
        data object AuthOrQuotaBlocked : UploadItemResult
        data class Failed(val error: Throwable? = null) : UploadItemResult
    }

    private sealed interface InternalAttemptOutcome {
        data class TransientNetworkError(val phase: String, val message: String) : InternalAttemptOutcome
        data class AuthConsentRequired(val message: String) : InternalAttemptOutcome
        data class DriveQuotaExceeded(val phase: String, val message: String) : InternalAttemptOutcome
        data class RetryOrFail(val error: Throwable?, val fallbackMessage: String) : InternalAttemptOutcome
        data class TransferFinished(val result: Result<DriveUploadResult>) : InternalAttemptOutcome
    }

    companion object {
        private const val TAG = "UploadProcessor"
        const val FOREGROUND_THRESHOLD_BYTES = 20L * 1024L * 1024L // 20 MB
        const val SLOW_UPLOAD_INDICATOR_DELAY_MS = 3_000L
        const val FOREGROUND_PROMOTE_DELAY_MS = 10_000L

        internal fun isPermanentError(error: Throwable?): Boolean {
            return when (error) {
                is DriveError.FileUnreadable -> true
                is DriveError.BadRequest -> true
                is java.io.FileNotFoundException -> true
                is SecurityException -> true
                is IllegalArgumentException -> true
                else -> false
            }
        }
    }

    private val activeMutex = Mutex()
    private val activeUploadIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    internal fun activeUploadIdsSnapshot(): Set<String> = synchronized(activeUploadIds) {
        activeUploadIds.toSet()
    }

    @VisibleForTesting
    internal fun setActiveUploadForTest(uploadId: String, active: Boolean) {
        if (active) activeUploadIds.add(uploadId) else activeUploadIds.remove(uploadId)
    }

    // Internal test hooks (accessed by UploadWorker and unit tests)
    internal var networkMeteredProvider: (() -> Boolean)? = null

    @VisibleForTesting
    internal var networkConnectedProvider: (() -> Boolean)? = null

    @VisibleForTesting
    internal var slowUploadIndicatorDelayMs: Long = SLOW_UPLOAD_INDICATOR_DELAY_MS

    @VisibleForTesting
    internal var foregroundPromoteDelayMs: Long = FOREGROUND_PROMOTE_DELAY_MS

    @VisibleForTesting
    internal var delayProvider: suspend (Long) -> Unit = { ms -> delay(ms) }

    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    @VisibleForTesting
    internal var localValidationOverride: ((RecordingEntity) -> LocalAudioValidator.ValidationResult)? = null

    fun isNetworkConnected(): Boolean {
        networkConnectedProvider?.let { return it.invoke() }
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    fun isNetworkMetered(): Boolean {
        networkMeteredProvider?.let { return it.invoke() }
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (e: Exception) {
            RedactingLogger.w(TAG, "Could not determine network metering state", e)
            false
        }
    }

    fun isNetworkSatisfied(wifiOnly: Boolean): Boolean {
        if (!isNetworkConnected()) return false
        if (wifiOnly && isNetworkMetered()) return false
        return true
    }

    suspend fun processUpload(
        uploadId: String,
        prewarmedToken: Deferred<SilentTokenResult>? = null,
        prewarmedFolderId: Deferred<Result<String>>? = null,
        isStoppedCheck: () -> Boolean = { false },
        promoteForeground: (suspend () -> Unit)? = null,
        notifyOnComplete: Boolean = false,
        notifyOnFailure: Boolean = true,
        enforceBackupAndNetworkSettings: Boolean = true
    ): UploadItemResult = withContext(ioDispatcher) {
        val acquired = activeMutex.withLock {
            activeUploadIds.add(uploadId)
        }
        if (!acquired) {
            return@withContext UploadItemResult.DeferredToQueue(
                reason = "Upload $uploadId is already in progress",
                shouldRetryWorker = false,
                isAlreadyInProgress = true
            )
        }

        try {
            processUploadInternal(
                uploadId = uploadId,
                prewarmedToken = prewarmedToken,
                prewarmedFolderId = prewarmedFolderId,
                isStoppedCheck = isStoppedCheck,
                promoteForeground = promoteForeground,
                notifyOnComplete = notifyOnComplete,
                notifyOnFailure = notifyOnFailure,
                enforceBackupAndNetworkSettings = enforceBackupAndNetworkSettings
            )
        } finally {
            withContext(NonCancellable) {
                activeMutex.withLock {
                    activeUploadIds.remove(uploadId)
                }
            }
        }
    }

    private suspend fun processUploadInternal(
        uploadId: String,
        prewarmedToken: Deferred<SilentTokenResult>?,
        prewarmedFolderId: Deferred<Result<String>>?,
        isStoppedCheck: () -> Boolean,
        promoteForeground: (suspend () -> Unit)?,
        notifyOnComplete: Boolean,
        notifyOnFailure: Boolean,
        enforceBackupAndNetworkSettings: Boolean
    ): UploadItemResult {
        if (enforceBackupAndNetworkSettings) {
            val settings = settingsRepository.settings.first()
            if (!settings.backupEnabled) {
                RedactingLogger.i(TAG, "Backup disabled; deferring upload $uploadId")
                return UploadItemResult.DeferredToQueue("Backup disabled", shouldRetryWorker = false)
            }
            if (!isNetworkSatisfied(settings.wifiOnly)) {
                RedactingLogger.i(TAG, "Network constraints not satisfied (wifiOnly=${settings.wifiOnly}); deferring upload $uploadId to queue")
                val recId = runCatching { uploadDao.getUploadByIdSync(uploadId)?.recordingId }.getOrNull()
                val reasonCode = if (!isNetworkConnected()) {
                    PipelineReasonCode.UPLOAD_SKIPPED_NO_NETWORK
                } else {
                    PipelineReasonCode.UPLOAD_SKIPPED_WIFI_ONLY
                }
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.UPLOAD,
                        result = PipelineResult.SKIPPED,
                        reasonCode = reasonCode,
                        recordingId = recId,
                        details = "wifiOnly=${settings.wifiOnly}"
                    )
                }
                return UploadItemResult.DeferredToQueue("Network constraints not met", shouldRetryWorker = true)
            }
        }

        val upload = uploadDao.getUploadByIdSync(uploadId)
            ?: return UploadItemResult.Failed(IllegalArgumentException("Upload ID $uploadId not found"))

        if (upload.uploadStatus == UploadStatus.COMPLETED) {
            return UploadItemResult.Completed(
                DriveUploadResult(
                    googleDriveFileId = upload.googleDriveFileId.orEmpty(),
                    finalFilename = "",
                    size = upload.bytesUploaded
                )
            )
        }

        var recording = recordingDao.getRecordingByIdDirect(upload.recordingId)
        if (recording == null) {
            RedactingLogger.w(TAG, "Recording ID ${upload.recordingId} missing from database")
            val err = IllegalArgumentException("Local recording entity missing")
            uploadDao.markFailedWithFailureTimestamp(
                uploadId = upload.uploadId,
                errorMessage = err.message ?: "Local recording entity missing",
                lastFailureAt = currentTimeMillisProvider()
            )
            return UploadItemResult.Failed(err)
        }

        if (recording.checksum == null) {
            recording = validateUnverifiedRecordingBeforeUpload(
                recording = recording,
                upload = upload,
                notifyOnFailure = notifyOnFailure
            ) ?: return UploadItemResult.Failed(
                DriveError.FileUnreadable(
                    uploadDao.getUploadByIdSync(upload.uploadId)?.errorMessage
                        ?: LocalAudioValidator.FAILURE_REASON_UNREADABLE
                )
            )
        }

        RedactingLogger.i(TAG, "Processing upload ${upload.uploadId} (retryCount=${upload.retryCount})")
        try {
            val attemptStartedAt = currentTimeMillisProvider()
            runCatching {
                settingsRepository.setLastUploadRunTimestamp(attemptStartedAt)
            }
        val persistedStartedAt = upload.uploadStartedAt ?: attemptStartedAt
        uploadDao.markUploadStartedIfNull(upload.uploadId, persistedStartedAt)
        TimingLogger.logStep(
            recordingId = recording.recordingId,
            step = "UPLOAD_STARTED",
            fileModifiedAt = recording.fileModifiedAt,
            eventAt = attemptStartedAt
        )
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.UPLOAD,
                result = PipelineResult.STARTED,
                reasonCode = PipelineReasonCode.UPLOAD_STARTED,
                recordingId = recording.recordingId,
                details = "attempt=${upload.retryCount + 1} bytes=${recording.fileSize}"
            )
        }

        val promotedToForeground = AtomicBoolean(false)
        if (recording.fileSize > FOREGROUND_THRESHOLD_BYTES && promoteForeground != null) {
            if (promotedToForeground.compareAndSet(false, true)) {
                promoteForeground.invoke()
            }
        }

        val localUri = try {
            recording.localFileReference.toUri()
        } catch (_: Throwable) {
            null
        }
        val contentResolver = try {
            context.contentResolver
        } catch (_: Throwable) {
            null
        }
        val mimeType = MimeResolver.resolveMimeType(
            contentResolver = contentResolver,
            uri = localUri,
            filename = recording.originalFilename
        )

        val indicatorShown = AtomicBoolean(false)
        val attemptOutcome = coroutineScope {
            // Start 3s "Uploading" DB indicator and 10s foreground promotion timers before auth/folder prep
            // so any pre-transfer stall still transitions out of "Pending" instead of appearing frozen.
            val slowIndicatorJob = launch(ioDispatcher) {
                if (slowUploadIndicatorDelayMs > 0L) {
                    delayProvider(slowUploadIndicatorDelayMs)
                }
                if (!isStoppedCheck()) {
                    val rowsUpdated = uploadDao.markUploadingIfStillPending(
                        uploadId = upload.uploadId,
                        bytesUploaded = upload.bytesUploaded,
                        startedAt = persistedStartedAt
                    )
                    if (rowsUpdated > 0) {
                        indicatorShown.set(true)
                        notificationHelper.showUploadStarted()
                    }
                }
            }

            val foregroundPromoteJob = if (!promotedToForeground.get() && promoteForeground != null) {
                launch(ioDispatcher) {
                    if (foregroundPromoteDelayMs > 0L) {
                        delayProvider(foregroundPromoteDelayMs)
                    }
                    if (!isStoppedCheck() && promotedToForeground.compareAndSet(false, true)) {
                        promoteForeground.invoke()
                    }
                }
            } else {
                null
            }

            try {
                // Step 1: Acquire Google access token (use pre-warmed result if available; fall back cleanly on failure)
                var tokenResult = if (prewarmedToken != null) {
                    try {
                        prewarmedToken.await()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        SilentTokenResult.NetworkError(e.localizedMessage ?: "Pre-warm token error", e)
                    }
                } else {
                    googleAuthManager.getSilentAccessToken(context)
                }

                if (prewarmedToken != null && tokenResult is SilentTokenResult.NetworkError) {
                    RedactingLogger.w(TAG, "Pre-warmed token failed (${tokenResult.message}); falling back to fresh silent token request")
                    tokenResult = googleAuthManager.getSilentAccessToken(context)
                }

                var token = when (tokenResult) {
                    is SilentTokenResult.Token -> {
                        val tokenReadyAt = currentTimeMillisProvider()
                        uploadDao.markTokenReadyIfNull(upload.uploadId, tokenReadyAt)
                        TimingLogger.logStep(
                            recordingId = recording.recordingId,
                            step = "TOKEN_READY",
                            fileModifiedAt = recording.fileModifiedAt,
                            eventAt = tokenReadyAt
                        )
                        tokenResult.token
                    }
                    is SilentTokenResult.NetworkError -> {
                        return@coroutineScope InternalAttemptOutcome.TransientNetworkError(
                            phase = "silent_token",
                            message = tokenResult.message
                        )
                    }
                    is SilentTokenResult.NeedsConsent -> {
                        return@coroutineScope InternalAttemptOutcome.AuthConsentRequired(tokenResult.message)
                    }
                }

                // Step 2: Resolve cached or Drive backup folder ID (with 401 refresh)
                var folderResult = if (prewarmedFolderId != null) {
                    try {
                        prewarmedFolderId.await()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                } else {
                    driveRepository.getOrResolveBackupFolder(token)
                }

                if (prewarmedFolderId != null && folderResult.isFailure) {
                    folderResult = driveRepository.getOrResolveBackupFolder(token)
                }

                if (folderResult.isFailure && folderResult.exceptionOrNull() is DriveError.AuthExpired) {
                    RedactingLogger.i(TAG, "Backup folder lookup returned 401; invalidating cached token and retrying once")
                    googleAuthManager.invalidateCachedToken()
                    when (val refreshedResult = googleAuthManager.getSilentAccessToken(context)) {
                        is SilentTokenResult.Token -> {
                            val refreshedAt = currentTimeMillisProvider()
                            uploadDao.markTokenReadyIfNull(upload.uploadId, refreshedAt)
                            TimingLogger.logStep(
                                recordingId = recording.recordingId,
                                step = "TOKEN_READY",
                                fileModifiedAt = recording.fileModifiedAt,
                                eventAt = refreshedAt
                            )
                            token = refreshedResult.token
                            folderResult = driveRepository.getOrResolveBackupFolder(token)
                        }
                        is SilentTokenResult.NetworkError -> {
                            return@coroutineScope InternalAttemptOutcome.TransientNetworkError(
                                phase = "token_refresh_after_401",
                                message = refreshedResult.message
                            )
                        }
                        is SilentTokenResult.NeedsConsent -> {
                            return@coroutineScope InternalAttemptOutcome.AuthConsentRequired(refreshedResult.message)
                        }
                    }
                }

                if (folderResult.isFailure) {
                    val error = folderResult.exceptionOrNull()
                    return@coroutineScope when (error) {
                        is DriveError.AuthExpired -> InternalAttemptOutcome.AuthConsentRequired(error.userMessage)
                        is DriveError.QuotaExceeded -> InternalAttemptOutcome.DriveQuotaExceeded(
                            phase = "folder_resolve",
                            message = "Google Drive storage quota exceeded"
                        )
                        else -> InternalAttemptOutcome.RetryOrFail(error = error, fallbackMessage = "Folder unavailable")
                    }
                }

                var folderId = folderResult.getOrThrow()
                val folderReadyAt = currentTimeMillisProvider()
                uploadDao.markFolderReadyIfNull(upload.uploadId, folderReadyAt)
                TimingLogger.logStep(
                    recordingId = recording.recordingId,
                    step = "FOLDER_READY",
                    fileModifiedAt = recording.fileModifiedAt,
                    eventAt = folderReadyAt
                )

                // Step 3: Execute upload with single 401 token refresh and 404 folder recreation safety
                var existingMatch: DriveUploadResult? = null
                if ((upload.retryCount > 0 || upload.uploadStartedAt != null) &&
                    upload.resumableSessionUri.isNullOrBlank() &&
                    recording.fileSize in 1 until DriveRepository.MULTIPART_THRESHOLD_BYTES
                ) {
                    val found = driveRepository.findFileByName(token, folderId, recording.originalFilename).getOrNull()
                    if (found != null && found.size == recording.fileSize) {
                        existingMatch = DriveUploadResult(
                            googleDriveFileId = found.id,
                            finalFilename = found.name,
                            size = found.size,
                            md5Checksum = found.md5Checksum
                        )
                    }
                }

                var result = if (existingMatch != null) {
                    Result.success(existingMatch)
                } else {
                    executeUploadAttempt(
                        accessToken = token,
                        folderId = folderId,
                        upload = upload,
                        localFileReference = recording.localFileReference,
                        filename = recording.originalFilename,
                        mimeType = mimeType,
                        fileSize = recording.fileSize
                    )
                }

                if (result.isFailure && result.exceptionOrNull() is DriveError.AuthExpired) {
                    RedactingLogger.i(TAG, "Upload returned 401; invalidating token and retrying once")
                    googleAuthManager.invalidateCachedToken()
                    when (val refreshedResult = googleAuthManager.getSilentAccessToken(context)) {
                        is SilentTokenResult.Token -> {
                            token = refreshedResult.token
                            result = executeUploadAttempt(
                                accessToken = token,
                                folderId = folderId,
                                upload = upload,
                                localFileReference = recording.localFileReference,
                                filename = recording.originalFilename,
                                mimeType = mimeType,
                                fileSize = recording.fileSize
                            )
                        }
                        is SilentTokenResult.NetworkError -> {
                            return@coroutineScope InternalAttemptOutcome.TransientNetworkError(
                                phase = "token_refresh_mid_upload",
                                message = refreshedResult.message
                            )
                        }
                        is SilentTokenResult.NeedsConsent -> {
                            return@coroutineScope InternalAttemptOutcome.AuthConsentRequired(refreshedResult.message)
                        }
                    }
                }

                if (result.isFailure && result.exceptionOrNull() is DriveError.FolderMissing) {
                    RedactingLogger.i(TAG, "Upload returned 404 for folder; lazily re-verifying/recreating Drive folder")
                    var recreateResult = driveRepository.invalidateAndRecreateBackupFolder(token, folderId)
                    if (recreateResult.isFailure && recreateResult.exceptionOrNull() is DriveError.AuthExpired) {
                        googleAuthManager.invalidateCachedToken()
                        when (val refreshed = googleAuthManager.getSilentAccessToken(context)) {
                            is SilentTokenResult.Token -> {
                                token = refreshed.token
                                recreateResult = driveRepository.invalidateAndRecreateBackupFolder(token, folderId)
                            }
                            is SilentTokenResult.NetworkError -> {
                                return@coroutineScope InternalAttemptOutcome.TransientNetworkError(
                                    phase = "token_refresh_folder_recreate",
                                    message = refreshed.message
                                )
                            }
                            is SilentTokenResult.NeedsConsent -> {
                                return@coroutineScope InternalAttemptOutcome.AuthConsentRequired(refreshed.message)
                            }
                        }
                    }
                    if (recreateResult.isSuccess) {
                        folderId = recreateResult.getOrThrow()
                        result = executeUploadAttempt(
                            accessToken = token,
                            folderId = folderId,
                            upload = upload,
                            localFileReference = recording.localFileReference,
                            filename = recording.originalFilename,
                            mimeType = mimeType,
                            fileSize = recording.fileSize
                        )
                    } else {
                        result = Result.failure(recreateResult.exceptionOrNull() ?: result.exceptionOrNull()!!)
                    }
                }

                InternalAttemptOutcome.TransferFinished(result)
            } finally {
                withContext(NonCancellable) {
                    slowIndicatorJob.cancelAndJoin()
                    foregroundPromoteJob?.cancelAndJoin()
                    if (indicatorShown.get()) {
                        notificationHelper.cancelUploadStarted()
                    }
                }
            }
        }

        if (isStoppedCheck()) {
            RedactingLogger.w(TAG, "Worker stopped mid-upload; session checkpoint preserved for resumption")
            val latestSettings = runCatching { settingsRepository.settings.first() }.getOrNull()
            if (enforceBackupAndNetworkSettings &&
                latestSettings != null &&
                (!latestSettings.backupEnabled || !isNetworkSatisfied(latestSettings.wifiOnly))
            ) {
                uploadDao.updateUploadStatus(upload.uploadId, UploadStatus.WAITING)
                val skipCode = if (!isNetworkConnected()) {
                    PipelineReasonCode.UPLOAD_SKIPPED_NO_NETWORK
                } else {
                    PipelineReasonCode.UPLOAD_SKIPPED_WIFI_ONLY
                }
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.UPLOAD,
                        result = PipelineResult.SKIPPED,
                        reasonCode = skipCode,
                        recordingId = recording.recordingId,
                        details = "mid_upload_constraint"
                    )
                }
                return UploadItemResult.DeferredToQueue(
                    reason = "Network constraints not met",
                    shouldRetryWorker = latestSettings.backupEnabled
                )
            }
            val preservedStatus = if (upload.uploadStatus == UploadStatus.WAITING) {
                UploadStatus.WAITING
            } else {
                UploadStatus.RETRY_PENDING
            }
            uploadDao.updateUploadStatus(upload.uploadId, preservedStatus)
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.WORKER,
                    result = PipelineResult.STOPPED,
                    reasonCode = PipelineReasonCode.WORKER_STOPPED,
                    recordingId = recording.recordingId,
                    details = "mid_upload_stopped"
                )
            }
            return UploadItemResult.DeferredToQueue("Worker stopped", shouldRetryWorker = true)
        }

        return when (attemptOutcome) {
            is InternalAttemptOutcome.TransientNetworkError -> {
                val preservedStatus = if (upload.uploadStatus == UploadStatus.WAITING) {
                    UploadStatus.WAITING
                } else {
                    UploadStatus.RETRY_PENDING
                }
                if (indicatorShown.get()) {
                    uploadDao.updateUploadStatus(upload.uploadId, preservedStatus)
                }
                RedactingLogger.w(
                    TAG,
                    "Transient network/auth failure (${attemptOutcome.phase}): ${attemptOutcome.message}; waiting without burning retry"
                )
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.UPLOAD,
                        result = PipelineResult.SKIPPED,
                        reasonCode = PipelineReasonCode.UPLOAD_SKIPPED_NO_NETWORK,
                        recordingId = recording.recordingId,
                        details = "phase=${attemptOutcome.phase}"
                    )
                }
                UploadItemResult.DeferredToQueue(attemptOutcome.message, shouldRetryWorker = true)
            }
            is InternalAttemptOutcome.AuthConsentRequired -> {
                handleAuthExpiredBlocked(upload)
            }
            is InternalAttemptOutcome.DriveQuotaExceeded -> {
                uploadDao.updateStatusAndErrorWithoutIncrementingRetry(
                    uploadId = upload.uploadId,
                    status = UploadStatus.WAITING,
                    errorMessage = attemptOutcome.message
                )
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.UPLOAD,
                        result = PipelineResult.PAUSED,
                        reasonCode = PipelineReasonCode.UPLOAD_PAUSED_QUOTA,
                        recordingId = recording.recordingId,
                        details = "phase=${attemptOutcome.phase}"
                    )
                }
                notificationHelper.showDriveStorageFull()
                UploadItemResult.AuthOrQuotaBlocked
            }
            is InternalAttemptOutcome.RetryOrFail -> {
                handleRetryOrFailure(
                    upload = upload,
                    error = attemptOutcome.error,
                    fallbackMessage = attemptOutcome.fallbackMessage,
                    notifyOnFailure = notifyOnFailure,
                    enforceBackupAndNetworkSettings = enforceBackupAndNetworkSettings
                )
            }
            is InternalAttemptOutcome.TransferFinished -> {
                val uploadResult = attemptOutcome.result
                if (uploadResult.isSuccess) {
                    val result = uploadResult.getOrThrow()
                    RedactingLogger.i(TAG, "Upload succeeded for ${upload.uploadId}")
                    val completedAt = currentTimeMillisProvider()
                    uploadDao.markCompleted(
                        uploadId = upload.uploadId,
                        googleDriveFileId = result.googleDriveFileId,
                        completedAt = completedAt
                    )
                    TimingLogger.logStep(
                        recordingId = recording.recordingId,
                        step = "UPLOAD_COMPLETED",
                        fileModifiedAt = recording.fileModifiedAt,
                        eventAt = completedAt
                    )
                    runCatching {
                        pipelineEventLogger.log(
                            stage = PipelineStage.UPLOAD,
                            result = PipelineResult.OK,
                            reasonCode = PipelineReasonCode.UPLOAD_COMPLETED,
                            recordingId = recording.recordingId,
                            details = "bytes=${recording.fileSize} attempts=${upload.retryCount + 1}"
                        )
                    }
                    if (notifyOnComplete) {
                        notificationHelper.showUploadCompleted(1)
                    }
                    UploadItemResult.Completed(result)
                } else {
                    val error = uploadResult.exceptionOrNull()
                    RedactingLogger.e(TAG, "Upload failed for ${upload.uploadId}", error)

                    if (error is DriveError.AuthExpired) {
                        handleAuthExpiredBlocked(upload, error.userMessage)
                    } else if (error is DriveError.QuotaExceeded) {
                        uploadDao.updateStatusAndErrorWithoutIncrementingRetry(
                            uploadId = upload.uploadId,
                            status = UploadStatus.WAITING,
                            errorMessage = error.userMessage
                        )
                        runCatching {
                            pipelineEventLogger.log(
                                stage = PipelineStage.UPLOAD,
                                result = PipelineResult.PAUSED,
                                reasonCode = PipelineReasonCode.UPLOAD_PAUSED_QUOTA,
                                recordingId = recording.recordingId,
                                details = "phase=upload"
                            )
                        }
                        notificationHelper.showDriveStorageFull()
                        UploadItemResult.AuthOrQuotaBlocked
                    } else {
                        handleRetryOrFailure(
                            upload = upload,
                            error = error,
                            fallbackMessage = "Upload error",
                            notifyOnFailure = notifyOnFailure,
                            enforceBackupAndNetworkSettings = enforceBackupAndNetworkSettings
                        )
                    }
                }
            }
        }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                val current = uploadDao.getUploadByIdSync(upload.uploadId)
                if (current != null &&
                    current.uploadStatus != UploadStatus.COMPLETED &&
                    current.uploadStatus != UploadStatus.FAILED
                ) {
                    val latestSettings = runCatching { settingsRepository.settings.first() }.getOrNull()
                    val networkBlocked = enforceBackupAndNetworkSettings &&
                        latestSettings != null &&
                        (!latestSettings.backupEnabled || !isNetworkSatisfied(latestSettings.wifiOnly))
                    val resetStatus = when {
                        networkBlocked -> UploadStatus.WAITING
                        current.uploadStatus == UploadStatus.UPLOADING -> {
                            if (upload.uploadStatus == UploadStatus.WAITING) UploadStatus.WAITING else UploadStatus.RETRY_PENDING
                        }
                        else -> current.uploadStatus
                    }
                    if (resetStatus != current.uploadStatus) {
                        uploadDao.updateUploadStatus(upload.uploadId, resetStatus)
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            RedactingLogger.e(TAG, "Unexpected exception processing upload ${upload.uploadId}", e)
            return handleRetryOrFailure(
                upload = upload,
                error = e,
                fallbackMessage = "Unexpected upload error",
                notifyOnFailure = notifyOnFailure,
                enforceBackupAndNetworkSettings = enforceBackupAndNetworkSettings
            )
        }
    }

    private suspend fun executeUploadAttempt(
        accessToken: String,
        folderId: String,
        upload: UploadEntity,
        localFileReference: String,
        filename: String,
        mimeType: String,
        fileSize: Long
    ): Result<DriveUploadResult> {
        var lastPersistedProgressAtMs = 0L
        return driveRepository.uploadFile(
            accessToken = accessToken,
            folderId = folderId,
            localFileReference = localFileReference,
            filename = filename,
            mimeType = mimeType,
            fileSize = fileSize,
            existingSessionUri = upload.resumableSessionUri,
            onSessionInitiated = { sessionUri ->
                uploadDao.updateResumableSession(upload.uploadId, sessionUri)
            },
            onProgress = { bytesUploaded, totalBytes ->
                val now = currentTimeMillisProvider()
                val isBoundary = bytesUploaded <= 0L || (totalBytes > 0L && bytesUploaded >= totalBytes)
                if (isBoundary || (now - lastPersistedProgressAtMs) >= 1_000L) {
                    lastPersistedProgressAtMs = now
                    uploadDao.updateBytesUploaded(upload.uploadId, bytesUploaded)
                }
            }
        )
    }

    private suspend fun validateUnverifiedRecordingBeforeUpload(
        recording: RecordingEntity,
        upload: UploadEntity,
        notifyOnFailure: Boolean
    ): RecordingEntity? {
        val validation = localValidationOverride?.invoke(recording)
            ?: LocalAudioValidator.validateAndComputeChecksum(
                context = context,
                recording = recording
            )
        return when (validation) {
            is LocalAudioValidator.ValidationResult.Invalid -> {
                val now = currentTimeMillisProvider()
                val reason = validation.reason
                RedactingLogger.w(
                    TAG,
                    "Upload ${upload.uploadId} failed local audio validation before upload: $reason"
                )
                uploadDao.markFailedWithFailureTimestamp(
                    uploadId = upload.uploadId,
                    errorMessage = reason,
                    lastFailureAt = now
                )
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.STABILITY,
                        result = PipelineResult.FAILED,
                        reasonCode = PipelineReasonCode.STABILITY_GAVE_UP,
                        recordingId = recording.recordingId,
                        details = "phase=upload_precheck $reason"
                    )
                }
                if (notifyOnFailure) {
                    notificationHelper.showUploadFailed(reason)
                }
                null
            }
            is LocalAudioValidator.ValidationResult.Valid -> {
                val resolvedSize = validation.actualSizeBytes?.takeIf { it > 0L } ?: recording.fileSize
                val resolvedReadyAt = recording.readyAt ?: currentTimeMillisProvider()
                if (resolvedSize != recording.fileSize) {
                    val updated = recording.copy(
                        fileSize = resolvedSize,
                        fileStatus = FileStatus.READY,
                        checksum = validation.checksum,
                        readyAt = resolvedReadyAt
                    )
                    recordingDao.update(updated)
                    updated
                } else {
                    recordingDao.updateStatusChecksumAndReadyAt(
                        recordingId = recording.recordingId,
                        status = FileStatus.READY,
                        checksum = validation.checksum,
                        readyAt = resolvedReadyAt
                    )
                    recording.copy(
                        fileStatus = FileStatus.READY,
                        checksum = validation.checksum,
                        readyAt = resolvedReadyAt
                    )
                }
            }
        }
    }

    private suspend fun handleAuthExpiredBlocked(
        upload: UploadEntity,
        errorMessage: String = "Google Drive authorization expired"
    ): UploadItemResult.AuthOrQuotaBlocked {
        RedactingLogger.w(TAG, "Silent authorization requires consent; pausing queue without burning retry")
        val wasAlreadyExpired = googleAuthManager.authState.value == AuthState.EXPIRED
        if (!wasAlreadyExpired) {
            googleAuthManager.setAuthState(AuthState.EXPIRED)
            notificationHelper.showAuthRequired()
        }
        uploadDao.updateStatusAndErrorWithoutIncrementingRetry(
            uploadId = upload.uploadId,
            status = UploadStatus.WAITING,
            errorMessage = errorMessage
        )
        runCatching {
            pipelineEventLogger.log(
                stage = PipelineStage.UPLOAD,
                result = PipelineResult.PAUSED,
                reasonCode = PipelineReasonCode.UPLOAD_PAUSED_AUTH,
                recordingId = upload.recordingId,
                details = "auth_expired"
            )
        }
        return UploadItemResult.AuthOrQuotaBlocked
    }

    private suspend fun handleRetryOrFailure(
        upload: UploadEntity,
        error: Throwable?,
        fallbackMessage: String,
        notifyOnFailure: Boolean,
        enforceBackupAndNetworkSettings: Boolean
    ): UploadItemResult {
        val latestSettings = settingsRepository.settings.first()
        if (enforceBackupAndNetworkSettings && error is DriveError.NetworkError) {
            if (!latestSettings.backupEnabled || (isNetworkConnected() && !isNetworkSatisfied(latestSettings.wifiOnly))) {
                RedactingLogger.i(
                    TAG,
                    "Network rule or backup toggle unmet during upload ${upload.uploadId} (wifiOnly=${latestSettings.wifiOnly}); keeping WAITING without incrementing retry"
                )
                uploadDao.updateUploadStatus(upload.uploadId, UploadStatus.WAITING)
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.UPLOAD,
                        result = PipelineResult.SKIPPED,
                        reasonCode = if (!isNetworkConnected()) {
                            PipelineReasonCode.UPLOAD_SKIPPED_NO_NETWORK
                        } else {
                            PipelineReasonCode.UPLOAD_SKIPPED_WIFI_ONLY
                        },
                        recordingId = upload.recordingId,
                        details = "wifiOnly=${latestSettings.wifiOnly}"
                    )
                }
                return UploadItemResult.DeferredToQueue(
                    reason = if (!latestSettings.backupEnabled) "Backup disabled" else "Network constraints not met",
                    shouldRetryWorker = latestSettings.backupEnabled
                )
            }
        }

        val rawReason = when (error) {
            is DriveError -> error.userMessage
            else -> error?.localizedMessage?.takeIf { it.isNotBlank() } ?: fallbackMessage
        }
        val errorMessage = RedactingLogger.redact(rawReason)

        val now = currentTimeMillisProvider()
        val permanent = isPermanentError(error)
        val schedule = latestSettings.retryScheduleMinutes
        val canRetry = !permanent &&
            latestSettings.retryEnabled &&
            upload.retryCount < schedule.size

        return if (canRetry) {
            val delayMinutes = schedule[upload.retryCount]
            val rateLimitWaitMs = if (error is DriveError.RateLimited && error.retryAfterSeconds != null) {
                error.retryAfterSeconds * 1_000L
            } else {
                0L
            }
            val delayMs = maxOf(delayMinutes * 60_000L, rateLimitWaitMs)
            val nextRetryAt = now + delayMs
            val newRetryCount = upload.retryCount + 1
            RedactingLogger.i(
                TAG,
                "Scheduling retry #$newRetryCount for upload ${upload.uploadId} in ${delayMs / 60_000L}m"
            )
            uploadDao.scheduleRetry(
                uploadId = upload.uploadId,
                lastFailureAt = now,
                nextRetryAt = nextRetryAt,
                errorMessage = errorMessage
            )
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.UPLOAD,
                    result = PipelineResult.RETRY_SCHEDULED,
                    reasonCode = PipelineReasonCode.UPLOAD_FAILED,
                    recordingId = upload.recordingId,
                    details = PipelineEventLogger.formatErrorDetails(error, attempt = newRetryCount, isFinal = false) +
                        " delayMin=${delayMs / 60_000L}"
                )
            }
            UploadItemResult.RetryScheduled(
                nextRetryAt = nextRetryAt,
                retryCount = newRetryCount,
                error = error
            )
        } else {
            val finalMessage = if (permanent || !latestSettings.retryEnabled) {
                errorMessage
            } else {
                "Gave up after ${upload.retryCount} retries: $errorMessage"
            }
            RedactingLogger.w(
                TAG,
                "Upload ${upload.uploadId} marked FAILED (permanent=$permanent, retryEnabled=${latestSettings.retryEnabled}, retryCount=${upload.retryCount})"
            )
            uploadDao.markFailedWithFailureTimestamp(
                uploadId = upload.uploadId,
                errorMessage = finalMessage,
                lastFailureAt = now
            )
            runCatching {
                pipelineEventLogger.log(
                    stage = PipelineStage.UPLOAD,
                    result = PipelineResult.FAILED,
                    reasonCode = PipelineReasonCode.UPLOAD_FAILED,
                    recordingId = upload.recordingId,
                    details = PipelineEventLogger.formatErrorDetails(error, attempt = upload.retryCount + 1, isFinal = true)
                )
            }
            if (notifyOnFailure) {
                notificationHelper.showUploadFailed(finalMessage)
            }
            UploadItemResult.Failed(error)
        }
    }
}
