package com.callvault.app.worker

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StabilityCheckWorkerTest {

    @Test
    fun `doWork records STABILITY_CHECK worker run and delegates to StabilityChecker`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val recordedTypes = mutableListOf<WorkerRunType>()
        val bgRepo = object : BackgroundActivityRepository {
            override fun observeLast7Days(): Flow<BackgroundActivitySummary> = flowOf(BackgroundActivitySummary())
            override suspend fun recordWorkerRun(type: WorkerRunType) {
                recordedTypes.add(type)
            }
        }
        val settingsRepo = FakeSettingsRepo()
        val recordingDao = FakeRecordingDao().apply {
            recordings[42L] = RecordingEntity(
                recordingId = 42L,
                originalFilename = "call_42.m4a",
                localFileReference = "content://media/external/audio/media/42",
                fileSize = 2048L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_000_000L,
                fileStatus = FileStatus.STABILIZING,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "ms_42",
                fileModifiedAt = 1_700_000_000_000L
            )
        }
        val uploadDao = FakeUploadDao()
        val authManager = FakeAuthManager()
        val driveRepo = FakeDriveRepo()
        val notifHelper = object : NotificationHelper(context, settingsRepo) {
            override fun createNotificationChannels() {}
            override fun showNewRecordingDetected(count: Int) {}
            override fun showUploadStarted() {}
            override fun cancelUploadStarted() {}
            override fun showUploadCompleted(count: Int) {}
        }
        val processor = UploadProcessor(
            context = context,
            uploadDao = uploadDao,
            recordingDao = recordingDao,
            driveRepository = driveRepo,
            googleAuthManager = authManager,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper
        ).apply {
            ioDispatcher = dispatcher
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        val stabilityChecker = StabilityChecker(
            context = context,
            recordingDao = recordingDao,
            uploadDao = uploadDao,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = authManager,
            driveRepository = driveRepo,
            uploadProcessor = processor
        ).apply {
            ioDispatcher = dispatcher
            currentTimeMillisProvider = { 1_700_000_000_000L }
            onUploadWorkScheduled = {}
            fileProbeOverride = { _, _ ->
                StabilityChecker.FileSample(true, 2048L, 1_700_000_000_000L, isPending = false)
            }
            canOpenReadableOverride = { true }
            durationExtractorOverride = { 8_000L }
            checksumOverride = { "sha_42" }
        }

        val entryPoint = object : WorkerEntryPoint {
            override fun recordingScanner(): RecordingScanner = mockk(relaxed = true)
            override fun stabilityChecker(): StabilityChecker = stabilityChecker
            override fun notificationHelper(): NotificationHelper = notifHelper
            override fun settingsRepository(): SettingsRepository = settingsRepo
            override fun googleAuthManager(): GoogleAuthManager = authManager
            override fun uploadDao(): UploadDao = uploadDao
            override fun backgroundActivityRepository(): BackgroundActivityRepository = bgRepo
            override fun retryScheduler(): RetryScheduler = mockk(relaxed = true)
            override fun pipelineEventLogger(): com.callvault.app.domain.diagnostics.PipelineEventLogger =
                com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
            override fun uploadWatchdog(): com.callvault.app.domain.usecase.UploadWatchdog = mockk(relaxed = true)
            override fun pendingTooLongDetector(): com.callvault.app.domain.usecase.PendingTooLongDetector = mockk(relaxed = true)
        }

        val worker = TestListenableWorkerBuilder<StabilityCheckWorker>(context)
            .setInputData(workDataOf("recording_id" to 42L, "attempt" to 1))
            .build()
            .apply {
                entryPointOverride = entryPoint
            }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(recordedTypes).containsExactly(WorkerRunType.STABILITY_CHECK)
        assertThat(recordingDao.recordings[42L]?.fileStatus).isEqualTo(FileStatus.READY)
    }

    private class FakeSettingsRepo : SettingsRepository {
        private val flow = MutableStateFlow(
            AppSettings(
                backupEnabled = true,
                wifiOnly = false,
                driveFolderId = "folder_1"
            )
        )
        override val settings: Flow<AppSettings> = flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) {}
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) {}
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setDriveFolderId(folderId: String?) {}
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {}
        override suspend fun setNotifyNewRecordings(notify: Boolean) {}
        override suspend fun setNotifyDetected(notify: Boolean) {}
        override suspend fun setNotifyStarted(notify: Boolean) {}
        override suspend fun setNotifyCompleted(notify: Boolean) {}
        override suspend fun setNotifyFailed(notify: Boolean) {}
        override suspend fun setFlagSecureEnabled(enabled: Boolean) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {}
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {}
    }

    private class FakeAuthManager : GoogleAuthManager {
        override val authState: StateFlow<AuthState> = MutableStateFlow(AuthState.CONNECTED)
        override suspend fun signInWithGoogle(activity: Activity) = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String) =
            AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context) = SilentTokenResult.Token("tok")
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) {}
        override suspend fun disconnect(context: Context) {}
    }

    private class FakeDriveRepo : DriveRepository {
        override suspend fun ensureBackupFolder(accessToken: String) = Result.success("folder_1")
        override suspend fun findFileByName(accessToken: String, folderId: String, filename: String) =
            Result.success<DriveFileMetadata?>(null)
        override suspend fun uploadFileMultipart(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            onProgress: suspend (Long, Long) -> Unit
        ) = Result.success(DriveUploadResult("drive_42", filename, fileSize))
        override suspend fun uploadFileResumable(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            existingSessionUri: String?,
            onSessionInitiated: suspend (String) -> Unit,
            onProgress: suspend (Long, Long) -> Unit
        ) = Result.success(DriveUploadResult("drive_42", filename, fileSize))
    }

    private class FakeRecordingDao : RecordingDao {
        val recordings = mutableMapOf<Long, RecordingEntity>()
        override suspend fun getAllSourceKeys(): List<String> = recordings.values.map { it.sourceKey }
        override suspend fun getReadyRecordingsWithoutUpload(): List<RecordingEntity> = emptyList()
        override suspend fun insertIgnore(recording: RecordingEntity) = 1L
        override suspend fun insert(recording: RecordingEntity) = 1L
        override suspend fun insertAll(recordings: List<RecordingEntity>) = emptyList<Long>()
        override suspend fun update(recording: RecordingEntity) { recordings[recording.recordingId] = recording }
        override suspend fun updateFileStatus(recordingId: Long, status: FileStatus) {}
        override suspend fun updateStatusAndChecksum(recordingId: Long, status: FileStatus, checksum: String) {}
        override suspend fun updateStatusChecksumAndReadyAt(recordingId: Long, status: FileStatus, checksum: String, readyAt: Long) {
            recordings[recordingId]?.let { recordings[recordingId] = it.copy(fileStatus = status, checksum = checksum, readyAt = readyAt) }
        }
        override fun getRecordingById(recordingId: Long) = flowOf(recordings[recordingId])
        override suspend fun getRecordingByIdDirect(recordingId: Long) = recordings[recordingId]
        override suspend fun getRecordingBySourceKey(sourceKey: String) = null
        override fun getRecordingsByStatus(status: FileStatus) = flowOf(emptyList<RecordingEntity>())
        override suspend fun getStuckOrStabilizingRecordings(): List<RecordingEntity> =
            recordings.values.filter { it.fileStatus == FileStatus.STABILIZING || it.fileStatus == FileStatus.DETECTED }
        override suspend fun countRecordingsOlderThan(timestamp: Long) = 0
        override fun observePreSetupSkippedCount(firstEnabledTs: Long) = flowOf(0)
        override suspend fun getPreSetupSkippedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override suspend fun getUnstartedPreSetupQueuedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override fun getAllRecordings() = flowOf(emptyList<RecordingEntity>())
        override suspend fun delete(recording: RecordingEntity) {}
        override suspend fun deleteAll() {}
    }

    private class FakeUploadDao : UploadDao {
        val uploads = mutableMapOf<String, UploadEntity>()
        override suspend fun insertIgnore(upload: UploadEntity): Long {
            uploads[upload.uploadId] = upload
            return 1L
        }
        override suspend fun insert(upload: UploadEntity) { uploads[upload.uploadId] = upload }
        override suspend fun insertAll(uploads: List<UploadEntity>) {}
        override suspend fun update(upload: UploadEntity) { uploads[upload.uploadId] = upload }
        override fun getUploadById(uploadId: String) = flowOf(uploads[uploadId])
        override suspend fun getUploadByIdSync(uploadId: String) = uploads[uploadId]
        override suspend fun updateUploadProgress(uploadId: String, status: UploadStatus, bytesUploaded: Long, startedAt: Long) {}
        override suspend fun markUploadingIfStillPending(uploadId: String, bytesUploaded: Long, startedAt: Long) = 0
        override suspend fun updateResumableSession(uploadId: String, sessionUri: String) {}
        override suspend fun updateBytesUploaded(uploadId: String, bytesUploaded: Long) {}
        override suspend fun updateUploadStatus(uploadId: String, status: UploadStatus) {}
        override suspend fun scheduleRetry(uploadId: String, lastFailureAt: Long, nextRetryAt: Long, errorMessage: String) {}
        override suspend fun updateRetryNextAttemptAt(uploadId: String, nextRetryAt: Long) {}
        override suspend fun markCompleted(uploadId: String, googleDriveFileId: String, completedAt: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(uploadStatus = UploadStatus.COMPLETED, googleDriveFileId = googleDriveFileId, uploadCompletedAt = completedAt) }
        }
        override suspend fun markUploadEnqueuedIfNull(recordingId: Long, enqueuedAt: Long) {}
        override suspend fun markUploadStartedIfNull(uploadId: String, startedAt: Long) {}
        override suspend fun markTokenReadyIfNull(uploadId: String, tokenReadyAt: Long) {}
        override suspend fun markFolderReadyIfNull(uploadId: String, folderReadyAt: Long) {}
        override suspend fun getNextPendingUpload(now: Long): UploadEntity? = null
        override suspend fun getNextPendingUploadExcluding(now: Long, excludedUploadIds: List<String>): UploadEntity? = null
        override suspend fun getOldestEligiblePendingUpload(now: Long): UploadEntity? = null
        override suspend fun getPendingUploadsCount() = 0
        override suspend fun getDuePendingUploadsCount(now: Long) = 0
        override suspend fun getMinNextRetryAt(): Long? = null
        override suspend fun hasDueRetryPending(now: Long) = false
        override suspend fun getRetryPendingUploads(): List<UploadEntity> = emptyList()
        override suspend fun resetStuckUploads(cutoffTimestamp: Long) = 0
        override suspend fun updateStatusAndErrorWithoutIncrementingRetry(uploadId: String, status: UploadStatus, errorMessage: String?) {}
        override suspend fun markFailedWithFinalError(uploadId: String, errorMessage: String) {}
        override suspend fun markFailedWithFailureTimestamp(uploadId: String, errorMessage: String, lastFailureAt: Long) {}
        override suspend fun getUploadByRecordingId(recordingId: Long) = uploads.values.firstOrNull { it.recordingId == recordingId }
        override fun getUploadsByStatus(status: UploadStatus) = flowOf(emptyList<UploadEntity>())
        override suspend fun countCompletedUploadsWithChecksum(checksum: String) = 0
        override fun getTotalRecordingsCount() = flowOf(0)
        override fun getUploadedCount() = flowOf(0)
        override fun getPendingCount() = flowOf(0)
        override fun getFailedCount() = flowOf(0)
        override fun getUploadedCountSince(minTimestamp: Long) = flowOf(0)
        override fun getPendingCountSince(minTimestamp: Long) = flowOf(0)
        override fun getFailedCountSince(minTimestamp: Long) = flowOf(0)
        override fun getLastSuccessfulBackupTimestamp() = flowOf<Long?>(null)
        override fun getLastSuccessfulBackupTimestampSince(minTimestamp: Long) = flowOf<Long?>(null)
        override fun getUploadedTotalBytesSince(minTimestamp: Long) = flowOf(0L)
        override fun getActiveUploading() = flowOf<RecordingWithUpload?>(null)
        override fun getRecentCompletedBackups(minTimestamp: Long, limit: Int) = flowOf(emptyList<RecordingWithUpload>())
        override fun getPagedHistory() = emptyPaging()
        override fun getPagedHistoryFiltered(status: UploadStatus) = emptyPaging()
        override fun getAllHistory() = flowOf(emptyList<RecordingWithUpload>())
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailed() = 0
        override fun getPagedHistoryWithFilters(status: UploadStatus?, startDate: Long?, endDate: Long?) = emptyPaging()
        override fun getSkippedCount() = flowOf(0)
        override fun getPagedSkippedHistory(startDate: Long?, endDate: Long?) = emptyPaging()
        override suspend fun deleteByRecordingId(recordingId: Long) {}
        override suspend fun deleteAll() {}
        private fun emptyPaging(): PagingSource<Int, RecordingWithUpload> = object : PagingSource<Int, RecordingWithUpload>() {
            override fun getRefreshKey(state: PagingState<Int, RecordingWithUpload>): Int? = null
            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, RecordingWithUpload> =
                LoadResult.Page(emptyList<RecordingWithUpload>(), null, null)
        }
    }
}
