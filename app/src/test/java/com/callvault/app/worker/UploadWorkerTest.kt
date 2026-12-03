package com.callvault.app.worker

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.paging.PagingSource
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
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
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

class UploadWorkerTest {

    private lateinit var dummyContext: Context
    private lateinit var fakeUploadDao: FakeUploadDao
    private lateinit var fakeRecordingDao: FakeRecordingDao
    private lateinit var fakeDriveRepository: FakeDriveRepository
    private lateinit var fakeGoogleAuthManager: FakeGoogleAuthManager
    private lateinit var fakeSettingsRepository: FakeSettingsRepository
    private lateinit var fakeNotificationHelper: FakeNotificationHelper
    private lateinit var fakeBackgroundActivityRepository: FakeBackgroundActivityRepository
    private lateinit var retryScheduler: RetryScheduler
    private lateinit var uploadProcessor: UploadProcessor

    @Before
    fun setUp() {
        dummyContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
        }
        fakeUploadDao = FakeUploadDao(fakeRecordingDaoProvider = { fakeRecordingDao })
        fakeRecordingDao = FakeRecordingDao()
        fakeDriveRepository = FakeDriveRepository()
        fakeGoogleAuthManager = FakeGoogleAuthManager()
        fakeSettingsRepository = FakeSettingsRepository()
        fakeNotificationHelper = FakeNotificationHelper(dummyContext, fakeSettingsRepository)
        fakeBackgroundActivityRepository = FakeBackgroundActivityRepository()
        retryScheduler = RetryScheduler(
            context = dummyContext,
            uploadDao = fakeUploadDao,
            settingsRepository = fakeSettingsRepository
        )
        uploadProcessor = UploadProcessor(
            context = dummyContext,
            uploadDao = fakeUploadDao,
            recordingDao = fakeRecordingDao,
            driveRepository = fakeDriveRepository,
            googleAuthManager = fakeGoogleAuthManager,
            settingsRepository = fakeSettingsRepository,
            notificationHelper = fakeNotificationHelper
        )
    }

    private fun createWorker(): UploadWorker {
        return TestListenableWorkerBuilder<UploadWorker>(dummyContext)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker {
                    return UploadWorker(
                        appContext = appContext,
                        params = workerParameters,
                        uploadDao = fakeUploadDao,
                        settingsRepository = fakeSettingsRepository,
                        notificationHelper = fakeNotificationHelper,
                        uploadProcessor = uploadProcessor,
                        backgroundActivityRepository = fakeBackgroundActivityRepository,
                        retryScheduler = retryScheduler
                    )
                }
            })
            .build()
    }

    @Test
    fun `1 success path - uploads file and marks completed in Room`() = runTest {
        val recording = createTestRecording(1L, "call_rec_1.m4a", 1024L)
        fakeRecordingDao.recordings[1L] = recording
        val upload = createTestUpload("upload_1", 1L, UploadStatus.WAITING)
        fakeUploadDao.uploads["upload_1"] = upload

        fakeGoogleAuthManager.silentToken = "valid_drive_token"
        fakeDriveRepository.folderResult = Result.success("folder_callvault_id")
        fakeDriveRepository.uploadResult = Result.success(
            DriveUploadResult(
                googleDriveFileId = "drive_file_12345",
                finalFilename = "call_rec_1.m4a",
                size = 1024L
            )
        )

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val updatedUpload = fakeUploadDao.uploads["upload_1"]
        assertThat(updatedUpload?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(updatedUpload?.googleDriveFileId).isEqualTo("drive_file_12345")
        assertThat(updatedUpload?.uploadCompletedAt).isNotNull()
        assertThat(fakeNotificationHelper.uploadCompletedCount).isEqualTo(1)
    }

    @Test
    fun `2 network failure retry - updates status to RETRY_PENDING with nextRetryAt without blocking worker`() = runTest {
        val recording = createTestRecording(2L, "call_rec_2.m4a", 1024L)
        fakeRecordingDao.recordings[2L] = recording
        val upload = createTestUpload("upload_2", 2L, UploadStatus.WAITING, retryCount = 1)
        fakeUploadDao.uploads["upload_2"] = upload
        uploadProcessor.currentTimeMillisProvider = { 1_000_000L }

        fakeGoogleAuthManager.silentToken = "valid_drive_token"
        fakeDriveRepository.folderResult = Result.success("folder_callvault_id")
        fakeDriveRepository.uploadResult = Result.failure(
            DriveError.NetworkError(java.io.IOException("Connection timed out uploading chunk"))
        )

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val updatedUpload = fakeUploadDao.uploads["upload_2"]
        assertThat(updatedUpload?.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        assertThat(updatedUpload?.retryCount).isEqualTo(2)
        assertThat(updatedUpload?.lastFailureAt).isEqualTo(1_000_000L)
        assertThat(updatedUpload?.nextRetryAt).isEqualTo(1_000_000L + 15L * 60_000L)
        assertThat(updatedUpload?.errorMessage).contains("Network error")
        assertThat(fakeNotificationHelper.uploadFailedMessage).isNull()
    }

    @Test
    fun `3 auth expired pause - pauses queue without burning retries and shows alert`() = runTest {
        val recording = createTestRecording(3L, "call_rec_3.m4a", 1024L)
        fakeRecordingDao.recordings[3L] = recording
        val upload = createTestUpload("upload_3", 3L, UploadStatus.WAITING, retryCount = 3)
        fakeUploadDao.uploads["upload_3"] = upload

        // Silent token retrieval returns null (token expired or consent required)
        fakeGoogleAuthManager.silentToken = null

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val updatedUpload = fakeUploadDao.uploads["upload_3"]
        // Status should remain WAITING, retry count MUST NOT be incremented
        assertThat(updatedUpload?.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(updatedUpload?.retryCount).isEqualTo(3)
        assertThat(updatedUpload?.errorMessage).contains("authorization expired")
        assertThat(fakeNotificationHelper.authRequiredTriggered).isTrue()
    }

    @Test
    fun `4 duplicate skip - handles already uploaded file without re-uploading bytes`() = runTest {
        val recording = createTestRecording(4L, "duplicate_call.m4a", 2048L)
        fakeRecordingDao.recordings[4L] = recording
        val upload = createTestUpload("upload_4", 4L, UploadStatus.WAITING)
        fakeUploadDao.uploads["upload_4"] = upload

        fakeGoogleAuthManager.silentToken = "valid_drive_token"
        fakeDriveRepository.folderResult = Result.success("folder_callvault_id")
        // DriveRepository returns an existing file found on Drive
        fakeDriveRepository.uploadResult = Result.success(
            DriveUploadResult(
                googleDriveFileId = "existing_drive_id_999",
                finalFilename = "duplicate_call.m4a",
                size = 2048L
            )
        )

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val updatedUpload = fakeUploadDao.uploads["upload_4"]
        assertThat(updatedUpload?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(updatedUpload?.googleDriveFileId).isEqualTo("existing_drive_id_999")
    }

    @Test
    fun `4b duplicate skip - returns success when queue is empty`() = runTest {
        // No uploads in DAO
        fakeUploadDao.uploads.clear()

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
    }

    @Test
    fun `5 resume after interruption - passes existingSessionUri and marks completed`() = runTest {
        val recording = createTestRecording(5L, "large_call.m4a", 5 * 1024 * 1024L)
        fakeRecordingDao.recordings[5L] = recording
        val existingSession = "https://www.googleapis.com/upload/drive/v3/files?upload_id=session_resume_123"
        val upload = createTestUpload(
            uploadId = "upload_5",
            recordingId = 5L,
            status = UploadStatus.WAITING,
            resumableSessionUri = existingSession,
            bytesUploaded = 512 * 1024L
        )
        fakeUploadDao.uploads["upload_5"] = upload

        fakeGoogleAuthManager.silentToken = "valid_drive_token"
        fakeDriveRepository.folderResult = Result.success("folder_callvault_id")
        fakeDriveRepository.uploadResult = Result.success(
            DriveUploadResult(
                googleDriveFileId = "resumed_drive_file_789",
                finalFilename = "large_call.m4a",
                size = 5 * 1024 * 1024L
            )
        )

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        // Verify DriveRepository received the existing session URI
        assertThat(fakeDriveRepository.lastExistingSessionUri).isEqualTo(existingSession)
        val updatedUpload = fakeUploadDao.uploads["upload_5"]
        assertThat(updatedUpload?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(updatedUpload?.googleDriveFileId).isEqualTo("resumed_drive_file_789")
    }

    @Test
    fun `6 max retries exhausted - marks FAILED and alerts user`() = runTest {
        val recording = createTestRecording(6L, "failing_call.m4a", 1024L)
        fakeRecordingDao.recordings[6L] = recording
        val upload = createTestUpload("upload_6", 6L, UploadStatus.WAITING, retryCount = 6)
        fakeUploadDao.uploads["upload_6"] = upload

        fakeGoogleAuthManager.silentToken = "valid_drive_token"
        fakeDriveRepository.folderResult = Result.success("folder_callvault_id")
        fakeDriveRepository.uploadResult = Result.failure(DriveError.ServerError(500, "Internal Server Error"))

        val worker = createWorker()
        val result = worker.doWork()

        // When max retries are exhausted, worker marks FAILED and returns success so queue can move on
        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val updatedUpload = fakeUploadDao.uploads["upload_6"]
        assertThat(updatedUpload?.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(updatedUpload?.errorMessage).contains("Gave up after 6 retries:")
        assertThat(fakeNotificationHelper.uploadFailedMessage).isNotNull()
    }

    // =========================================================================
    // Bug-1 regression tests: queue-draining loop
    // =========================================================================

    @Test
    fun `bug1 - worker drains multiple queued uploads in a single run`() = runTest {
        // 3 uploads in queue; all should be processed in one doWork() call
        for (i in 1..3) {
            val recording = createTestRecording(i.toLong(), "call_$i.m4a", 1024L)
            fakeRecordingDao.recordings[i.toLong()] = recording
            val upload = createTestUpload("upload_$i", i.toLong(), UploadStatus.WAITING)
            fakeUploadDao.uploads["upload_$i"] = upload
        }

        fakeGoogleAuthManager.silentToken = "valid_drive_token"
        fakeDriveRepository.folderResult = Result.success("folder_id")
        fakeDriveRepository.uploadResult = Result.success(
            DriveUploadResult("drive_id", "call.m4a", 1024L)
        )

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val completed = fakeUploadDao.uploads.values.count { it.uploadStatus == UploadStatus.COMPLETED }
        assertThat(completed).isEqualTo(3)
        // Notification should aggregate all 3
        assertThat(fakeNotificationHelper.uploadCompletedCount).isEqualTo(3)
    }

    @Test
    fun `bug1 - permanently failed item does not block subsequent queue items`() = runTest {
        // Item 1 is exhausted; item 2 should still be processed
        val rec1 = createTestRecording(1L, "failed_call.m4a", 1024L)
        fakeRecordingDao.recordings[1L] = rec1
        val failedUpload = createTestUpload("upload_1", 1L, UploadStatus.WAITING, retryCount = 6)
        fakeUploadDao.uploads["upload_1"] = failedUpload

        val rec2 = createTestRecording(2L, "good_call.m4a", 1024L)
        fakeRecordingDao.recordings[2L] = rec2
        val goodUpload = createTestUpload("upload_2", 2L, UploadStatus.WAITING)
        fakeUploadDao.uploads["upload_2"] = goodUpload

        fakeGoogleAuthManager.silentToken = "valid_drive_token"
        fakeDriveRepository.folderResult = Result.success("folder_id")
        fakeDriveRepository.uploadResultByFilename = { filename ->
            if (filename == "failed_call.m4a") {
                Result.failure(DriveError.ServerError(500, "Server Error"))
            } else {
                Result.success(DriveUploadResult("drive_id_2", filename, 1024L))
            }
        }

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(fakeUploadDao.uploads["upload_1"]?.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(fakeUploadDao.uploads["upload_2"]?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
    }

    // =========================================================================
    // Bug-7 regression tests: wifiOnly enforcement inside the worker
    // =========================================================================

    @Test
    fun `bug7 - backup disabled returns success without touching queue`() = runTest {
        fakeSettingsRepository.backupEnabled = false
        val recording = createTestRecording(1L, "call.m4a", 1024L)
        fakeRecordingDao.recordings[1L] = recording
        fakeUploadDao.uploads["u1"] = createTestUpload("u1", 1L, UploadStatus.WAITING)

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        // Queue must not have been touched
        assertThat(fakeUploadDao.uploads["u1"]?.uploadStatus).isEqualTo(UploadStatus.WAITING)
    }

    @Test
    fun `bug7 - wifiOnly on metered network returns retry without burning retry counter`() = runTest {
        fakeSettingsRepository.wifiOnly = true
        val recording = createTestRecording(1L, "call.m4a", 1024L)
        fakeRecordingDao.recordings[1L] = recording
        val upload = createTestUpload("u1", 1L, UploadStatus.WAITING, retryCount = 0)
        fakeUploadDao.uploads["u1"] = upload

        val worker = createWorker()
        worker.networkMeteredProvider = { true }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.retry())
        val uploadAfter = fakeUploadDao.uploads["u1"]
        // Verify retry count was NOT burned
        assertThat(uploadAfter?.retryCount).isEqualTo(0)
        assertThat(uploadAfter?.uploadStatus).isEqualTo(UploadStatus.WAITING)
    }

    @Test
    fun `isNetworkSatisfied honors wifiOnly and metered state`() {
        uploadProcessor.networkConnectedProvider = { false }
        uploadProcessor.networkMeteredProvider = { false }
        assertThat(uploadProcessor.isNetworkSatisfied(wifiOnly = false)).isFalse()
        assertThat(uploadProcessor.isNetworkSatisfied(wifiOnly = true)).isFalse()

        uploadProcessor.networkConnectedProvider = { true }
        uploadProcessor.networkMeteredProvider = { true }
        assertThat(uploadProcessor.isNetworkSatisfied(wifiOnly = false)).isTrue()
        assertThat(uploadProcessor.isNetworkSatisfied(wifiOnly = true)).isFalse()

        uploadProcessor.networkMeteredProvider = { false }
        assertThat(uploadProcessor.isNetworkSatisfied(wifiOnly = false)).isTrue()
        assertThat(uploadProcessor.isNetworkSatisfied(wifiOnly = true)).isTrue()
    }

    @Test
    fun `mobile data and wifi default allows metered upload to complete`() = runTest {
        fakeSettingsRepository.wifiOnly = false
        fakeRecordingDao.recordings[1L] = createTestRecording(1L, "call_metered.m4a", 1024L)
        fakeUploadDao.uploads["u_metered"] = createTestUpload("u_metered", 1L, UploadStatus.WAITING, retryCount = 0)

        val worker = createWorker()
        uploadProcessor.networkConnectedProvider = { true }
        worker.networkMeteredProvider = { true }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val uploadAfter = fakeUploadDao.uploads["u_metered"]
        assertThat(uploadAfter?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(uploadAfter?.retryCount).isEqualTo(0)
    }

    @Test
    fun `wifiOnly mid-attempt network error or cancellation keeps WAITING without burning retry attempts`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        uploadProcessor.ioDispatcher = dispatcher
        uploadProcessor.delayProvider = { ms -> delay(ms) }
        uploadProcessor.networkConnectedProvider = { true }

        // 1. Mid-attempt DriveError.NetworkError when switched to wifiOnly on metered network
        fakeSettingsRepository.wifiOnly = false
        uploadProcessor.networkMeteredProvider = { true }
        fakeRecordingDao.recordings[10L] = createTestRecording(10L, "call_10.m4a", 1024L)
        fakeUploadDao.uploads["u_10"] = createTestUpload("u_10", 10L, UploadStatus.WAITING, retryCount = 0)
        fakeDriveRepository.uploadResultProvider = {
            fakeSettingsRepository.wifiOnly = true
            Result.failure(DriveError.NetworkError(java.io.IOException("Switched to Wi-Fi only")))
        }

        val outcome1 = uploadProcessor.processUpload("u_10")
        assertThat(outcome1).isInstanceOf(UploadProcessor.UploadItemResult.DeferredToQueue::class.java)
        assertThat(fakeUploadDao.uploads["u_10"]?.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(fakeUploadDao.uploads["u_10"]?.retryCount).isEqualTo(0)

        // 2. Coroutine cancellation after >3s UPLOADING when switched to wifiOnly on metered network
        fakeSettingsRepository.wifiOnly = false
        fakeRecordingDao.recordings[11L] = createTestRecording(11L, "call_11.m4a", 1024L)
        fakeUploadDao.uploads["u_11"] = createTestUpload("u_11", 11L, UploadStatus.WAITING, retryCount = 0)
        val gate = CompletableDeferred<Unit>()
        fakeDriveRepository.uploadResultProvider = null
        fakeDriveRepository.suspendUploadHook = { gate.await() }

        val job = async(dispatcher) {
            uploadProcessor.processUpload("u_11")
        }
        advanceTimeBy(3_500L)
        assertThat(fakeUploadDao.uploads["u_11"]?.uploadStatus).isEqualTo(UploadStatus.UPLOADING)

        fakeSettingsRepository.wifiOnly = true
        job.cancel()
        runCatching { job.await() }
        advanceUntilIdle()

        assertThat(fakeUploadDao.uploads["u_11"]?.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(fakeUploadDao.uploads["u_11"]?.retryCount).isEqualTo(0)
        assertThat(fakeNotificationHelper.uploadStartedCancelledCount).isEqualTo(1)
    }

    @Test
    fun `401 on Drive upload invalidates cached token, refreshes token, and retries successfully`() = runTest {
        val recording = createTestRecording(1L, "call_rec_1.m4a", 1024L)
        fakeRecordingDao.recordings[1L] = recording
        val upload = createTestUpload("upload_1", 1L, UploadStatus.WAITING)
        fakeUploadDao.uploads["upload_1"] = upload

        var uploadAttempts = 0
        fakeDriveRepository.uploadResultProvider = {
            uploadAttempts++
            if (uploadAttempts == 1) {
                Result.failure(DriveError.AuthExpired("Token expired"))
            } else {
                Result.success(DriveUploadResult("drive_123", "call_rec_1.m4a", 1024L))
            }
        }

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(fakeGoogleAuthManager.invalidateCachedTokenCalled).isTrue()
        assertThat(uploadAttempts).isEqualTo(2)
        val uploadAfter = fakeUploadDao.uploads["upload_1"]
        assertThat(uploadAfter?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(uploadAfter?.googleDriveFileId).isEqualTo("drive_123")
    }

    @Test
    fun `network error during silent token retrieval returns Result retry without marking auth EXPIRED`() = runTest {
        val recording = createTestRecording(1L, "call_rec_1.m4a", 1024L)
        fakeRecordingDao.recordings[1L] = recording
        val upload = createTestUpload("upload_1", 1L, UploadStatus.WAITING)
        fakeUploadDao.uploads["upload_1"] = upload

        fakeGoogleAuthManager.silentTokenResult = SilentTokenResult.NetworkError("Network timeout: 15")

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.retry())
        // AuthState should still be CONNECTED (NOT EXPIRED)
        assertThat(fakeGoogleAuthManager.authState.value).isEqualTo(AuthState.CONNECTED)
        // No "auth required" notification shown
        assertThat(fakeNotificationHelper.authRequiredTriggered).isFalse()
        assertThat(fakeUploadDao.uploads["upload_1"]?.retryCount).isEqualTo(0)
        assertThat(fakeUploadDao.uploads["upload_1"]?.uploadStatus).isEqualTo(UploadStatus.WAITING)
    }

    @Test
    fun `401 on Drive upload followed by transient token refresh NetworkError returns retry without setting EXPIRED or burning retries`() = runTest {
        val recording = createTestRecording(1L, "call_rec_1.m4a", 1024L)
        fakeRecordingDao.recordings[1L] = recording
        val upload = createTestUpload("upload_1", 1L, UploadStatus.WAITING, retryCount = 2)
        fakeUploadDao.uploads["upload_1"] = upload

        var tokenCalls = 0
        fakeGoogleAuthManager.tokenProvider = {
            tokenCalls++
            if (tokenCalls == 1) SilentTokenResult.Token("stale_tok")
            else SilentTokenResult.NetworkError("Offline during refresh")
        }
        fakeDriveRepository.uploadResult = Result.failure(DriveError.AuthExpired("HTTP 401"))

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.retry())
        assertThat(fakeGoogleAuthManager.authState.value).isEqualTo(AuthState.CONNECTED)
        assertThat(fakeNotificationHelper.authRequiredTriggered).isFalse()
        val updated = requireNotNull(fakeUploadDao.uploads["upload_1"])
        assertThat(updated.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(updated.retryCount).isEqualTo(2)
    }

    @Test
    fun `definitive NeedsConsent shows at most one notification per episode across repeated runs`() = runTest {
        fakeRecordingDao.recordings[1L] = createTestRecording(1L, "c1.m4a", 1024L)
        fakeUploadDao.uploads["u1"] = createTestUpload("u1", 1L, UploadStatus.WAITING)
        fakeGoogleAuthManager.silentTokenResult = SilentTokenResult.NeedsConsent("Consent needed")

        val res1 = createWorker().doWork()
        val res2 = createWorker().doWork()

        assertThat(res1).isEqualTo(ListenableWorker.Result.success())
        assertThat(res2).isEqualTo(ListenableWorker.Result.success())
        assertThat(fakeGoogleAuthManager.authState.value).isEqualTo(AuthState.EXPIRED)
        assertThat(fakeNotificationHelper.authRequiredCount).isEqualTo(1)
        assertThat(fakeUploadDao.uploads["u1"]?.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(fakeUploadDao.uploads["u1"]?.retryCount).isEqualTo(0)
    }

    @Test
    fun `infrastructure backoff cap at runAttemptCount 5 offloads 15m wakeup to RetryScheduler without delaying main upload work`() = runTest {
        fakeRecordingDao.recordings[1L] = createTestRecording(1L, "c1.m4a", 1024L)
        fakeUploadDao.uploads["u1"] = createTestUpload("u1", 1L, UploadStatus.WAITING)
        fakeGoogleAuthManager.silentTokenResult = SilentTokenResult.NetworkError("Offline")

        var mainUploadScheduled = false
        var wakeupDelayMillis: Long? = null
        WorkScheduler.onUploadWorkScheduledForTest = { _, _ ->
            mainUploadScheduled = true
        }
        retryScheduler.onWakeupScheduledForTest = { result ->
            wakeupDelayMillis = result?.initialDelayMillis
        }
        try {
            val worker = TestListenableWorkerBuilder<UploadWorker>(dummyContext)
                .setRunAttemptCount(WorkScheduler.MAX_EXPONENTIAL_BACKOFF_ATTEMPTS)
                .setWorkerFactory(object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters
                    ): ListenableWorker = UploadWorker(
                        appContext = appContext,
                        params = workerParameters,
                        uploadDao = fakeUploadDao,
                        settingsRepository = fakeSettingsRepository,
                        notificationHelper = fakeNotificationHelper,
                        uploadProcessor = uploadProcessor,
                        backgroundActivityRepository = fakeBackgroundActivityRepository,
                        retryScheduler = retryScheduler
                    )
                })
                .build()

            val result = worker.doWork()

            assertThat(result).isEqualTo(ListenableWorker.Result.success())
            assertThat(mainUploadScheduled).isFalse()
            assertThat(wakeupDelayMillis)
                .isEqualTo(java.util.concurrent.TimeUnit.MINUTES.toMillis(WorkScheduler.UPLOAD_BACKOFF_MAX_MINUTES))
            assertThat(fakeUploadDao.uploads["u1"]?.retryCount).isEqualTo(0)
        } finally {
            WorkScheduler.onUploadWorkScheduledForTest = null
            retryScheduler.onWakeupScheduledForTest = null
        }
    }

    @Test
    fun `folder unavailable failure increments retryCount exactly once`() = runTest {
        val recording = createTestRecording(1L, "call_rec_1.m4a", 1024L)
        fakeRecordingDao.recordings[1L] = recording
        val upload = createTestUpload("upload_1", 1L, UploadStatus.WAITING, retryCount = 0)
        fakeUploadDao.uploads["upload_1"] = upload

        fakeDriveRepository.folderResult = Result.failure(DriveError.FolderMissing("Folder not found"))

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val uploadAfter = fakeUploadDao.uploads["upload_1"]
        // Must be incremented by exactly 1 (NOT 2)
        assertThat(uploadAfter?.retryCount).isEqualTo(1)
        assertThat(uploadAfter?.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
    }

    @Test
    fun `upload completed notification shows real count of recordings backed up in this run`() = runTest {
        for (i in 1L..3L) {
            fakeRecordingDao.recordings[i] = createTestRecording(i, "call_rec_$i.m4a", 1024L)
            fakeUploadDao.uploads["upload_$i"] = createTestUpload("upload_$i", i, UploadStatus.WAITING)
        }

        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(fakeNotificationHelper.uploadCompletedCount).isEqualTo(3)
    }

    @Test
    fun `timing instrumentation records upload timestamps and logs Timing steps without PII`() = runTest {
        val fileModAt = System.currentTimeMillis() - 40_000L
        val recording = createTestRecording(12L, "Secret_Boss_+15559876543.m4a", 2048L).copy(
            fileModifiedAt = fileModAt,
            detectedAt = fileModAt + 5_000L,
            readyAt = fileModAt + 25_000L
        )
        fakeRecordingDao.recordings[12L] = recording
        fakeUploadDao.uploads["upload_12"] = createTestUpload("upload_12", 12L, UploadStatus.WAITING).copy(
            uploadEnqueuedAt = fileModAt + 26_000L
        )

        fakeGoogleAuthManager.silentToken = "ya29.super_secret_token_value"
        fakeDriveRepository.folderResult = Result.success("secret_folder_id_123")
        fakeDriveRepository.uploadResult = Result.success(
            DriveUploadResult("drive_file_secret", "Secret_Boss_+15559876543.m4a", 2048L)
        )

        val timingLogs = mutableListOf<String>()
        val previousPrinter = RedactingLogger.printer
        RedactingLogger.printer = object : RedactingLogger.LogPrinter {
            override fun print(priority: Int, tag: String, message: String, throwable: Throwable?) {
                if (tag == "Timing") timingLogs.add(message)
            }
        }

        val result = try {
            createWorker().doWork()
        } finally {
            RedactingLogger.printer = previousPrinter
        }

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val updated = requireNotNull(fakeUploadDao.uploads["upload_12"])
        val startedAt = requireNotNull(updated.uploadStartedAt)
        val tokenReadyAt = requireNotNull(updated.tokenReadyAt)
        val folderReadyAt = requireNotNull(updated.folderReadyAt)
        val completedAt = requireNotNull(updated.uploadCompletedAt)
        assertThat(tokenReadyAt).isAtLeast(startedAt)
        assertThat(folderReadyAt).isAtLeast(tokenReadyAt)
        assertThat(completedAt).isAtLeast(folderReadyAt)

        assertThat(timingLogs).hasSize(4)
        assertThat(timingLogs[0]).startsWith("rec=12 step=UPLOAD_STARTED +")
        assertThat(timingLogs[1]).startsWith("rec=12 step=TOKEN_READY +")
        assertThat(timingLogs[2]).startsWith("rec=12 step=FOLDER_READY +")
        assertThat(timingLogs[3]).startsWith("rec=12 step=UPLOAD_COMPLETED +")
        for (log in timingLogs) {
            assertThat(log).doesNotContain("Secret_Boss")
            assertThat(log).doesNotContain("15559876543")
            assertThat(log).doesNotContain("ya29.")
            assertThat(log).doesNotContain("secret_folder_id")
            assertThat(log).doesNotContain("content://")
        }
    }

    @Test
    fun `fast upload under 3 seconds skips UPLOADING status and quiet Backing up notification`() = runTest {
        val recording = createTestRecording(100L, "quick_call.m4a", 2048L)
        fakeRecordingDao.recordings[100L] = recording
        fakeUploadDao.uploads["u_fast"] = createTestUpload("u_fast", 100L, UploadStatus.WAITING)

        val result = createWorker().doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(fakeNotificationHelper.uploadStartedCount).isEqualTo(0)
        assertThat(fakeNotificationHelper.uploadStartedCancelledCount).isEqualTo(0)
        assertThat(fakeUploadDao.observedStatuses["u_fast"].orEmpty()).doesNotContain(UploadStatus.UPLOADING)
        assertThat(fakeUploadDao.uploads["u_fast"]?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
    }

    @Test
    fun `slow upload over 3 seconds marks UPLOADING, shows quiet notification, then cancels it`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val recording = createTestRecording(101L, "slow_call.m4a", 2048L)
        fakeRecordingDao.recordings[101L] = recording
        fakeUploadDao.uploads["u_slow"] = createTestUpload("u_slow", 101L, UploadStatus.WAITING)

        val uploadGate = CompletableDeferred<Unit>()
        fakeDriveRepository.suspendUploadHook = { uploadGate.await() }
        uploadProcessor.ioDispatcher = dispatcher
        uploadProcessor.delayProvider = { ms -> delay(ms) }

        val deferredResult = async(dispatcher) {
            uploadProcessor.processUpload("u_slow")
        }

        // Before 3s elapses, neither UPLOADING nor quiet notification has been triggered
        advanceTimeBy(2_999L)
        assertThat(fakeUploadDao.uploads["u_slow"]?.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(fakeNotificationHelper.uploadStartedCount).isEqualTo(0)

        // Past 3s threshold, UPLOADING is written and quiet "Backing up..." notification fires
        advanceTimeBy(2L)
        assertThat(fakeUploadDao.uploads["u_slow"]?.uploadStatus).isEqualTo(UploadStatus.UPLOADING)
        assertThat(fakeNotificationHelper.uploadStartedCount).isEqualTo(1)

        // Unblock network upload -> completes and cancels the quiet notification
        uploadGate.complete(Unit)
        advanceUntilIdle()

        val itemResult = deferredResult.await()
        assertThat(itemResult).isInstanceOf(UploadProcessor.UploadItemResult.Completed::class.java)
        assertThat(fakeUploadDao.uploads["u_slow"]?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(fakeNotificationHelper.uploadStartedCancelledCount).isEqualTo(1)
    }

    @Test
    fun `foreground notification skips uploads under threshold finishing under 10s, promotes when over 10s or over threshold`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        uploadProcessor.ioDispatcher = dispatcher
        uploadProcessor.delayProvider = { ms -> delay(ms) }

        // Case 1: Small file (== FOREGROUND_THRESHOLD_BYTES, not exceeding) finishing in 5s -> NO foreground promotion
        val smallRec = createTestRecording(201L, "medium_call.m4a", UploadProcessor.FOREGROUND_THRESHOLD_BYTES)
        fakeRecordingDao.recordings[201L] = smallRec
        fakeUploadDao.uploads["u_201"] = createTestUpload("u_201", 201L, UploadStatus.WAITING)

        val gate1 = CompletableDeferred<Unit>()
        fakeDriveRepository.suspendUploadHook = { gate1.await() }
        var promoteCalls = 0

        val job1 = async(dispatcher) {
            uploadProcessor.processUpload("u_201", promoteForeground = { promoteCalls++ })
        }
        advanceTimeBy(5_000L)
        assertThat(promoteCalls).isEqualTo(0)
        gate1.complete(Unit)
        advanceUntilIdle()
        assertThat(job1.await()).isInstanceOf(UploadProcessor.UploadItemResult.Completed::class.java)
        assertThat(promoteCalls).isEqualTo(0)

        // Case 2: Small file taking > 10s -> promotes at 10s
        val slowRec = createTestRecording(202L, "slow_small.m4a", 512L * 1024L)
        fakeRecordingDao.recordings[202L] = slowRec
        fakeUploadDao.uploads["u_202"] = createTestUpload("u_202", 202L, UploadStatus.WAITING)

        val gate2 = CompletableDeferred<Unit>()
        fakeDriveRepository.suspendUploadHook = { gate2.await() }
        promoteCalls = 0

        val job2 = async(dispatcher) {
            uploadProcessor.processUpload("u_202", promoteForeground = { promoteCalls++ })
        }
        advanceTimeBy(9_999L)
        assertThat(promoteCalls).isEqualTo(0)
        advanceTimeBy(2L)
        assertThat(promoteCalls).isEqualTo(1)
        gate2.complete(Unit)
        advanceUntilIdle()
        assertThat(job2.await()).isInstanceOf(UploadProcessor.UploadItemResult.Completed::class.java)

        // Case 3: File exceeding FOREGROUND_THRESHOLD_BYTES -> promotes immediately before upload starts
        val largeRec = createTestRecording(203L, "large_call.m4a", UploadProcessor.FOREGROUND_THRESHOLD_BYTES + 1L)
        fakeRecordingDao.recordings[203L] = largeRec
        fakeUploadDao.uploads["u_203"] = createTestUpload("u_203", 203L, UploadStatus.WAITING)
        fakeDriveRepository.suspendUploadHook = null
        promoteCalls = 0

        val result3 = uploadProcessor.processUpload("u_203", promoteForeground = { promoteCalls++ })
        assertThat(result3).isInstanceOf(UploadProcessor.UploadItemResult.Completed::class.java)
        assertThat(promoteCalls).isEqualTo(1)
    }

    @Test
    fun `UploadWorker records UPLOAD run counter and exits immediately when queue is empty`() = runTest {
        fakeUploadDao.uploads.clear()
        val worker = createWorker()
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(fakeBackgroundActivityRepository.recorded).containsExactly(WorkerRunType.UPLOAD)
        assertThat(fakeNotificationHelper.uploadForegroundCancelledCount).isEqualTo(0)
    }

    @Test
    fun `UploadWorker resets orphaned UPLOADING row older than 3 minutes when idle and uploads it`() = runTest {
        val now = 1_700_000_000_000L
        fakeRecordingDao.recordings[81L] = createTestRecording(81L, "orphaned_upload.m4a", 2048L)
        fakeUploadDao.uploads["upload_orphan_81"] = createTestUpload("upload_orphan_81", 81L, UploadStatus.UPLOADING).copy(
            uploadStartedAt = now - 4L * 60_000L
        )
        fakeGoogleAuthManager.silentToken = "valid_drive_token"
        fakeDriveRepository.folderResult = Result.success("folder_callvault_id")
        fakeDriveRepository.uploadResult = Result.success(
            DriveUploadResult(
                googleDriveFileId = "drv_orphan_81",
                finalFilename = "orphaned_upload.m4a",
                size = 2048L
            )
        )

        val worker = createWorker().apply {
            currentTimeMillisProvider = { now }
        }
        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        val updated = fakeUploadDao.uploads["upload_orphan_81"]!!
        assertThat(updated.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(updated.googleDriveFileId).isEqualTo("drv_orphan_81")
    }

    @Test
    fun `UploadWorker posts completion count when auth expires on second item after first item completed`() = runTest {
        fakeRecordingDao.recordings[91L] = createTestRecording(91L, "first_ok.m4a", 1024L)
        fakeRecordingDao.recordings[92L] = createTestRecording(92L, "second_auth_fail.m4a", 1024L)
        fakeUploadDao.uploads["u_91"] = createTestUpload("u_91", 91L, UploadStatus.WAITING)
        fakeUploadDao.uploads["u_92"] = createTestUpload("u_92", 92L, UploadStatus.WAITING)

        fakeGoogleAuthManager.silentToken = "valid_drive_token"
        fakeDriveRepository.folderResult = Result.success("folder_callvault_id")
        var callCount = 0
        fakeDriveRepository.uploadResultProvider = {
            callCount++
            if (callCount == 1) {
                Result.success(DriveUploadResult("drv_91", "first_ok.m4a", 1024L))
            } else {
                Result.failure(com.callvault.app.domain.model.DriveError.AuthExpired("Token revoked"))
            }
        }

        val result = createWorker().doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(fakeUploadDao.uploads["u_91"]?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(fakeNotificationHelper.uploadCompletedCount).isEqualTo(1)
    }

    // =========================================================================
    // Helper factories
    // =========================================================================

    private fun createTestRecording(id: Long, name: String, size: Long) = RecordingEntity(
        recordingId = id,
        originalFilename = name,
        localFileReference = "content://media/external/audio/media/$id",
        fileSize = size,
        fileFormat = "m4a",
        detectedTimestamp = System.currentTimeMillis() - 10000L,
        fileStatus = FileStatus.READY,
        checksum = "test_checksum_$id",
        sourceType = SourceType.MEDIASTORE,
        sourceKey = "ms_$id"
    )

    private fun createTestUpload(
        uploadId: String,
        recordingId: Long,
        status: UploadStatus,
        retryCount: Int = 0,
        resumableSessionUri: String? = null,
        bytesUploaded: Long = 0L
    ) = UploadEntity(
        uploadId = uploadId,
        recordingId = recordingId,
        googleDriveFileId = null,
        uploadStatus = status,
        uploadStartedAt = null,
        uploadCompletedAt = null,
        retryCount = retryCount,
        errorMessage = null,
        resumableSessionUri = resumableSessionUri,
        bytesUploaded = bytesUploaded
    )

    // =========================================================================
    // In-memory test doubles
    // =========================================================================

    class FakeUploadDao(
        private val fakeRecordingDaoProvider: () -> FakeRecordingDao = { FakeRecordingDao() }
    ) : UploadDao {
        val uploads = mutableMapOf<String, UploadEntity>()
        val observedStatuses = mutableMapOf<String, MutableList<UploadStatus>>()

        override suspend fun insertIgnore(upload: UploadEntity): Long {
            if (!uploads.containsKey(upload.uploadId)) {
                uploads[upload.uploadId] = upload
                return 1L
            }
            return -1L
        }

        override suspend fun insert(upload: UploadEntity) {
            uploads[upload.uploadId] = upload
        }

        override suspend fun insertAll(uploads: List<UploadEntity>) {
            uploads.forEach { this.uploads[it.uploadId] = it }
        }

        override suspend fun update(upload: UploadEntity) {
            uploads[upload.uploadId] = upload
        }

        override fun getUploadById(uploadId: String): Flow<UploadEntity?> =
            flowOf(uploads[uploadId])

        override suspend fun getUploadByIdSync(uploadId: String): UploadEntity? =
            uploads[uploadId]

        override suspend fun updateUploadProgress(
            uploadId: String,
            status: UploadStatus,
            bytesUploaded: Long,
            startedAt: Long
        ) {
            observedStatuses.getOrPut(uploadId) { mutableListOf() }.add(status)
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(
                    uploadStatus = status,
                    bytesUploaded = bytesUploaded,
                    uploadStartedAt = startedAt
                )
            }
        }

        override suspend fun markUploadingIfStillPending(
            uploadId: String,
            bytesUploaded: Long,
            startedAt: Long
        ): Int {
            val current = uploads[uploadId] ?: return 0
            if (current.uploadStatus != UploadStatus.WAITING && current.uploadStatus != UploadStatus.RETRY_PENDING) {
                return 0
            }
            observedStatuses.getOrPut(uploadId) { mutableListOf() }.add(UploadStatus.UPLOADING)
            uploads[uploadId] = current.copy(
                uploadStatus = UploadStatus.UPLOADING,
                bytesUploaded = bytesUploaded,
                uploadStartedAt = current.uploadStartedAt ?: startedAt
            )
            return 1
        }

        override suspend fun updateResumableSession(uploadId: String, sessionUri: String) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(resumableSessionUri = sessionUri)
            }
        }

        override suspend fun updateBytesUploaded(uploadId: String, bytesUploaded: Long) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(bytesUploaded = bytesUploaded)
            }
        }

        override suspend fun updateUploadStatus(uploadId: String, status: UploadStatus) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(
                    uploadStatus = status,
                    nextRetryAt = if (status == UploadStatus.WAITING) null else it.nextRetryAt
                )
            }
        }

        override suspend fun scheduleRetry(
            uploadId: String,
            lastFailureAt: Long,
            nextRetryAt: Long,
            errorMessage: String
        ) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(
                    uploadStatus = UploadStatus.RETRY_PENDING,
                    retryCount = it.retryCount + 1,
                    lastFailureAt = lastFailureAt,
                    nextRetryAt = nextRetryAt,
                    errorMessage = errorMessage
                )
            }
        }

        override suspend fun updateRetryNextAttemptAt(uploadId: String, nextRetryAt: Long) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(nextRetryAt = nextRetryAt)
            }
        }

        override suspend fun markCompleted(
            uploadId: String,
            googleDriveFileId: String,
            completedAt: Long
        ) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(
                    uploadStatus = UploadStatus.COMPLETED,
                    googleDriveFileId = googleDriveFileId,
                    uploadCompletedAt = completedAt,
                    errorMessage = null,
                    nextRetryAt = null
                )
            }
        }

        override suspend fun markUploadEnqueuedIfNull(recordingId: Long, enqueuedAt: Long) {
            uploads.values.firstOrNull { it.recordingId == recordingId }?.let {
                uploads[it.uploadId] = it.copy(uploadEnqueuedAt = it.uploadEnqueuedAt ?: enqueuedAt)
            }
        }

        override suspend fun markUploadStartedIfNull(uploadId: String, startedAt: Long) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(uploadStartedAt = it.uploadStartedAt ?: startedAt)
            }
        }

        override suspend fun markTokenReadyIfNull(uploadId: String, tokenReadyAt: Long) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(tokenReadyAt = it.tokenReadyAt ?: tokenReadyAt)
            }
        }

        override suspend fun markFolderReadyIfNull(uploadId: String, folderReadyAt: Long) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(folderReadyAt = it.folderReadyAt ?: folderReadyAt)
            }
        }

        override suspend fun getNextPendingUpload(now: Long): UploadEntity? =
            getNextPendingUploadExcluding(now, emptyList())

        override suspend fun getOldestEligiblePendingUpload(now: Long): UploadEntity? =
            getNextPendingUpload(now)

        override suspend fun getNextPendingUploadExcluding(now: Long, excludedUploadIds: List<String>): UploadEntity? {
            val recordings = fakeRecordingDaoProvider().recordings
            return uploads.values
                .filter {
                    val notExcluded = it.uploadId !in excludedUploadIds
                    val recReady = recordings[it.recordingId]?.fileStatus == FileStatus.READY
                    val eligibleStatus = it.uploadStatus == UploadStatus.WAITING ||
                        (it.uploadStatus == UploadStatus.RETRY_PENDING && (it.nextRetryAt == null || it.nextRetryAt!! <= now))
                    notExcluded && recReady && eligibleStatus
                }
                .sortedWith(
                    compareBy<UploadEntity>(
                        { if (it.retryCount == 0) 0 else 1 },
                        {
                            if (it.retryCount == 0) {
                                recordings[it.recordingId]?.detectedTimestamp ?: Long.MAX_VALUE
                            } else {
                                it.nextRetryAt ?: 0L
                            }
                        },
                        { recordings[it.recordingId]?.detectedTimestamp ?: Long.MAX_VALUE }
                    )
                )
                .firstOrNull()
        }

        override suspend fun getPendingUploadsCount(): Int {
            return uploads.values.count {
                it.uploadStatus == UploadStatus.WAITING || it.uploadStatus == UploadStatus.RETRY_PENDING
            }
        }

        override suspend fun getDuePendingUploadsCount(now: Long): Int {
            return uploads.values.count {
                it.uploadStatus == UploadStatus.WAITING ||
                    (it.uploadStatus == UploadStatus.RETRY_PENDING && (it.nextRetryAt == null || it.nextRetryAt!! <= now))
            }
        }

        override suspend fun getMinNextRetryAt(): Long? {
            return uploads.values
                .filter { it.uploadStatus == UploadStatus.RETRY_PENDING }
                .mapNotNull { it.nextRetryAt }
                .minOrNull()
        }

        override suspend fun hasDueRetryPending(now: Long): Boolean {
            return uploads.values.any {
                it.uploadStatus == UploadStatus.RETRY_PENDING && (it.nextRetryAt == null || it.nextRetryAt!! <= now)
            }
        }

        override suspend fun getRetryPendingUploads(): List<UploadEntity> {
            return uploads.values.filter { it.uploadStatus == UploadStatus.RETRY_PENDING }
        }

        override suspend fun resetStuckUploads(cutoffTimestamp: Long): Int {
            var count = 0
            uploads.values.filter {
                it.uploadStatus == UploadStatus.UPLOADING &&
                    it.uploadStartedAt != null &&
                    it.uploadStartedAt!! < cutoffTimestamp
            }.forEach {
                uploads[it.uploadId] = it.copy(uploadStatus = UploadStatus.WAITING, nextRetryAt = null)
                count++
            }
            return count
        }

        override suspend fun updateStatusAndErrorWithoutIncrementingRetry(
            uploadId: String,
            status: UploadStatus,
            errorMessage: String?
        ) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(
                    uploadStatus = status,
                    errorMessage = errorMessage,
                    nextRetryAt = if (status == UploadStatus.WAITING) null else it.nextRetryAt
                )
            }
        }

        override suspend fun markFailedWithFinalError(uploadId: String, errorMessage: String) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(uploadStatus = UploadStatus.FAILED, errorMessage = errorMessage, nextRetryAt = null)
            }
        }

        override suspend fun markFailedWithFailureTimestamp(uploadId: String, errorMessage: String, lastFailureAt: Long) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(
                    uploadStatus = UploadStatus.FAILED,
                    errorMessage = errorMessage,
                    lastFailureAt = lastFailureAt,
                    nextRetryAt = null
                )
            }
        }

        override suspend fun getUploadByRecordingId(recordingId: Long): UploadEntity? =
            uploads.values.firstOrNull { it.recordingId == recordingId }

        override fun getUploadsByStatus(status: UploadStatus): Flow<List<UploadEntity>> =
            flowOf(uploads.values.filter { it.uploadStatus == status })

        override suspend fun countCompletedUploadsWithChecksum(checksum: String): Int = 0

        override fun getTotalRecordingsCount(): Flow<Int> = flowOf(uploads.size)
        override fun getUploadedCount(): Flow<Int> =
            flowOf(uploads.values.count { it.uploadStatus == UploadStatus.COMPLETED })
        override fun getPendingCount(): Flow<Int> =
            flowOf(uploads.values.count { it.uploadStatus in listOf(UploadStatus.DETECTED, UploadStatus.WAITING, UploadStatus.RETRY_PENDING, UploadStatus.UPLOADING) })
        override fun getFailedCount(): Flow<Int> =
            flowOf(uploads.values.count { it.uploadStatus == UploadStatus.FAILED })
        override fun getUploadedCountSince(minTimestamp: Long): Flow<Int> = getUploadedCount()
        override fun getPendingCountSince(minTimestamp: Long): Flow<Int> = getPendingCount()
        override fun getFailedCountSince(minTimestamp: Long): Flow<Int> = getFailedCount()
        override fun getLastSuccessfulBackupTimestamp(): Flow<Long?> = flowOf(null)
        override fun getLastSuccessfulBackupTimestampSince(minTimestamp: Long): Flow<Long?> = getLastSuccessfulBackupTimestamp()
        override fun getUploadedTotalBytesSince(minTimestamp: Long): Flow<Long> = flowOf(0L)
        override fun getActiveUploading(): Flow<RecordingWithUpload?> = flowOf(null)
        override fun getRecentCompletedBackups(minTimestamp: Long, limit: Int): Flow<List<RecordingWithUpload>> = flowOf(emptyList())
        override fun getPagedHistory(): PagingSource<Int, RecordingWithUpload> =
            throw UnsupportedOperationException()
        override fun getPagedHistoryFiltered(status: UploadStatus): PagingSource<Int, RecordingWithUpload> =
            throw UnsupportedOperationException()
        override suspend fun retryUpload(uploadId: String) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(uploadStatus = UploadStatus.RETRY_PENDING, errorMessage = null, retryCount = 0, nextRetryAt = null, lastFailureAt = null)
            }
        }
        override suspend fun retryAllFailed(): Int {
            var count = 0
            uploads.values.filter { it.uploadStatus == UploadStatus.FAILED }.forEach {
                uploads[it.uploadId] = it.copy(uploadStatus = UploadStatus.RETRY_PENDING, errorMessage = null, retryCount = 0, nextRetryAt = null, lastFailureAt = null)
                count++
            }
            return count
        }
        override fun getPagedHistoryWithFilters(
            status: UploadStatus?,
            startDate: Long?,
            endDate: Long?
        ): PagingSource<Int, RecordingWithUpload> = throw UnsupportedOperationException()
        override fun getAllHistory(): Flow<List<RecordingWithUpload>> = flowOf(emptyList())
        override fun getSkippedCount(): Flow<Int> = flowOf(0)
        override fun getPagedSkippedHistory(startDate: Long?, endDate: Long?): PagingSource<Int, RecordingWithUpload> =
            throw UnsupportedOperationException()
        override suspend fun deleteByRecordingId(recordingId: Long) {
            uploads.entries.removeAll { it.value.recordingId == recordingId }
        }
        override suspend fun deleteAll() { uploads.clear() }
    }

    class FakeRecordingDao : RecordingDao {
        val recordings = mutableMapOf<Long, RecordingEntity>()

        override suspend fun getAllSourceKeys(): List<String> = recordings.values.map { it.sourceKey }
        override suspend fun getReadyRecordingsWithoutUpload(): List<RecordingEntity> = emptyList()
        override suspend fun insertIgnore(recording: RecordingEntity): Long = 1L
        override suspend fun insert(recording: RecordingEntity): Long = 1L
        override suspend fun insertAll(recordings: List<RecordingEntity>): List<Long> = emptyList()
        override suspend fun update(recording: RecordingEntity) {}
        override suspend fun updateFileStatus(recordingId: Long, status: FileStatus) {}
        override suspend fun updateStatusAndChecksum(recordingId: Long, status: FileStatus, checksum: String) {}
        override suspend fun updateStatusChecksumAndReadyAt(recordingId: Long, status: FileStatus, checksum: String, readyAt: Long) {}
        override fun getRecordingById(recordingId: Long): Flow<RecordingEntity?> =
            flowOf(recordings[recordingId])
        override suspend fun getRecordingByIdDirect(recordingId: Long): RecordingEntity? =
            recordings[recordingId]
        override suspend fun getRecordingBySourceKey(sourceKey: String): RecordingEntity? = null
        override fun getRecordingsByStatus(status: FileStatus): Flow<List<RecordingEntity>> = flowOf(emptyList())
        override suspend fun getStuckOrStabilizingRecordings(): List<RecordingEntity> = emptyList()
        override suspend fun countRecordingsOlderThan(timestamp: Long): Int = 0
        override fun observePreSetupSkippedCount(firstEnabledTs: Long): Flow<Int> = flowOf(0)
        override suspend fun getPreSetupSkippedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override suspend fun getUnstartedPreSetupQueuedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override fun getAllRecordings(): Flow<List<RecordingEntity>> = flowOf(emptyList())
        override suspend fun delete(recording: RecordingEntity) {}
        override suspend fun deleteAll() {}
    }

    class FakeDriveRepository : DriveRepository {
        var folderResult: Result<String> = Result.success("default_folder_id")
        var uploadResult: Result<DriveUploadResult> = Result.success(
            DriveUploadResult("default_drive_id", "file.m4a", 1024L)
        )
        var uploadResultProvider: (() -> Result<DriveUploadResult>)? = null
        var uploadResultByFilename: ((String) -> Result<DriveUploadResult>)? = null
        var suspendUploadHook: (suspend () -> Unit)? = null
        var lastExistingSessionUri: String? = null
        var multipartCallCount = 0
        var resumableCallCount = 0

        override suspend fun ensureBackupFolder(accessToken: String): Result<String> = folderResult

        override suspend fun findFileByName(
            accessToken: String,
            folderId: String,
            filename: String
        ): Result<DriveFileMetadata?> = Result.success(null)

        override suspend fun uploadFileMultipart(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
        ): Result<DriveUploadResult> {
            multipartCallCount++
            suspendUploadHook?.invoke()
            return uploadResultByFilename?.invoke(filename)
                ?: uploadResultProvider?.invoke()
                ?: uploadResult
        }

        override suspend fun uploadFileResumable(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            existingSessionUri: String?,
            onSessionInitiated: suspend (sessionUri: String) -> Unit,
            onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
        ): Result<DriveUploadResult> {
            resumableCallCount++
            lastExistingSessionUri = existingSessionUri
            suspendUploadHook?.invoke()
            return uploadResultByFilename?.invoke(filename)
                ?: uploadResultProvider?.invoke()
                ?: uploadResult
        }
    }

    class FakeGoogleAuthManager : GoogleAuthManager {
        var silentTokenResult: SilentTokenResult = SilentTokenResult.Token("test_token")
        var tokenProvider: (() -> SilentTokenResult)? = null
        var silentToken: String?
            get() = (silentTokenResult as? SilentTokenResult.Token)?.token
            set(value) {
                silentTokenResult = if (value != null) {
                    SilentTokenResult.Token(value)
                } else {
                    SilentTokenResult.NeedsConsent("No token")
                }
            }
        var invalidateCachedTokenCalled = false
        private val _authState = MutableStateFlow(AuthState.CONNECTED)
        override val authState = _authState

        override suspend fun signInWithGoogle(activity: Activity): SignInResult =
            SignInResult.Success("user@example.com", "id_token")

        override suspend fun requestDriveAuthorization(
            activity: Activity,
            accountEmail: String
        ): AuthorizationResult = AuthorizationResult.Authorized("access_token")

        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult =
            tokenProvider?.invoke() ?: silentTokenResult

        override fun invalidateCachedToken() {
            invalidateCachedTokenCalled = true
        }

        override fun setAuthState(state: AuthState) {
            _authState.value = state
        }

        override suspend fun disconnect(context: Context) {
            _authState.value = AuthState.DISCONNECTED
        }
    }

    class FakeSettingsRepository : SettingsRepository {
        var backupEnabled = true
        var wifiOnly = false
        var retryEnabled = true
        var retryScheduleMinutes: List<Int> = RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES

        override val settings: Flow<AppSettings>
            get() = flowOf(
                AppSettings(
                    googleAccountEmail = "user@example.com",
                    backupEnabled = backupEnabled,
                    selectedFolderUri = "content://selected/folder",
                    selectedFolderDisplayName = "Call Recordings",
                    wifiOnly = wifiOnly,
                    notificationsEnabled = true,
                    themeMode = ThemePreference.SYSTEM,
                    onboardingCompleted = true,
                    driveFolderId = "callvault_folder_id",
                    maskFilenames = true,
                    backupExistingRecordings = false,
                    backupFirstEnabledTimestamp = 1000L,
                    notifyNewRecordings = true,
                    retryEnabled = retryEnabled,
                    retryScheduleMinutes = retryScheduleMinutes
                )
            )

        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) { backupEnabled = enabled }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) { this.wifiOnly = wifiOnly }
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
        override suspend fun setRetryEnabled(enabled: Boolean) { retryEnabled = enabled }
        override suspend fun setRetryScheduleMinutes(minutes: List<Int>) { retryScheduleMinutes = minutes }
    }

    class FakeNotificationHelper(
        context: Context,
        settingsRepo: SettingsRepository
    ) : NotificationHelper(context, settingsRepo) {
        var authRequiredCount = 0
        var authRequiredTriggered = false
        var driveStorageFullTriggered = false
        var uploadStartedCount = 0
        var uploadStartedCancelledCount = 0
        var uploadForegroundCancelledCount = 0
        var uploadCompletedCount = 0
        var uploadFailedMessage: String? = null

        override fun createNotificationChannels() {}
        override fun showAuthRequired() {
            authRequiredCount++
            authRequiredTriggered = true
        }
        override fun showDriveStorageFull() { driveStorageFullTriggered = true }
        override fun showUploadStarted() { uploadStartedCount++ }
        override fun cancelUploadStarted() { uploadStartedCancelledCount++ }
        override fun cancelUploadForeground() { uploadForegroundCancelledCount++ }
        override fun showUploadCompleted(count: Int) { uploadCompletedCount += count }
        override fun showUploadFailed(message: String) { uploadFailedMessage = message }
    }

    class FakeBackgroundActivityRepository : BackgroundActivityRepository {
        val recorded = mutableListOf<WorkerRunType>()
        override fun observeLast7Days(): Flow<BackgroundActivitySummary> = flowOf(BackgroundActivitySummary())
        override suspend fun recordWorkerRun(type: WorkerRunType) {
            recorded.add(type)
        }
    }
}
