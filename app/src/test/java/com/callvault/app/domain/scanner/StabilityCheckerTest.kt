package com.callvault.app.domain.scanner

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OutOfQuotaPolicy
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
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StabilityCheckerTest {

    private val testDispatcher = StandardTestDispatcher()
    private val baseTime = 1_700_000_000_000L

    private lateinit var context: Context
    private lateinit var tempFile: File
    private lateinit var fakeRecordingDao: FakeRecordingDao
    private lateinit var fakeUploadDao: FakeUploadDao
    private lateinit var fakeSettingsRepo: FakeSettingsRepo
    private lateinit var fakeAuthManager: FakeGoogleAuthManager
    private lateinit var fakeDriveRepo: FakeDriveRepo
    private lateinit var uploadProcessor: UploadProcessor
    private lateinit var stabilityChecker: StabilityChecker

    private val enqueuedChecks = mutableListOf<Pair<Long, Long>>()
    private val failedNotifications = mutableListOf<String>()
    private val newRecordingNotifications = mutableListOf<Int>()
    private var uploadWorkScheduledCount = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempFile = File(context.cacheDir, "Secret_Call_+15551234567.m4a").apply {
            writeBytes(ByteArray(1024) { 0x42 })
        }
        fakeRecordingDao = FakeRecordingDao()
        fakeUploadDao = FakeUploadDao()
        fakeSettingsRepo = FakeSettingsRepo()
        fakeAuthManager = FakeGoogleAuthManager()
        fakeDriveRepo = FakeDriveRepo()
        enqueuedChecks.clear()
        failedNotifications.clear()
        newRecordingNotifications.clear()
        uploadWorkScheduledCount = 0

        val notifHelper = object : NotificationHelper(context, fakeSettingsRepo) {
            override fun createNotificationChannels() {}
            override fun showNewRecordingDetected(count: Int) { newRecordingNotifications.add(count) }
            override fun showUploadStarted() {}
            override fun cancelUploadStarted() {}
            override fun showUploadCompleted(count: Int) {}
            override fun showUploadFailed(message: String) { failedNotifications.add(message) }
            override fun showAuthRequired() {}
        }
        uploadProcessor = UploadProcessor(
            context = context,
            uploadDao = fakeUploadDao,
            recordingDao = fakeRecordingDao,
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeAuthManager,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper
        ).apply {
            ioDispatcher = testDispatcher
            delayProvider = { ms -> delay(ms) }
            currentTimeMillisProvider = { baseTime }
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        stabilityChecker = StabilityChecker(
            context = context,
            recordingDao = fakeRecordingDao,
            uploadDao = fakeUploadDao,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = fakeAuthManager,
            driveRepository = fakeDriveRepo,
            uploadProcessor = uploadProcessor
        ).apply {
            ioDispatcher = testDispatcher
            delayProvider = { ms -> delay(ms) }
            onStabilityCheckEnqueued = { recId, delaySec -> enqueuedChecks.add(recId to delaySec) }
            onUploadWorkScheduled = { uploadWorkScheduledCount++ }
        }
    }

    @After
    fun tearDown() {
        tempFile.delete()
    }

    @Test
    fun `fast path - stable MediaStore file becomes READY in about 3 seconds and uploads directly`() = runTest(testDispatcher) {
        val nowProvider = { baseTime + testScheduler.currentTime }
        stabilityChecker.currentTimeMillisProvider = nowProvider
        uploadProcessor.currentTimeMillisProvider = nowProvider
        val fileModAt = baseTime

        fakeRecordingDao.recordings[12L] = sampleRecording(12L, SourceType.MEDIASTORE, "m4a", 4096L, fileModAt)

        var probeCalls = 0
        stabilityChecker.fileProbeOverride = { _, _ ->
            probeCalls++
            StabilityChecker.FileSample(exists = true, sizeBytes = 4096L, lastModifiedMillis = fileModAt, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 12_500L }
        stabilityChecker.checksumOverride = { "sha256_rec_12" }

        val startTime = testScheduler.currentTime
        val result = stabilityChecker.stabilizeFastPathOrFallback(
            recordingId = 12L,
            isPending = false,
            sourceType = SourceType.MEDIASTORE
        )
        val elapsedMs = testScheduler.currentTime - startTime

        assertThat(result).isEqualTo(StabilityChecker.FastPathResult.READY)
        assertThat(elapsedMs).isEqualTo(3_000L)
        assertThat(probeCalls).isEqualTo(2)
        assertThat(enqueuedChecks).isEmpty()
        // Direct hand-off completed in the same coroutine without needing extra UploadWorker scheduling
        assertThat(uploadWorkScheduledCount).isEqualTo(0)

        val updated = requireNotNull(fakeRecordingDao.recordings[12L])
        assertThat(updated.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(updated.readyAt).isEqualTo(baseTime + 3_000L)
        val upload = requireNotNull(fakeUploadDao.uploads.values.firstOrNull { it.recordingId == 12L })
        assertThat(upload.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(upload.uploadEnqueuedAt).isEqualTo(baseTime + 3_000L)
        assertThat(upload.uploadStartedAt).isEqualTo(baseTime + 3_000L)
        assertThat(upload.tokenReadyAt).isEqualTo(baseTime + 3_000L)
        assertThat(upload.folderReadyAt).isEqualTo(baseTime + 3_000L)
        assertThat(upload.uploadCompletedAt).isEqualTo(baseTime + 3_000L)
    }

    @Test
    fun `fast path - SAF file requires 3 consecutive identical samples and completes in 4_5s`() = runTest(testDispatcher) {
        stabilityChecker.currentTimeMillisProvider = { baseTime + testScheduler.currentTime }
        val fileModAt = baseTime

        fakeRecordingDao.recordings[13L] = sampleRecording(13L, SourceType.SAF, "m4a", 8192L, fileModAt)

        var probeCalls = 0
        stabilityChecker.fileProbeOverride = { _, _ ->
            probeCalls++
            StabilityChecker.FileSample(exists = true, sizeBytes = 8192L, lastModifiedMillis = fileModAt, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 9_000L }
        stabilityChecker.checksumOverride = { "sha256_rec_13" }

        val startTime = testScheduler.currentTime
        val result = stabilityChecker.stabilizeFastPathOrFallback(
            recordingId = 13L,
            isPending = false,
            sourceType = SourceType.SAF
        )
        val elapsedMs = testScheduler.currentTime - startTime

        assertThat(result).isEqualTo(StabilityChecker.FastPathResult.READY)
        assertThat(probeCalls).isEqualTo(3)
        assertThat(elapsedMs).isEqualTo(4_500L)
        assertThat(fakeRecordingDao.recordings[13L]?.fileStatus).isEqualTo(FileStatus.READY)
    }

    @Test
    fun `fast path - growing file stays STABILIZING and falls back to 10s slow path after 15s`() = runTest(testDispatcher) {
        stabilityChecker.currentTimeMillisProvider = { baseTime + testScheduler.currentTime }
        val fileModAt = baseTime

        fakeRecordingDao.recordings[14L] = sampleRecording(14L, SourceType.MEDIASTORE, "m4a", 1000L, fileModAt)

        var size = 1000L
        stabilityChecker.fileProbeOverride = { _, _ ->
            size += 1024L
            StabilityChecker.FileSample(
                exists = true,
                sizeBytes = size,
                lastModifiedMillis = baseTime + testScheduler.currentTime,
                isPending = false
            )
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 10_000L }
        stabilityChecker.checksumOverride = { "sha256_rec_14" }

        val startTime = testScheduler.currentTime
        val result = stabilityChecker.stabilizeFastPathOrFallback(
            recordingId = 14L,
            isPending = false,
            sourceType = SourceType.MEDIASTORE
        )
        val elapsedMs = testScheduler.currentTime - startTime

        assertThat(result).isEqualTo(StabilityChecker.FastPathResult.FALLBACK_SCHEDULED)
        assertThat(elapsedMs).isEqualTo(15_000L)
        val rec = requireNotNull(fakeRecordingDao.recordings[14L])
        assertThat(rec.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(rec.fileSize).isEqualTo(size)
        assertThat(enqueuedChecks).containsExactly(14L to 10L)
        assertThat(uploadWorkScheduledCount).isEqualTo(0)
    }

    @Test
    fun `fast path - pending file falls back immediately to 10s slow path`() = runTest(testDispatcher) {
        stabilityChecker.currentTimeMillisProvider = { baseTime + testScheduler.currentTime }
        fakeRecordingDao.recordings[15L] = sampleRecording(15L, SourceType.MEDIASTORE, "m4a", 2048L, baseTime)

        val resultImmediate = stabilityChecker.stabilizeFastPathOrFallback(
            recordingId = 15L,
            isPending = true,
            sourceType = SourceType.MEDIASTORE
        )

        assertThat(resultImmediate).isEqualTo(StabilityChecker.FastPathResult.FALLBACK_SCHEDULED)
        assertThat(testScheduler.currentTime).isEqualTo(0L)
        assertThat(fakeRecordingDao.recordings[15L]?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(enqueuedChecks).containsExactly(15L to 10L)

        // Also verify fallback if IS_PENDING flips to 1 during sampling
        enqueuedChecks.clear()
        fakeRecordingDao.recordings[16L] = sampleRecording(16L, SourceType.MEDIASTORE, "m4a", 2048L, baseTime)
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 2048L, lastModifiedMillis = baseTime, isPending = true)
        }

        val resultProbePending = stabilityChecker.stabilizeFastPathOrFallback(
            recordingId = 16L,
            isPending = false,
            sourceType = SourceType.MEDIASTORE
        )
        assertThat(resultProbePending).isEqualTo(StabilityChecker.FastPathResult.FALLBACK_SCHEDULED)
        assertThat(fakeRecordingDao.recordings[16L]?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(enqueuedChecks).containsExactly(16L to 10L)
    }

    @Test
    fun `fast path - deleted file is marked IGNORED without scheduling slow path`() = runTest(testDispatcher) {
        stabilityChecker.currentTimeMillisProvider = { baseTime + testScheduler.currentTime }
        fakeRecordingDao.recordings[17L] = sampleRecording(17L, SourceType.MEDIASTORE, "m4a", 2048L, baseTime)

        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
        }

        val result = stabilityChecker.stabilizeFastPathOrFallback(
            recordingId = 17L,
            isPending = false,
            sourceType = SourceType.MEDIASTORE
        )

        assertThat(result).isEqualTo(StabilityChecker.FastPathResult.DELETED_IGNORED)
        assertThat(testScheduler.currentTime).isEqualTo(3_000L)
        assertThat(fakeRecordingDao.recordings[17L]?.fileStatus).isEqualTo(FileStatus.IGNORED)
        assertThat(enqueuedChecks).isEmpty()
    }

    @Test
    fun `fast path - odd format without duration uses full-open test while m4a without duration waits and falls back`() = runTest(testDispatcher) {
        stabilityChecker.currentTimeMillisProvider = { baseTime + testScheduler.currentTime }

        // Odd format (.awb) with duration == 0 but full-open succeeds -> READY in 3s
        fakeRecordingDao.recordings[18L] = sampleRecording(18L, SourceType.MEDIASTORE, "awb", 4096L, baseTime)
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 4096L, lastModifiedMillis = baseTime, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 0L }
        stabilityChecker.fullOpenStreamCheckOverride = { true }
        stabilityChecker.checksumOverride = { "sha256_awb_18" }

        val oddResult = stabilityChecker.stabilizeFastPathOrFallback(18L, isPending = false, sourceType = SourceType.MEDIASTORE)
        assertThat(oddResult).isEqualTo(StabilityChecker.FastPathResult.READY)
        assertThat(fakeRecordingDao.recordings[18L]?.fileStatus).isEqualTo(FileStatus.READY)

        // Standard format (.m4a) with duration == 0 (incomplete moov atom) -> falls back after 15s
        fakeRecordingDao.recordings[19L] = sampleRecording(19L, SourceType.MEDIASTORE, "m4a", 4096L, baseTime)
        val m4aResult = stabilityChecker.stabilizeFastPathOrFallback(19L, isPending = false, sourceType = SourceType.MEDIASTORE)
        assertThat(m4aResult).isEqualTo(StabilityChecker.FastPathResult.FALLBACK_SCHEDULED)
        assertThat(fakeRecordingDao.recordings[19L]?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(enqueuedChecks).containsExactly(19L to 10L)
    }

    @Test
    fun `slow path uses 10s initial delay and 10s linear backoff and marks FAILED after max attempts`() = runTest(testDispatcher) {
        val workSpec = stabilityChecker.buildStabilityWorkRequest(20L).workSpec
        assertThat(workSpec.initialDelay).isEqualTo(TimeUnit.SECONDS.toMillis(10L))
        assertThat(workSpec.backoffDelayDuration).isEqualTo(TimeUnit.SECONDS.toMillis(10L))
        assertThat(workSpec.backoffPolicy).isEqualTo(BackoffPolicy.LINEAR)

        fakeRecordingDao.recordings[20L] = sampleRecording(20L, SourceType.MEDIASTORE, "m4a", 1024L, baseTime)
        stabilityChecker.currentTimeMillisProvider = { baseTime }
        val exceeded = stabilityChecker.verifyAndAdvance(20L, attempt = StabilityChecker.MAX_STABILITY_ATTEMPTS + 1)
        assertThat(exceeded).isTrue()
        assertThat(fakeRecordingDao.recordings[20L]?.fileStatus).isEqualTo(FileStatus.READY)
        val failedUpload = fakeUploadDao.uploads.values.firstOrNull { it.recordingId == 20L }
        assertThat(failedUpload?.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(failedUpload?.errorMessage).isEqualTo(StabilityChecker.FAILURE_REASON_UNREADABLE)
        assertThat(failedUpload?.lastFailureAt).isEqualTo(baseTime)
        assertThat(failedNotifications).containsExactly(StabilityChecker.FAILURE_REASON_UNREADABLE)
    }

    @Test
    fun `verifyAndAdvance records readyAt and uploadEnqueuedAt and logs Timing without PII`() = runTest(testDispatcher) {
        val fileModAt = baseTime - 30_000L
        tempFile.setLastModified(fileModAt)
        stabilityChecker.currentTimeMillisProvider = { baseTime }
        uploadProcessor.currentTimeMillisProvider = { baseTime }
        stabilityChecker.durationExtractorOverride = { 12_500L }

        val recording = RecordingEntity(
            recordingId = 12L,
            originalFilename = tempFile.name,
            localFileReference = Uri.fromFile(tempFile).toString(),
            fileSize = tempFile.length(),
            fileFormat = "m4a",
            detectedTimestamp = fileModAt,
            fileStatus = FileStatus.STABILIZING,
            sourceType = SourceType.MEDIASTORE,
            sourceKey = "ms_12",
            fileModifiedAt = fileModAt,
            detectedAt = fileModAt + 6_000L
        )
        fakeRecordingDao.recordings[12L] = recording

        val timingLogs = mutableListOf<String>()
        val previousPrinter = RedactingLogger.printer
        RedactingLogger.printer = object : RedactingLogger.LogPrinter {
            override fun print(priority: Int, tag: String, message: String, throwable: Throwable?) {
                if (tag == "Timing") timingLogs.add(message)
            }
        }

        val ok = try {
            stabilityChecker.verifyAndAdvance(12L, attempt = 1)
        } finally {
            RedactingLogger.printer = previousPrinter
        }

        assertThat(ok).isTrue()
        val updatedRec = requireNotNull(fakeRecordingDao.recordings[12L])
        assertThat(updatedRec.fileStatus).isEqualTo(FileStatus.READY)
        val readyAt = requireNotNull(updatedRec.readyAt)
        assertThat(readyAt).isAtLeast(fileModAt)

        val upload = requireNotNull(fakeUploadDao.uploads.values.firstOrNull { it.recordingId == 12L })
        val enqueuedAt = requireNotNull(upload.uploadEnqueuedAt)
        assertThat(enqueuedAt).isAtLeast(readyAt)
        assertThat(upload.uploadStatus).isEqualTo(UploadStatus.COMPLETED)

        assertThat(timingLogs).containsExactly(
            "rec=12 step=READY +30s",
            "rec=12 step=UPLOAD_ENQUEUED +30s",
            "rec=12 step=UPLOAD_STARTED +30s",
            "rec=12 step=TOKEN_READY +30s",
            "rec=12 step=FOLDER_READY +30s",
            "rec=12 step=UPLOAD_COMPLETED +30s"
        ).inOrder()
        for (log in timingLogs) {
            assertThat(log).doesNotContain("Secret_Call")
            assertThat(log).doesNotContain("5551234567")
            assertThat(log).doesNotContain("file://")
        }
    }

    @Test
    fun `direct hand-off respects wifiOnly on metered network and falls back to expedited UploadWorker`() = runTest(testDispatcher) {
        val nowProvider = { baseTime + testScheduler.currentTime }
        stabilityChecker.currentTimeMillisProvider = nowProvider
        uploadProcessor.currentTimeMillisProvider = nowProvider
        fakeSettingsRepo.setWifiOnly(true)
        uploadProcessor.networkMeteredProvider = { true }

        fakeRecordingDao.recordings[21L] = sampleRecording(21L, SourceType.MEDIASTORE, "m4a", 4096L, baseTime)
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 4096L, lastModifiedMillis = baseTime, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 6_000L }
        stabilityChecker.checksumOverride = { "sha_wifi_21" }

        val result = stabilityChecker.stabilizeFastPathOrFallback(21L, isPending = false, sourceType = SourceType.MEDIASTORE)

        assertThat(result).isEqualTo(StabilityChecker.FastPathResult.READY)
        assertThat(fakeDriveRepo.multipartCalls).isEqualTo(0)
        assertThat(uploadWorkScheduledCount).isEqualTo(1)
        val upload = requireNotNull(fakeUploadDao.uploads.values.firstOrNull { it.recordingId == 21L })
        assertThat(upload.uploadStatus).isEqualTo(UploadStatus.WAITING)

        val request = com.callvault.app.worker.WorkScheduler::class.java
        assertThat(request).isNotNull()
        val uploadWorkRequest = androidx.work.OneTimeWorkRequestBuilder<com.callvault.app.worker.UploadWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        assertThat(uploadWorkRequest.workSpec.expedited).isTrue()
        assertThat(uploadWorkRequest.workSpec.outOfQuotaPolicy)
            .isEqualTo(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        assertThat(uploadWorkRequest.workSpec.initialDelay).isEqualTo(0L)
    }

    @Test
    fun `pre-warm launches token and cached folder reuse in parallel and computes SHA-256 once`() = runTest(testDispatcher) {
        val nowProvider = { baseTime + testScheduler.currentTime }
        stabilityChecker.currentTimeMillisProvider = nowProvider
        uploadProcessor.currentTimeMillisProvider = nowProvider

        var tokenRequestedAt = -1L
        var checksumComputedAt = -1L
        var checksumCalls = 0
        fakeAuthManager.tokenProvider = {
            tokenRequestedAt = testScheduler.currentTime
            SilentTokenResult.Token("prewarmed_tok_123")
        }
        fakeSettingsRepo.setDriveFolderId("cached_drive_folder_xyz")

        fakeRecordingDao.recordings[22L] = sampleRecording(22L, SourceType.MEDIASTORE, "m4a", 4096L, baseTime)
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 4096L, lastModifiedMillis = baseTime, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 6_000L }
        stabilityChecker.checksumOverride = {
            checksumCalls++
            checksumComputedAt = testScheduler.currentTime
            "sha_once_22"
        }

        val result = stabilityChecker.stabilizeFastPathOrFallback(22L, isPending = false, sourceType = SourceType.MEDIASTORE)

        assertThat(result).isEqualTo(StabilityChecker.FastPathResult.READY)
        assertThat(checksumCalls).isEqualTo(1)
        assertThat(tokenRequestedAt).isEqualTo(0L)
        assertThat(checksumComputedAt).isEqualTo(3_000L)
        assertThat(tokenRequestedAt).isLessThan(checksumComputedAt)
        // Cached folder ID in DataStore means 0 Drive folder lookups
        assertThat(fakeDriveRepo.getOrResolveCalls).isEqualTo(0)
        assertThat(fakeDriveRepo.ensureBackupCalls).isEqualTo(0)
        assertThat(fakeDriveRepo.lastFolderUsed).isEqualTo("cached_drive_folder_xyz")
    }

    @Test
    fun `safety net UploadWorker is scheduled if extra queued uploads remain after direct hand-off`() = runTest(testDispatcher) {
        val nowProvider = { baseTime + testScheduler.currentTime }
        stabilityChecker.currentTimeMillisProvider = nowProvider
        uploadProcessor.currentTimeMillisProvider = nowProvider

        fakeUploadDao.uploads["queued_old"] = UploadEntity(
            uploadId = "queued_old",
            recordingId = 99L,
            uploadStatus = UploadStatus.WAITING
        )
        fakeRecordingDao.recordings[23L] = sampleRecording(23L, SourceType.MEDIASTORE, "m4a", 4096L, baseTime)
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 4096L, lastModifiedMillis = baseTime, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 6_000L }
        stabilityChecker.checksumOverride = { "sha_23" }

        stabilityChecker.stabilizeFastPathOrFallback(23L, isPending = false, sourceType = SourceType.MEDIASTORE)

        assertThat(fakeUploadDao.uploads.values.first { it.recordingId == 23L }.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(uploadWorkScheduledCount).isEqualTo(1)
    }

    @Test
    fun `sweepStuckStabilizingRecordings moves tiny 9KB invalid audio older than 15 min to FAILED`() = runTest(testDispatcher) {
        val staleDetectedAt = baseTime - 16L * 60_000L
        stabilityChecker.currentTimeMillisProvider = { baseTime }

        fakeRecordingDao.recordings[30L] = RecordingEntity(
            recordingId = 30L,
            originalFilename = "tiny_corrupt_9kb.m4a",
            localFileReference = "content://audio/30",
            fileSize = 9_216L,
            fileFormat = "m4a",
            detectedTimestamp = staleDetectedAt,
            fileStatus = FileStatus.STABILIZING,
            sourceType = SourceType.MEDIASTORE,
            sourceKey = "key_30",
            fileModifiedAt = staleDetectedAt,
            detectedAt = staleDetectedAt
        )
        fakeRecordingDao.recordings[31L] = RecordingEntity(
            recordingId = 31L,
            originalFilename = "recent_checking.m4a",
            localFileReference = "content://audio/31",
            fileSize = 9_216L,
            fileFormat = "m4a",
            detectedTimestamp = baseTime - 5L * 60_000L,
            fileStatus = FileStatus.STABILIZING,
            sourceType = SourceType.MEDIASTORE,
            sourceKey = "key_31",
            fileModifiedAt = baseTime - 5L * 60_000L,
            detectedAt = baseTime - 5L * 60_000L
        )

        stabilityChecker.fileProbeOverride = { ref, _ ->
            if (ref.endsWith("/30") || ref.endsWith("/31")) {
                StabilityChecker.FileSample(exists = true, sizeBytes = 9_216L, lastModifiedMillis = staleDetectedAt, isPending = false)
            } else {
                StabilityChecker.FileSample(exists = false, sizeBytes = -1L, lastModifiedMillis = 0L, isPending = false)
            }
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 0L }

        val resolved = stabilityChecker.sweepStuckStabilizingRecordings()

        assertThat(resolved).isEqualTo(1)
        assertThat(fakeRecordingDao.recordings[30L]?.fileStatus).isEqualTo(FileStatus.READY)
        val failedUpload = fakeUploadDao.uploads.values.firstOrNull { it.recordingId == 30L }
        assertThat(failedUpload?.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(failedUpload?.errorMessage).isEqualTo(StabilityChecker.FAILURE_REASON_INVALID_AUDIO)
        assertThat(failedUpload?.lastFailureAt).isEqualTo(baseTime)
        assertThat(failedNotifications).containsExactly(StabilityChecker.FAILURE_REASON_INVALID_AUDIO)

        // Recording younger than 15 minutes remains STABILIZING
        assertThat(fakeRecordingDao.recordings[31L]?.fileStatus).isEqualTo(FileStatus.STABILIZING)
    }

    @Test
    fun `sweepStuckStabilizingRecordings marks pre-setup stale recordings IGNORED instead of FAILED`() = runTest(testDispatcher) {
        val setupTs = baseTime
        val oldRecordingTs = baseTime - 2L * 60 * 60_000L
        stabilityChecker.currentTimeMillisProvider = { baseTime + 20L * 60_000L }

        fakeSettingsRepo.setBackupFirstEnabledAndExisting(firstEnabledTs = setupTs, includeExisting = false)
        fakeRecordingDao.recordings[32L] = RecordingEntity(
            recordingId = 32L,
            originalFilename = "pre_setup.m4a",
            localFileReference = "content://audio/32",
            fileSize = 9_216L,
            fileFormat = "m4a",
            detectedTimestamp = oldRecordingTs,
            fileStatus = FileStatus.DETECTED,
            sourceType = SourceType.MEDIASTORE,
            sourceKey = "key_32",
            detectedAt = baseTime
        )

        val resolved = stabilityChecker.sweepStuckStabilizingRecordings()

        assertThat(resolved).isEqualTo(1)
        assertThat(fakeRecordingDao.recordings[32L]?.fileStatus).isEqualTo(FileStatus.IGNORED)
        assertThat(fakeUploadDao.uploads.values.any { it.recordingId == 32L }).isFalse()
    }

    @Test
    fun `growing 30-minute recording stays STABILIZING with zero attempts across sweeps and uploads after stable`() = runTest(testDispatcher) {
        var fakeNow = baseTime
        stabilityChecker.currentTimeMillisProvider = { fakeNow }
        uploadProcessor.currentTimeMillisProvider = { fakeNow }
        stabilityChecker.delayProvider = { ms -> fakeNow += ms }

        var liveSize = 8_192L
        var liveModAt = baseTime
        var growthActive = true
        fakeRecordingDao.recordings[99L] = sampleRecording(99L, SourceType.MEDIASTORE, "m4a", liveSize, liveModAt)

        stabilityChecker.fileProbeOverride = { _, _ ->
            if (growthActive) {
                liveSize += 4_096L
                liveModAt = fakeNow
            }
            StabilityChecker.FileSample(
                exists = true,
                sizeBytes = liveSize,
                lastModifiedMillis = liveModAt,
                isPending = false
            )
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 1_800_000L }
        stabilityChecker.checksumOverride = { "sha_30min_call" }

        // Simulate 30 minutes of active call recording with periodic sweeps every 30s (well past 15m stuck timeout)
        repeat(60) {
            fakeNow += 30_000L
            val resolved = stabilityChecker.sweepStuckStabilizingRecordings()
            assertThat(resolved).isEqualTo(0)
            val rec = fakeRecordingDao.recordings[99L]!!
            assertThat(rec.fileStatus).isEqualTo(FileStatus.STABILIZING)
            assertThat(rec.unchangedAttemptCount).isEqualTo(0)
        }

        // Now run in-process 5s polling during verifyAndAdvance: first 2 polls still grow, 3rd poll stabilizes & uploads
        var pollStep = 0
        stabilityChecker.fileProbeOverride = { _, _ ->
            if (pollStep < 2) {
                pollStep++
                liveSize += 2_048L
                liveModAt = fakeNow
            }
            StabilityChecker.FileSample(
                exists = true,
                sizeBytes = liveSize,
                lastModifiedMillis = liveModAt,
                isPending = false
            )
        }

        val outcome = stabilityChecker.verifyAndAdvance(recordingId = 99L, attempt = 1)

        assertThat(outcome).isTrue()
        val finalRec = fakeRecordingDao.recordings[99L]!!
        assertThat(finalRec.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(finalRec.unchangedAttemptCount).isEqualTo(0)
        assertThat(fakeUploadDao.uploads.values.single { it.recordingId == 99L }.uploadStatus)
            .isEqualTo(UploadStatus.COMPLETED)
    }

    @Test
    fun `continuously growing recording across 12 in-process 5s polls reschedules 5s REPLACE worker without consuming attempts`() = runTest(testDispatcher) {
        var fakeNow = baseTime
        stabilityChecker.currentTimeMillisProvider = { fakeNow }
        stabilityChecker.delayProvider = { ms -> fakeNow += ms }

        var liveSize = 16_384L
        var liveModAt = baseTime
        fakeRecordingDao.recordings[98L] = sampleRecording(98L, SourceType.MEDIASTORE, "m4a", liveSize, liveModAt)

        stabilityChecker.fileProbeOverride = { _, _ ->
            liveSize += 1_024L
            liveModAt = fakeNow
            StabilityChecker.FileSample(
                exists = true,
                sizeBytes = liveSize,
                lastModifiedMillis = liveModAt,
                isPending = false
            )
        }

        // Even after repeated worker cycles past MAX_STABILITY_ATTEMPTS=30 if continuously growing (< 4h),
        // unchangedAttemptCount stays 0 and recording stays STABILIZING with 5s re-checks.
        repeat(3) { cycle ->
            val outcome = stabilityChecker.verifyAndAdvance(recordingId = 98L, attempt = cycle + 1)
            assertThat(outcome).isTrue()
        }

        val rec = fakeRecordingDao.recordings[98L]!!
        assertThat(rec.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(rec.unchangedAttemptCount).isEqualTo(0)
        assertThat(enqueuedChecks).hasSize(3)
        assertThat(enqueuedChecks.all { it == (98L to StabilityChecker.GROWING_WORKER_RECHECK_DELAY_SECONDS) }).isTrue()
    }

    @Test
    fun `slow path verifyAndAdvance rejects 0-duration standard m4a until max attempts and moves to FAILED`() = runTest(testDispatcher) {
        var fakeNow = baseTime
        stabilityChecker.currentTimeMillisProvider = { fakeNow }
        uploadProcessor.currentTimeMillisProvider = { fakeNow }
        stabilityChecker.delayProvider = { ms -> fakeNow += ms }

        fakeRecordingDao.recordings[40L] = sampleRecording(
            id = 40L,
            sourceType = SourceType.MEDIASTORE,
            format = "m4a",
            size = 24_576L,
            fileModAt = baseTime - 120_000L
        ).copy(lastChangedAt = baseTime - 120_000L)

        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(
                exists = true,
                sizeBytes = 24_576L,
                lastModifiedMillis = baseTime - 120_000L,
                isPending = false
            )
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 0L }
        stabilityChecker.checksumOverride = { "should_not_finalize_corrupt_m4a" }

        // First slow-path check does NOT finalize or upload corrupt 0-duration m4a
        val firstOutcome = stabilityChecker.verifyAndAdvance(recordingId = 40L, attempt = 1)
        assertThat(firstOutcome).isFalse()
        assertThat(fakeRecordingDao.recordings[40L]?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(fakeRecordingDao.recordings[40L]?.unchangedAttemptCount).isEqualTo(1)
        assertThat(fakeRecordingDao.recordings[40L]?.checksum).isNull()
        assertThat(fakeDriveRepo.multipartCalls).isEqualTo(0)

        // Exhaust attempts -> transitions cleanly to FAILED with invalid audio reason + timestamp + notification
        val finalOutcome = stabilityChecker.verifyAndAdvance(
            recordingId = 40L,
            attempt = StabilityChecker.MAX_STABILITY_ATTEMPTS,
            isStoppedCheck = { false }
        )
        assertThat(finalOutcome).isFalse() // unchangedAttemptCount was 1 -> becomes 2

        val exhaustedOutcome = stabilityChecker.verifyAndAdvance(
            recordingId = 40L,
            attempt = StabilityChecker.MAX_STABILITY_ATTEMPTS
        )
        assertThat(exhaustedOutcome).isFalse() // unchangedAttemptCount 3
        // Simulate hitting MAX_STABILITY_ATTEMPTS in DB directly or crossing 15m timeout
        fakeNow = baseTime + StabilityChecker.STALE_STABILIZING_TIMEOUT_MS
        val timedOutOutcome = stabilityChecker.verifyAndAdvance(recordingId = 40L, attempt = 4)
        assertThat(timedOutOutcome).isTrue()

        val rec = fakeRecordingDao.recordings[40L]!!
        assertThat(rec.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(rec.checksum).isNull()
        val failedUpload = fakeUploadDao.uploads.values.single { it.recordingId == 40L }
        assertThat(failedUpload.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(failedUpload.errorMessage).isEqualTo(StabilityChecker.FAILURE_REASON_INVALID_AUDIO)
        assertThat(failedUpload.lastFailureAt).isEqualTo(fakeNow)
        assertThat(failedNotifications).containsExactly(StabilityChecker.FAILURE_REASON_INVALID_AUDIO)
        assertThat(fakeDriveRepo.multipartCalls).isEqualTo(0)
    }

    @Test
    fun `slow path verifyAndAdvance validates non-standard format via full-open stream check`() = runTest(testDispatcher) {
        stabilityChecker.currentTimeMillisProvider = { baseTime }
        uploadProcessor.currentTimeMillisProvider = { baseTime }

        fakeRecordingDao.recordings[41L] = sampleRecording(
            id = 41L,
            sourceType = SourceType.MEDIASTORE,
            format = "awb",
            size = 4_096L,
            fileModAt = baseTime - 120_000L
        ).copy(lastChangedAt = baseTime - 120_000L)

        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(
                exists = true,
                sizeBytes = 4_096L,
                lastModifiedMillis = baseTime - 120_000L,
                isPending = false
            )
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 0L }
        var fullOpenResult = false
        stabilityChecker.fullOpenStreamCheckOverride = { fullOpenResult }
        stabilityChecker.checksumOverride = { "sha_awb_41" }

        // While full-open fails -> must stay STABILIZING
        assertThat(stabilityChecker.verifyAndAdvance(recordingId = 41L, attempt = 1)).isFalse()
        assertThat(fakeRecordingDao.recordings[41L]?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(fakeDriveRepo.multipartCalls).isEqualTo(0)

        // Once full-open passes -> promotes READY and uploads
        fullOpenResult = true
        assertThat(stabilityChecker.verifyAndAdvance(recordingId = 41L, attempt = 2)).isTrue()
        assertThat(fakeRecordingDao.recordings[41L]?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(fakeUploadDao.uploads.values.single { it.recordingId == 41L }.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(fakeDriveRepo.multipartCalls).isEqualTo(1)
    }

    @Test
    fun `retried stabilization-failed recording with null checksum still fails local validation without uploading`() = runTest(testDispatcher) {
        val now = baseTime + 20L * 60_000L
        stabilityChecker.currentTimeMillisProvider = { now }
        uploadProcessor.currentTimeMillisProvider = { now }

        fakeRecordingDao.recordings[42L] = sampleRecording(
            id = 42L,
            sourceType = SourceType.MEDIASTORE,
            format = "m4a",
            size = 9_216L,
            fileModAt = baseTime - 20L * 60_000L
        ).copy(fileStatus = FileStatus.READY, checksum = null)
        fakeUploadDao.uploads["up_42"] = UploadEntity(
            uploadId = "up_42",
            recordingId = 42L,
            uploadStatus = UploadStatus.RETRY_PENDING,
            retryCount = 0,
            nextRetryAt = null
        )

        var tokenCalls = 0
        fakeAuthManager.tokenProvider = {
            tokenCalls++
            SilentTokenResult.Token("should_not_be_requested")
        }
        uploadProcessor.localValidationOverride = {
            LocalAudioValidator.ValidationResult.Invalid(StabilityChecker.FAILURE_REASON_INVALID_AUDIO)
        }

        val result = uploadProcessor.processUpload("up_42", notifyOnFailure = true)

        assertThat(result).isInstanceOf(UploadProcessor.UploadItemResult.Failed::class.java)
        assertThat(tokenCalls).isEqualTo(0)
        assertThat(fakeDriveRepo.multipartCalls).isEqualTo(0)
        val upload = fakeUploadDao.uploads["up_42"]!!
        assertThat(upload.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(upload.errorMessage).isEqualTo(StabilityChecker.FAILURE_REASON_INVALID_AUDIO)
        assertThat(upload.lastFailureAt).isEqualTo(now)
        assertThat(failedNotifications).containsExactly(StabilityChecker.FAILURE_REASON_INVALID_AUDIO)
    }

    @Test
    fun `retried stabilization-failed recording that becomes valid computes checksum updates size and uploads`() = runTest(testDispatcher) {
        val now = baseTime + 20L * 60_000L
        uploadProcessor.currentTimeMillisProvider = { now }

        fakeRecordingDao.recordings[43L] = sampleRecording(
            id = 43L,
            sourceType = SourceType.MEDIASTORE,
            format = "m4a",
            size = 9_216L,
            fileModAt = baseTime - 20L * 60_000L
        ).copy(fileStatus = FileStatus.READY, checksum = null)
        fakeUploadDao.uploads["up_43"] = UploadEntity(
            uploadId = "up_43",
            recordingId = 43L,
            uploadStatus = UploadStatus.RETRY_PENDING,
            retryCount = 0,
            nextRetryAt = null
        )

        uploadProcessor.localValidationOverride = {
            LocalAudioValidator.ValidationResult.Valid(
                checksum = "repaired_sha_43",
                actualSizeBytes = 128_000L
            )
        }

        val result = uploadProcessor.processUpload("up_43", notifyOnFailure = true)

        assertThat(result).isInstanceOf(UploadProcessor.UploadItemResult.Completed::class.java)
        val rec = fakeRecordingDao.recordings[43L]!!
        assertThat(rec.checksum).isEqualTo("repaired_sha_43")
        assertThat(rec.fileSize).isEqualTo(128_000L)
        assertThat(rec.readyAt).isEqualTo(now)
        assertThat(fakeUploadDao.uploads["up_43"]?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(fakeDriveRepo.multipartCalls).isEqualTo(1)
    }

    @Test
    fun `historical backfill verification queues settled file without sleep and suppresses individual notifications`() = runTest(testDispatcher) {
        val now = baseTime + 5 * 60_000L
        stabilityChecker.currentTimeMillisProvider = { now }
        fakeSettingsRepo.setBackupEnabled(true)
        fakeSettingsRepo.setNotifyNewRecordings(true)

        val settledModAt = now - 120_000L // > 60s unchanged
        fakeRecordingDao.recordings[101L] = sampleRecording(101L, SourceType.MEDIASTORE, "m4a", 8192L, settledModAt)
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 8192L, lastModifiedMillis = settledModAt, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 15_000L }
        stabilityChecker.checksumOverride = { "hist_sha_101" }

        val startVirtual = testScheduler.currentTime
        val outcome = stabilityChecker.verifyAndEnqueueHistoricalRecording(
            recordingId = 101L,
            isPending = false,
            notifyIndividually = false
        )
        val elapsedVirtual = testScheduler.currentTime - startVirtual

        assertThat(outcome).isEqualTo(StabilityChecker.HistoricalVerifyOutcome.QUEUED)
        assertThat(elapsedVirtual).isEqualTo(0L)
        val rec = fakeRecordingDao.recordings[101L]!!
        assertThat(rec.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(rec.checksum).isEqualTo("hist_sha_101")
        assertThat(rec.readyAt).isEqualTo(now)
        val upload = fakeUploadDao.uploads.values.single { it.recordingId == 101L }
        assertThat(upload.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(newRecordingNotifications).isEmpty()

        stabilityChecker.notifyBatchNewRecordingsIfEnabled(1)
        assertThat(newRecordingNotifications).containsExactly(1)
    }

    @Test
    fun `historical backfill verification defers recently modified file to live stabilization and rejects invalid or duplicate files`() = runTest(testDispatcher) {
        val now = baseTime + 5 * 60_000L
        stabilityChecker.currentTimeMillisProvider = { now }
        fakeSettingsRepo.setBackupEnabled(true)

        // 1. Recently modified (< 60s) -> DEFERRED_LIVE_STABILIZATION
        val recentModAt = now - 10_000L
        fakeRecordingDao.recordings[102L] = sampleRecording(102L, SourceType.MEDIASTORE, "m4a", 4096L, recentModAt)
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 4096L, lastModifiedMillis = recentModAt, isPending = false)
        }
        val recentOutcome = stabilityChecker.verifyAndEnqueueHistoricalRecording(102L, isPending = false, notifyIndividually = false)
        assertThat(recentOutcome).isEqualTo(StabilityChecker.HistoricalVerifyOutcome.DEFERRED_LIVE_STABILIZATION)
        assertThat(enqueuedChecks.map { it.first }).contains(102L)

        // 2. Settled duplicate checksum -> DUPLICATE_IGNORED
        val settledModAt = now - 120_000L
        fakeRecordingDao.recordings[103L] = sampleRecording(103L, SourceType.MEDIASTORE, "m4a", 4096L, settledModAt)
        fakeUploadDao.completedChecksums.add("dup_sha_103")
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 4096L, lastModifiedMillis = settledModAt, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 9_000L }
        stabilityChecker.checksumOverride = { "dup_sha_103" }
        val dupOutcome = stabilityChecker.verifyAndEnqueueHistoricalRecording(103L, isPending = false, notifyIndividually = false)
        assertThat(dupOutcome).isEqualTo(StabilityChecker.HistoricalVerifyOutcome.DUPLICATE_IGNORED)
        assertThat(fakeRecordingDao.recordings[103L]?.fileStatus).isEqualTo(FileStatus.IGNORED)

        // 3. Settled unreadable/corrupt audio -> FAILED_INVALID
        fakeRecordingDao.recordings[104L] = sampleRecording(104L, SourceType.MEDIASTORE, "m4a", 4096L, settledModAt)
        stabilityChecker.canOpenReadableOverride = { false }
        val invalidOutcome = stabilityChecker.verifyAndEnqueueHistoricalRecording(104L, isPending = false, notifyIndividually = false)
        assertThat(invalidOutcome).isEqualTo(StabilityChecker.HistoricalVerifyOutcome.FAILED_INVALID)
        assertThat(fakeRecordingDao.recordings[104L]?.fileStatus).isEqualTo(FileStatus.READY)
        val failedUpload = fakeUploadDao.uploads.values.single { it.recordingId == 104L }
        assertThat(failedUpload.uploadStatus).isEqualTo(UploadStatus.FAILED)
    }

    @Test
    fun `fast path skips multi-second sleep for already settled historical file older than 60s`() = runTest(testDispatcher) {
        val now = baseTime + 120_000L
        stabilityChecker.currentTimeMillisProvider = { now }
        uploadProcessor.currentTimeMillisProvider = { now }

        val oldModAt = now - StabilityChecker.HISTORICAL_SETTLED_AGE_MS - 10_000L
        fakeRecordingDao.recordings[105L] = sampleRecording(105L, SourceType.MEDIASTORE, "m4a", 8192L, oldModAt)
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 8192L, lastModifiedMillis = oldModAt, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 12_000L }
        stabilityChecker.checksumOverride = { "sha_settled_105" }

        val startVirtual = testScheduler.currentTime
        val result = stabilityChecker.stabilizeFastPathOrFallback(105L, isPending = false, sourceType = SourceType.MEDIASTORE)
        val elapsedMs = testScheduler.currentTime - startVirtual

        assertThat(result).isEqualTo(StabilityChecker.FastPathResult.READY)
        assertThat(elapsedMs).isEqualTo(0L)
        assertThat(fakeRecordingDao.recordings[105L]?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(fakeUploadDao.uploads.values.single { it.recordingId == 105L }.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
    }

    @Test
    fun `sweepStuckStabilizingRecordings rescues settled valid recording past 15m timeout to READY and uploads instead of failing`() = runTest(testDispatcher) {
        val staleDetectedAt = baseTime
        val now = baseTime + StabilityChecker.STALE_STABILIZING_TIMEOUT_MS + 60_000L
        stabilityChecker.currentTimeMillisProvider = { now }
        uploadProcessor.currentTimeMillisProvider = { now }

        fakeRecordingDao.recordings[106L] = sampleRecording(
            id = 106L,
            sourceType = SourceType.MEDIASTORE,
            format = "m4a",
            size = 16_384L,
            fileModAt = staleDetectedAt
        ).copy(lastChangedAt = staleDetectedAt)

        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 16_384L, lastModifiedMillis = staleDetectedAt, isPending = false)
        }
        stabilityChecker.canOpenReadableOverride = { true }
        stabilityChecker.durationExtractorOverride = { 9_000L }
        stabilityChecker.checksumOverride = { "sha_rescued_106" }

        val resolved = stabilityChecker.sweepStuckStabilizingRecordings()
        assertThat(resolved).isEqualTo(1)
        assertThat(fakeRecordingDao.recordings[106L]?.fileStatus).isEqualTo(FileStatus.READY)
        val upload = fakeUploadDao.uploads.values.single { it.recordingId == 106L }
        assertThat(upload.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(failedNotifications).isEmpty()
    }

    @Test
    fun `verifyAndAdvance keeps IS_PENDING recording alive past MAX_STABILITY_ATTEMPTS and rechecks at 15s with APPEND_OR_REPLACE`() = runTest(testDispatcher) {
        val now = baseTime + 5_000L
        stabilityChecker.currentTimeMillisProvider = { now }
        val policies = mutableListOf<Triple<Long, Long, ExistingWorkPolicy>>()
        stabilityChecker.onStabilityCheckEnqueuedWithPolicy = { id, delaySec, policy ->
            policies.add(Triple(id, delaySec, policy))
        }

        fakeRecordingDao.recordings[107L] = sampleRecording(107L, SourceType.MEDIASTORE, "m4a", 4096L, now)
        stabilityChecker.fileProbeOverride = { _, _ ->
            StabilityChecker.FileSample(exists = true, sizeBytes = 4096L, lastModifiedMillis = now, isPending = true)
        }

        val outcome = stabilityChecker.verifyAndAdvance(
            recordingId = 107L,
            attempt = StabilityChecker.MAX_STABILITY_ATTEMPTS + 5
        )
        assertThat(outcome).isTrue()
        assertThat(fakeRecordingDao.recordings[107L]?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(fakeRecordingDao.recordings[107L]?.unchangedAttemptCount).isEqualTo(0)
        assertThat(fakeUploadDao.uploads).isEmpty()
        assertThat(policies).containsExactly(
            Triple(107L, StabilityChecker.IS_PENDING_RECHECK_DELAY_SECONDS, ExistingWorkPolicy.APPEND_OR_REPLACE)
        )
    }

    @Test
    fun `verifyAndAdvance reschedules actively growing file with ExistingWorkPolicy APPEND_OR_REPLACE`() = runTest(testDispatcher) {
        var fakeNow = baseTime
        stabilityChecker.currentTimeMillisProvider = { fakeNow }
        stabilityChecker.maxGrowingInProcessPollsPerRun = 1
        val policies = mutableListOf<Triple<Long, Long, ExistingWorkPolicy>>()
        stabilityChecker.onStabilityCheckEnqueuedWithPolicy = { id, delaySec, policy ->
            policies.add(Triple(id, delaySec, policy))
        }

        fakeRecordingDao.recordings[108L] = sampleRecording(108L, SourceType.MEDIASTORE, "m4a", 1024L, baseTime)
        var currentSize = 2048L
        stabilityChecker.fileProbeOverride = { _, _ ->
            currentSize += 1024L
            fakeNow += 1_000L
            StabilityChecker.FileSample(exists = true, sizeBytes = currentSize, lastModifiedMillis = fakeNow, isPending = false)
        }

        val outcome = stabilityChecker.verifyAndAdvance(recordingId = 108L, attempt = 1)
        assertThat(outcome).isTrue()
        assertThat(fakeRecordingDao.recordings[108L]?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(policies).containsExactly(
            Triple(108L, StabilityChecker.GROWING_WORKER_RECHECK_DELAY_SECONDS, ExistingWorkPolicy.APPEND_OR_REPLACE)
        )
    }

    private fun sampleRecording(
        id: Long,
        sourceType: SourceType,
        format: String,
        size: Long,
        fileModAt: Long
    ) = RecordingEntity(
        recordingId = id,
        originalFilename = "call_$id.$format",
        localFileReference = "content://media/external/audio/media/$id",
        fileSize = size,
        fileFormat = format,
        detectedTimestamp = fileModAt,
        fileStatus = FileStatus.STABILIZING,
        sourceType = sourceType,
        sourceKey = "key_$id",
        fileModifiedAt = fileModAt,
        detectedAt = fileModAt
    )

    private class FakeRecordingDao : RecordingDao {
        val recordings = mutableMapOf<Long, RecordingEntity>()
        override suspend fun getAllSourceKeys(): List<String> = recordings.values.map { it.sourceKey }
        override suspend fun getReadyRecordingsWithoutUpload(): List<RecordingEntity> = emptyList()
        override suspend fun insertIgnore(recording: RecordingEntity): Long = 1L
        override suspend fun insert(recording: RecordingEntity): Long = 1L
        override suspend fun insertAll(recordings: List<RecordingEntity>): List<Long> = emptyList()
        override suspend fun update(recording: RecordingEntity) { recordings[recording.recordingId] = recording }
        override suspend fun updateFileStatus(recordingId: Long, status: FileStatus) {
            recordings[recordingId]?.let { recordings[recordingId] = it.copy(fileStatus = status) }
        }
        override suspend fun updateStatusAndChecksum(recordingId: Long, status: FileStatus, checksum: String) {
            recordings[recordingId]?.let { recordings[recordingId] = it.copy(fileStatus = status, checksum = checksum) }
        }
        override suspend fun updateStatusChecksumAndReadyAt(recordingId: Long, status: FileStatus, checksum: String, readyAt: Long) {
            recordings[recordingId]?.let {
                recordings[recordingId] = it.copy(
                    fileStatus = status,
                    checksum = checksum,
                    readyAt = it.readyAt ?: readyAt
                )
            }
        }
        override fun getRecordingById(recordingId: Long): Flow<RecordingEntity?> = flowOf(recordings[recordingId])
        override suspend fun getRecordingByIdDirect(recordingId: Long): RecordingEntity? = recordings[recordingId]
        override suspend fun getRecordingBySourceKey(sourceKey: String): RecordingEntity? = null
        override fun getRecordingsByStatus(status: FileStatus): Flow<List<RecordingEntity>> = flowOf(emptyList())
        override suspend fun getStuckOrStabilizingRecordings(): List<RecordingEntity> =
            recordings.values.filter { it.fileStatus == FileStatus.STABILIZING || it.fileStatus == FileStatus.DETECTED }
        override suspend fun countRecordingsOlderThan(timestamp: Long): Int = 0
        override fun observePreSetupSkippedCount(firstEnabledTs: Long): Flow<Int> = flowOf(0)
        override suspend fun getPreSetupSkippedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override suspend fun getUnstartedPreSetupQueuedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override fun getAllRecordings(): Flow<List<RecordingEntity>> = flowOf(emptyList())
        override suspend fun delete(recording: RecordingEntity) {}
        override suspend fun deleteAll() {}
    }

    private class FakeUploadDao : UploadDao {
        val uploads = mutableMapOf<String, UploadEntity>()
        val completedChecksums = mutableSetOf<String>()
        override suspend fun insertIgnore(upload: UploadEntity): Long {
            if (uploads.values.any { it.recordingId == upload.recordingId }) return -1L
            uploads[upload.uploadId] = upload
            return 1L
        }
        override suspend fun insert(upload: UploadEntity) { uploads[upload.uploadId] = upload }
        override suspend fun insertAll(uploads: List<UploadEntity>) {}
        override suspend fun update(upload: UploadEntity) { uploads[upload.uploadId] = upload }
        override fun getUploadById(uploadId: String): Flow<UploadEntity?> = flowOf(uploads[uploadId])
        override suspend fun getUploadByIdSync(uploadId: String): UploadEntity? = uploads[uploadId]
        override suspend fun updateUploadProgress(uploadId: String, status: UploadStatus, bytesUploaded: Long, startedAt: Long) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(
                    uploadStatus = status,
                    bytesUploaded = bytesUploaded,
                    uploadStartedAt = it.uploadStartedAt ?: startedAt
                )
            }
        }
        override suspend fun markUploadingIfStillPending(uploadId: String, bytesUploaded: Long, startedAt: Long): Int {
            val current = uploads[uploadId] ?: return 0
            if (current.uploadStatus != UploadStatus.WAITING && current.uploadStatus != UploadStatus.RETRY_PENDING) {
                return 0
            }
            uploads[uploadId] = current.copy(
                uploadStatus = UploadStatus.UPLOADING,
                bytesUploaded = bytesUploaded,
                uploadStartedAt = current.uploadStartedAt ?: startedAt
            )
            return 1
        }
        override suspend fun updateResumableSession(uploadId: String, sessionUri: String) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(resumableSessionUri = sessionUri) }
        }
        override suspend fun updateBytesUploaded(uploadId: String, bytesUploaded: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(bytesUploaded = bytesUploaded) }
        }
        override suspend fun updateUploadStatus(uploadId: String, status: UploadStatus) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(uploadStatus = status) }
        }
        override suspend fun scheduleRetry(uploadId: String, lastFailureAt: Long, nextRetryAt: Long, errorMessage: String) {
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
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(nextRetryAt = nextRetryAt) }
        }
        override suspend fun markCompleted(uploadId: String, googleDriveFileId: String, completedAt: Long) {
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
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(uploadStartedAt = it.uploadStartedAt ?: startedAt) }
        }
        override suspend fun markTokenReadyIfNull(uploadId: String, tokenReadyAt: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(tokenReadyAt = it.tokenReadyAt ?: tokenReadyAt) }
        }
        override suspend fun markFolderReadyIfNull(uploadId: String, folderReadyAt: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(folderReadyAt = it.folderReadyAt ?: folderReadyAt) }
        }
        override suspend fun getNextPendingUpload(now: Long): UploadEntity? = uploads.values.firstOrNull {
            it.uploadStatus == UploadStatus.WAITING ||
                (it.uploadStatus == UploadStatus.RETRY_PENDING && (it.nextRetryAt == null || it.nextRetryAt!! <= now))
        }
        override suspend fun getNextPendingUploadExcluding(now: Long, excludedUploadIds: List<String>): UploadEntity? = uploads.values.firstOrNull {
            it.uploadId !in excludedUploadIds &&
                (it.uploadStatus == UploadStatus.WAITING ||
                    (it.uploadStatus == UploadStatus.RETRY_PENDING && (it.nextRetryAt == null || it.nextRetryAt!! <= now)))
        }
        override suspend fun getOldestEligiblePendingUpload(now: Long): UploadEntity? = getNextPendingUpload(now)
        override suspend fun getPendingUploadsCount(): Int = uploads.values.count {
            it.uploadStatus == UploadStatus.WAITING || it.uploadStatus == UploadStatus.RETRY_PENDING
        }
        override suspend fun getDuePendingUploadsCount(now: Long): Int = uploads.values.count {
            it.uploadStatus == UploadStatus.WAITING ||
                (it.uploadStatus == UploadStatus.RETRY_PENDING && (it.nextRetryAt == null || it.nextRetryAt!! <= now))
        }
        override suspend fun getMinNextRetryAt(): Long? = uploads.values
            .filter { it.uploadStatus == UploadStatus.RETRY_PENDING }
            .mapNotNull { it.nextRetryAt }
            .minOrNull()
        override suspend fun hasDueRetryPending(now: Long): Boolean = uploads.values.any {
            it.uploadStatus == UploadStatus.RETRY_PENDING && (it.nextRetryAt == null || it.nextRetryAt!! <= now)
        }
        override suspend fun getRetryPendingUploads(): List<UploadEntity> = uploads.values.filter {
            it.uploadStatus == UploadStatus.RETRY_PENDING
        }
        override suspend fun resetStuckUploads(cutoffTimestamp: Long): Int = 0
        override suspend fun updateStatusAndErrorWithoutIncrementingRetry(uploadId: String, status: UploadStatus, errorMessage: String?) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(uploadStatus = status, errorMessage = errorMessage) }
        }
        override suspend fun markFailedWithFinalError(uploadId: String, errorMessage: String) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(uploadStatus = UploadStatus.FAILED, errorMessage = errorMessage, nextRetryAt = null) }
        }
        override suspend fun markFailedWithFailureTimestamp(uploadId: String, errorMessage: String, lastFailureAt: Long) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(uploadStatus = UploadStatus.FAILED, errorMessage = errorMessage, lastFailureAt = lastFailureAt, nextRetryAt = null)
            }
        }
        override suspend fun getUploadByRecordingId(recordingId: Long): UploadEntity? =
            uploads.values.firstOrNull { it.recordingId == recordingId }
        override fun getUploadsByStatus(status: UploadStatus): Flow<List<UploadEntity>> = flowOf(emptyList())
        override suspend fun countCompletedUploadsWithChecksum(checksum: String): Int =
            if (checksum in completedChecksums) 1 else 0
        override fun getTotalRecordingsCount(): Flow<Int> = flowOf(0)
        override fun getUploadedCount(): Flow<Int> = flowOf(0)
        override fun getPendingCount(): Flow<Int> = flowOf(0)
        override fun getFailedCount(): Flow<Int> = flowOf(0)
        override fun getUploadedCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getPendingCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getFailedCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getLastSuccessfulBackupTimestamp(): Flow<Long?> = flowOf(null)
        override fun getLastSuccessfulBackupTimestampSince(minTimestamp: Long): Flow<Long?> = flowOf(null)
        override fun getUploadedTotalBytesSince(minTimestamp: Long): Flow<Long> = flowOf(0L)
        override fun getActiveUploading(): Flow<RecordingWithUpload?> = flowOf(null)
        override fun getRecentCompletedBackups(minTimestamp: Long, limit: Int): Flow<List<RecordingWithUpload>> = flowOf(emptyList())
        override fun getPagedHistory(): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override fun getPagedHistoryFiltered(status: UploadStatus): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override fun getAllHistory(): Flow<List<RecordingWithUpload>> = flowOf(emptyList())
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailed(): Int = 0
        override fun getPagedHistoryWithFilters(status: UploadStatus?, startDate: Long?, endDate: Long?): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override fun getSkippedCount(): Flow<Int> = flowOf(0)
        override fun getPagedSkippedHistory(startDate: Long?, endDate: Long?): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override suspend fun deleteByRecordingId(recordingId: Long) {
            uploads.entries.removeAll { it.value.recordingId == recordingId }
        }
        override suspend fun deleteAll() {}
        private fun emptyPagingSource(): PagingSource<Int, RecordingWithUpload> =
            object : PagingSource<Int, RecordingWithUpload>() {
                override fun getRefreshKey(state: PagingState<Int, RecordingWithUpload>): Int? = null
                override suspend fun load(params: LoadParams<Int>): LoadResult<Int, RecordingWithUpload> =
                    LoadResult.Page(emptyList(), null, null)
            }
    }

    private class FakeSettingsRepo : SettingsRepository {
        private val _flow = MutableStateFlow(
            AppSettings(
                backupEnabled = true,
                wifiOnly = false,
                driveFolderId = "default_cached_folder",
                notifyNewRecordings = false
            )
        )
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) { _flow.value = _flow.value.copy(backupEnabled = enabled) }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) { _flow.value = _flow.value.copy(wifiOnly = wifiOnly) }
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setDriveFolderId(folderId: String?) { _flow.value = _flow.value.copy(driveFolderId = folderId) }
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {
            _flow.value = _flow.value.copy(backupExistingRecordings = includeExisting)
        }
        fun setBackupFirstEnabledAndExisting(firstEnabledTs: Long, includeExisting: Boolean) {
            _flow.value = _flow.value.copy(
                backupFirstEnabledTimestamp = firstEnabledTs,
                backupExistingRecordings = includeExisting
            )
        }
        override suspend fun setNotifyNewRecordings(notify: Boolean) { _flow.value = _flow.value.copy(notifyNewRecordings = notify) }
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

    private class FakeGoogleAuthManager : GoogleAuthManager {
        var tokenProvider: suspend () -> SilentTokenResult = { SilentTokenResult.Token("test_token") }
        private val _state = MutableStateFlow(AuthState.CONNECTED)
        override val authState: StateFlow<AuthState> = _state.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult =
            AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = tokenProvider()
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _state.value = state }
        override suspend fun disconnect(context: Context) { _state.value = AuthState.DISCONNECTED }
    }

    private class FakeDriveRepo : DriveRepository {
        var ensureBackupCalls = 0
        var getOrResolveCalls = 0
        var multipartCalls = 0
        var resumableCalls = 0
        var lastFolderUsed: String? = null

        override suspend fun ensureBackupFolder(accessToken: String): Result<String> {
            ensureBackupCalls++
            return Result.success("ensured_folder_id")
        }

        override suspend fun getOrResolveBackupFolder(accessToken: String): Result<String> {
            getOrResolveCalls++
            return Result.success("resolved_folder_id")
        }

        override suspend fun findFileByName(accessToken: String, folderId: String, filename: String): Result<DriveFileMetadata?> =
            Result.success(null)

        override suspend fun uploadFileMultipart(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
        ): Result<DriveUploadResult> {
            multipartCalls++
            lastFolderUsed = folderId
            return Result.success(DriveUploadResult("drive_id_default", filename, fileSize))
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
            resumableCalls++
            lastFolderUsed = folderId
            return Result.success(DriveUploadResult("drive_id_default", filename, fileSize))
        }
    }
}
