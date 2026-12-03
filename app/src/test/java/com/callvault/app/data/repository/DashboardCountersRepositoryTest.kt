package com.callvault.app.data.repository

import android.app.Application
import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.CallVaultDatabase
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DashboardCountersRepositoryTest {

    private lateinit var db: CallVaultDatabase
    private lateinit var settingsRepo: FakeSettingsRepository
    private lateinit var uploadRepo: UploadRepositoryImpl

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, CallVaultDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsRepo = FakeSettingsRepository(
            AppSettings(
                backupEnabled = true,
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = 1_000L
            )
        )
        uploadRepo = UploadRepositoryImpl(
            recordingDao = db.recordingDao(),
            uploadDao = db.uploadDao(),
            settingsRepository = settingsRepo
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `dashboardCounters excludes IGNORED and pre-enabled recordings and uses MAX uploadCompletedAt of COMPLETED`() = runTest {
        val recDao = db.recordingDao()
        val upDao = db.uploadDao()

        // 1. Two COMPLETED recordings after backup-enabled time
        val r1 = recDao.insert(sampleRecording(1, 2_000L, FileStatus.READY))
        val r2 = recDao.insert(sampleRecording(2, 3_000L, FileStatus.READY))
        upDao.insert(UploadEntity("u1", r1, "d1", UploadStatus.COMPLETED, uploadCompletedAt = 4_000L))
        upDao.insert(UploadEntity("u2", r2, "d2", UploadStatus.COMPLETED, uploadCompletedAt = 7_500L))

        // 2. One pending (WAITING) and one FAILED after backup-enabled time
        val r3 = recDao.insert(sampleRecording(3, 4_000L, FileStatus.READY))
        val r4 = recDao.insert(sampleRecording(4, 5_000L, FileStatus.READY))
        upDao.insert(UploadEntity("u3", r3, null, UploadStatus.WAITING))
        // Non-COMPLETED row with higher timestamp must NOT affect MAX(uploadCompletedAt) of COMPLETED
        upDao.insert(UploadEntity("u4", r4, null, UploadStatus.FAILED, uploadCompletedAt = 99_999L))

        // 3. IGNORED recording with upload row -> excluded from ring
        val rIgnored = recDao.insert(sampleRecording(5, 6_000L, FileStatus.IGNORED))
        upDao.insert(UploadEntity("u5", rIgnored, null, UploadStatus.FAILED))

        // 4. Recording older than backupFirstEnabledTimestamp (500 < 1000) -> excluded from ring
        val rOld = recDao.insert(sampleRecording(6, 500L, FileStatus.READY))
        upDao.insert(UploadEntity("u6", rOld, null, UploadStatus.WAITING))

        val counters = uploadRepo.dashboardCounters.first()

        assertThat(counters.uploadedCount).isEqualTo(2)
        assertThat(counters.pendingCount).isEqualTo(1)
        assertThat(counters.failedCount).isEqualTo(1)
        // Protected % = 2 / (2 + 1 + 1) = 0.50
        assertThat(counters.backupPercentage).isEqualTo(0.5f)
        // Last backup = MAX(uploadCompletedAt) of COMPLETED = 7_500L
        assertThat(counters.lastSuccessfulBackupTimestamp).isEqualTo(7_500L)
    }

    @Test
    fun `dashboardCounters includes all pending statuses and excludes IGNORED even when COMPLETED`() = runTest {
        val recDao = db.recordingDao()
        val upDao = db.uploadDao()

        // 1 COMPLETED active recording
        val rCompleted = recDao.insert(sampleRecording(10, 2_000L, FileStatus.READY))
        upDao.insert(UploadEntity("u10", rCompleted, "d10", UploadStatus.COMPLETED, uploadCompletedAt = 12_000L))

        // All 4 pending upload statuses on active recordings
        val rDet = recDao.insert(sampleRecording(11, 2_100L, FileStatus.READY))
        val rWait = recDao.insert(sampleRecording(12, 2_200L, FileStatus.READY))
        val rUp = recDao.insert(sampleRecording(13, 2_300L, FileStatus.READY))
        val rRetry = recDao.insert(sampleRecording(14, 2_400L, FileStatus.READY))
        upDao.insert(UploadEntity("u11", rDet, null, UploadStatus.DETECTED))
        upDao.insert(UploadEntity("u12", rWait, null, UploadStatus.WAITING))
        upDao.insert(UploadEntity("u13", rUp, null, UploadStatus.UPLOADING))
        upDao.insert(UploadEntity("u14", rRetry, null, UploadStatus.RETRY_PENDING))

        // IGNORED recordings with COMPLETED and WAITING must be excluded from ring
        val rIgnoredComp = recDao.insert(sampleRecording(15, 2_500L, FileStatus.IGNORED))
        val rIgnoredWait = recDao.insert(sampleRecording(16, 2_600L, FileStatus.IGNORED))
        upDao.insert(UploadEntity("u15", rIgnoredComp, "d15", UploadStatus.COMPLETED, uploadCompletedAt = 5_000L))
        upDao.insert(UploadEntity("u16", rIgnoredWait, null, UploadStatus.WAITING))

        val counters = uploadRepo.dashboardCounters.first()

        assertThat(counters.uploadedCount).isEqualTo(1)
        assertThat(counters.pendingCount).isEqualTo(4)
        assertThat(counters.failedCount).isEqualTo(0)
        // Protected % = 1 / (1 + 4 + 0) = 0.20
        assertThat(counters.backupPercentage).isEqualTo(0.2f)
        assertThat(counters.lastSuccessfulBackupTimestamp).isEqualTo(12_000L)
    }

    @Test
    fun `dashboardCounters includes pre-enabled recordings when backupExistingRecordings is true`() = runTest {
        settingsRepo.setBackupExistingRecordings(true)
        val recDao = db.recordingDao()
        val upDao = db.uploadDao()

        val rOld1 = recDao.insert(sampleRecording(20, 100L, FileStatus.READY))
        val rOld2 = recDao.insert(sampleRecording(21, 200L, FileStatus.READY))
        val rNew = recDao.insert(sampleRecording(22, 3_000L, FileStatus.READY))
        upDao.insert(UploadEntity("u20", rOld1, "d20", UploadStatus.COMPLETED, uploadCompletedAt = 400L))
        upDao.insert(UploadEntity("u21", rOld2, null, UploadStatus.FAILED))
        upDao.insert(UploadEntity("u22", rNew, "d22", UploadStatus.COMPLETED, uploadCompletedAt = 5_000L))

        val counters = uploadRepo.dashboardCounters.first()

        assertThat(counters.uploadedCount).isEqualTo(2)
        assertThat(counters.pendingCount).isEqualTo(0)
        assertThat(counters.failedCount).isEqualTo(1)
        assertThat(counters.backupPercentage).isWithin(0.0001f).of(2f / 3f)
        assertThat(counters.lastSuccessfulBackupTimestamp).isEqualTo(5_000L)
    }

    @Test
    fun `dashboardCounters returns null lastSuccessfulBackupTimestamp when no COMPLETED upload exists`() = runTest {
        val recDao = db.recordingDao()
        val upDao = db.uploadDao()

        val rPending = recDao.insert(sampleRecording(30, 2_000L, FileStatus.READY))
        upDao.insert(UploadEntity("u30", rPending, null, UploadStatus.UPLOADING, uploadCompletedAt = 9_999L))

        val counters = uploadRepo.dashboardCounters.first()

        assertThat(counters.uploadedCount).isEqualTo(0)
        assertThat(counters.pendingCount).isEqualTo(1)
        assertThat(counters.lastSuccessfulBackupTimestamp).isNull()
        assertThat(counters.backupPercentage).isEqualTo(0.0f)
    }

    private suspend fun loadPaged(source: PagingSource<Int, RecordingWithUpload>): List<RecordingWithUpload> {
        val result = source.load(
            PagingSource.LoadParams.Refresh(
                key = null,
                loadSize = 50,
                placeholdersEnabled = false
            )
        )
        return (result as PagingSource.LoadResult.Page).data
    }

    @Test
    fun `Room paged History queries use LEFT JOIN and match Dashboard counts across all statuses and dates`() = runTest {
        val recDao = db.recordingDao()
        val upDao = db.uploadDao()

        val rCompleted = recDao.insert(sampleRecording(101, 5_000L, FileStatus.READY))
        val rWaiting = recDao.insert(sampleRecording(102, 4_000L, FileStatus.READY))
        val rUploading = recDao.insert(sampleRecording(103, 3_500L, FileStatus.READY))
        val rRetry = recDao.insert(sampleRecording(104, 3_000L, FileStatus.READY))
        val rUploadDetected = recDao.insert(sampleRecording(105, 2_500L, FileStatus.READY))
        val rStabilizingNoUpload = recDao.insert(sampleRecording(106, 2_000L, FileStatus.STABILIZING))
        val rFailed = recDao.insert(sampleRecording(107, 1_500L, FileStatus.READY))
        val rIgnored = recDao.insert(sampleRecording(108, 1_200L, FileStatus.IGNORED))

        upDao.insert(UploadEntity("u101", rCompleted, "d101", UploadStatus.COMPLETED, uploadCompletedAt = 6_000L))
        upDao.insert(UploadEntity("u102", rWaiting, null, UploadStatus.WAITING))
        upDao.insert(UploadEntity("u103", rUploading, null, UploadStatus.UPLOADING))
        upDao.insert(UploadEntity("u104", rRetry, null, UploadStatus.RETRY_PENDING))
        upDao.insert(UploadEntity("u105", rUploadDetected, null, UploadStatus.DETECTED))
        // r106 intentionally has NO upload row yet (STABILIZING / "Checking")
        upDao.insert(UploadEntity("u107", rFailed, null, UploadStatus.FAILED, errorMessage = "File too small / invalid audio"))
        // r108 IGNORED even with an upload row must be hidden from default History & Dashboard

        val counters = uploadRepo.dashboardCounters.first()
        val allHistory = loadPaged(upDao.getPagedHistoryWithFilters(null, null, null))
        val pendingHistory = loadPaged(upDao.getPagedHistoryWithFilters(UploadStatus.WAITING, null, null))
        val completedHistory = loadPaged(upDao.getPagedHistoryWithFilters(UploadStatus.COMPLETED, null, null))
        val failedHistory = loadPaged(upDao.getPagedHistoryWithFilters(UploadStatus.FAILED, null, null))
        val legacyPagedPending = loadPaged(upDao.getPagedHistoryFiltered(UploadStatus.WAITING))
        val legacyPagedAll = loadPaged(upDao.getPagedHistory())

        assertThat(counters.uploadedCount).isEqualTo(1)
        assertThat(counters.pendingCount).isEqualTo(5)
        assertThat(counters.failedCount).isEqualTo(1)
        assertThat(allHistory.map { it.recording.recordingId }).containsExactly(
            rCompleted, rWaiting, rUploading, rRetry, rUploadDetected, rStabilizingNoUpload, rFailed
        ).inOrder()
        assertThat(allHistory.size).isEqualTo(counters.totalRecordings)

        assertThat(pendingHistory.map { it.recording.recordingId }).containsExactly(
            rWaiting, rUploading, rRetry, rUploadDetected, rStabilizingNoUpload
        ).inOrder()
        assertThat(pendingHistory.size).isEqualTo(counters.pendingCount)
        assertThat(legacyPagedPending.size).isEqualTo(counters.pendingCount)
        assertThat(legacyPagedAll.size).isEqualTo(allHistory.size)

        assertThat(completedHistory.map { it.recording.recordingId }).containsExactly(rCompleted)
        assertThat(failedHistory.map { it.recording.recordingId }).containsExactly(rFailed)
        assertThat(allHistory.none { it.recording.recordingId == rIgnored }).isTrue()

        // Date window includes STABILIZING row without upload row
        val dateWindow = loadPaged(upDao.getPagedHistoryWithFilters(UploadStatus.WAITING, 2_000L, 3_600L))
        assertThat(dateWindow.map { it.recording.recordingId }).containsExactly(
            rUploading, rRetry, rUploadDetected, rStabilizingNoUpload
        ).inOrder()
    }

    @Test
    fun `skipped query backUpSkippedRecording and ignoreUpload keep queue and skipped list consistent`() = runTest {
        val recDao = db.recordingDao()
        val upDao = db.uploadDao()

        val rOld = recDao.insert(sampleRecording(201, 500L, FileStatus.IGNORED))
        val rQueued = recDao.insert(sampleRecording(202, 2_000L, FileStatus.READY))
        upDao.insert(UploadEntity("u202", rQueued, null, UploadStatus.WAITING))

        assertThat(uploadRepo.skippedCount.first()).isEqualTo(1)
        val skippedBefore = loadPaged(upDao.getPagedSkippedHistory(null, null))
        assertThat(skippedBefore.map { it.recording.recordingId }).containsExactly(rOld)

        // Ignoring an upload marks the recording IGNORED and preserves the upload row for undo fidelity
        uploadRepo.ignoreUpload("u202")
        assertThat(recDao.getRecordingByIdDirect(rQueued)?.fileStatus).isEqualTo(FileStatus.IGNORED)
        assertThat(upDao.getUploadByRecordingId(rQueued)?.uploadId).isEqualTo("u202")
        assertThat(upDao.getPendingUploadsCount()).isEqualTo(0)
        assertThat(uploadRepo.skippedCount.first()).isEqualTo(2)

        // Undo ignore restores READY state while preserving existing upload row
        uploadRepo.unignoreUpload("u202")
        assertThat(recDao.getRecordingByIdDirect(rQueued)?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(upDao.getUploadByRecordingId(rQueued)?.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(upDao.getPendingUploadsCount()).isEqualTo(1)
        assertThat(uploadRepo.skippedCount.first()).isEqualTo(1)

        // "Back up this one" sets READY and queues upload for skipped pre-setup recording
        uploadRepo.backUpSkippedRecording(rOld)
        assertThat(recDao.getRecordingByIdDirect(rOld)?.fileStatus).isEqualTo(FileStatus.READY)
        val restoredUpload = upDao.getUploadByRecordingId(rOld)
        assertThat(restoredUpload?.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(upDao.getPendingUploadsCount()).isEqualTo(2)
        assertThat(uploadRepo.skippedCount.first()).isEqualTo(0)
    }

    @Test
    fun `transitioning RETRY_PENDING to FAILED updates pending and failed counts`() = runTest {
        val recDao = db.recordingDao()
        val upDao = db.uploadDao()

        val rWaiting = recDao.insert(sampleRecording(301, 1_000L, FileStatus.READY))
        val rRetry = recDao.insert(sampleRecording(302, 2_000L, FileStatus.READY))
        val waitingEntity = UploadEntity("u301", rWaiting, null, UploadStatus.WAITING)
        val retryEntity = UploadEntity("u302", rRetry, null, UploadStatus.RETRY_PENDING, retryCount = 1)
        upDao.insert(waitingEntity)
        upDao.insert(retryEntity)

        val initialCounters = uploadRepo.dashboardCounters.first()
        assertThat(initialCounters.pendingCount).isEqualTo(2)
        assertThat(initialCounters.failedCount).isEqualTo(0)

        upDao.update(retryEntity.copy(uploadStatus = UploadStatus.FAILED, retryCount = 6, errorMessage = "Gave up after 6 retries: Timeout"))

        val updatedCounters = uploadRepo.dashboardCounters.first()
        assertThat(updatedCounters.pendingCount).isEqualTo(1)
        assertThat(updatedCounters.failedCount).isEqualTo(1)
    }

    @Test
    fun `dashboardCounters sums uploadedTotalBytes and repository emits activeUploadProgress and recentCompletedBackups`() = runTest {
        val recDao = db.recordingDao()
        val upDao = db.uploadDao()

        val r1 = recDao.insert(sampleRecording(401, 2_000L, FileStatus.READY, fileSize = 1_500_000L))
        val r2 = recDao.insert(sampleRecording(402, 3_000L, FileStatus.READY, fileSize = 2_500_000L))
        val r3 = recDao.insert(sampleRecording(403, 4_000L, FileStatus.READY, fileSize = 3_500_000L))
        val r4 = recDao.insert(sampleRecording(404, 5_000L, FileStatus.READY, fileSize = 4_500_000L))
        val rUploading = recDao.insert(sampleRecording(405, 6_000L, FileStatus.READY, fileSize = 5_000_000L))
        val rOld = recDao.insert(sampleRecording(406, 500L, FileStatus.READY, fileSize = 9_999_999L))
        val rIgnored = recDao.insert(sampleRecording(407, 7_000L, FileStatus.IGNORED, fileSize = 8_888_888L))

        upDao.insert(UploadEntity("u401", r1, "d1", UploadStatus.COMPLETED, uploadCompletedAt = 10_000L))
        upDao.insert(UploadEntity("u402", r2, "d2", UploadStatus.COMPLETED, uploadCompletedAt = 30_000L))
        upDao.insert(UploadEntity("u403", r3, "d3", UploadStatus.COMPLETED, uploadCompletedAt = 20_000L))
        upDao.insert(UploadEntity("u404", r4, "d4", UploadStatus.COMPLETED, uploadCompletedAt = 40_000L))
        upDao.insert(UploadEntity("u405", rUploading, null, UploadStatus.WAITING, bytesUploaded = 0L))
        upDao.insert(UploadEntity("u406", rOld, "d_old", UploadStatus.COMPLETED, uploadCompletedAt = 90_000L))
        upDao.insert(UploadEntity("u407", rIgnored, "d_ign", UploadStatus.COMPLETED, uploadCompletedAt = 95_000L))

        // Simulate streaming bytes before 3s UPLOADING transition, then markUploadingIfStillPending preserves MAX(bytes)
        upDao.updateBytesUploaded("u405", 2_250_000L)
        upDao.markUploadingIfStillPending("u405", bytesUploaded = 0L, startedAt = 50_000L)

        val counters = uploadRepo.dashboardCounters.first()
        assertThat(counters.uploadedCount).isEqualTo(4)
        assertThat(counters.uploadedTotalBytes).isEqualTo(1_500_000L + 2_500_000L + 3_500_000L + 4_500_000L)

        val active = uploadRepo.activeUploadProgress.first()
        assertThat(active).isNotNull()
        assertThat(active!!.recordingId).isEqualTo(rUploading)
        assertThat(active.bytesUploaded).isEqualTo(2_250_000L)
        assertThat(active.progressPercent).isEqualTo(45)

        val recent = uploadRepo.recentCompletedBackups.first()
        assertThat(recent.map { it.recordingId }).containsExactly(r4, r2, r3).inOrder()
    }

    @Test
    fun `pre-setup Room queries filter duplicates and user-ignored rows and revertUnstartedPreSetupUploads only reverts unstarted queue items`() = runTest {
        val recDao = db.recordingDao()
        val upDao = db.uploadDao()
        val firstEnabledTs = 10_000L

        // Pre-setup skipped recording (IGNORED, checksum == null, readyAt == null, ts < firstEnabledTs) -> eligible for backfill
        val rSkippedEligible = recDao.insert(sampleRecording(501, 5_000L, FileStatus.IGNORED))
        // Pre-setup duplicate checksum -> excluded from pre-setup backfill count & restore
        val rDup = recDao.insert(
            sampleRecording(502, 4_000L, FileStatus.IGNORED).copy(checksum = "dup_sha", readyAt = 9_000L)
        )
        // Pre-setup manually cancelled/post-ready IGNORED -> excluded (readyAt != null)
        val rUserIgnored = recDao.insert(
            sampleRecording(503, 3_000L, FileStatus.IGNORED).copy(checksum = null, readyAt = 9_500L)
        )
        // Unstarted pre-setup queued recording (READY + WAITING + retryCount == 0 + uploadStartedAt == null) -> MUST revert
        val rUnstartedOld = recDao.insert(
            sampleRecording(504, 6_000L, FileStatus.READY).copy(checksum = "sha_504", readyAt = 11_000L)
        )
        upDao.insert(UploadEntity("u504", rUnstartedOld, null, UploadStatus.WAITING, retryCount = 0, uploadStartedAt = null))
        // Started / retried pre-setup recording (uploadStartedAt != null) -> must NOT revert
        val rStartedOld = recDao.insert(
            sampleRecording(505, 7_000L, FileStatus.READY).copy(checksum = "sha_505", readyAt = 11_000L)
        )
        upDao.insert(UploadEntity("u505", rStartedOld, null, UploadStatus.UPLOADING, retryCount = 0, uploadStartedAt = 12_000L))
        // Post-setup WAITING recording (ts >= firstEnabledTs) -> must NOT revert
        val rNewWaiting = recDao.insert(
            sampleRecording(506, 12_000L, FileStatus.READY).copy(checksum = "sha_506", readyAt = 12_500L)
        )
        upDao.insert(UploadEntity("u506", rNewWaiting, null, UploadStatus.WAITING, retryCount = 0, uploadStartedAt = null))

        assertThat(recDao.observePreSetupSkippedCount(firstEnabledTs).first()).isEqualTo(1)
        assertThat(recDao.getPreSetupSkippedRecordings(firstEnabledTs).map { it.recordingId })
            .containsExactly(rSkippedEligible)

        assertThat(recDao.getUnstartedPreSetupQueuedRecordings(firstEnabledTs).map { it.recordingId })
            .containsExactly(rUnstartedOld)

        val revertedCount = uploadRepo.revertUnstartedPreSetupUploads(firstEnabledTs)
        assertThat(revertedCount).isEqualTo(1)

        val reverted = recDao.getRecordingByIdDirect(rUnstartedOld)!!
        assertThat(reverted.fileStatus).isEqualTo(FileStatus.IGNORED)
        assertThat(reverted.checksum).isNull()
        assertThat(reverted.readyAt).isNull()
        assertThat(upDao.getUploadByRecordingId(rUnstartedOld)).isNull()

        // Started pre-setup and post-setup recordings preserved untouched
        assertThat(recDao.getRecordingByIdDirect(rStartedOld)?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(upDao.getUploadByRecordingId(rStartedOld)?.uploadStatus).isEqualTo(UploadStatus.UPLOADING)
        assertThat(recDao.getRecordingByIdDirect(rNewWaiting)?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(upDao.getUploadByRecordingId(rNewWaiting)?.uploadStatus).isEqualTo(UploadStatus.WAITING)

        // Duplicates & user-ignored rows preserved
        assertThat(recDao.getRecordingByIdDirect(rDup)?.checksum).isEqualTo("dup_sha")
        assertThat(recDao.getRecordingByIdDirect(rUserIgnored)?.readyAt).isEqualTo(9_500L)

        // Now both rSkippedEligible and reverted rUnstartedOld appear in pre-setup skipped count
        assertThat(recDao.observePreSetupSkippedCount(firstEnabledTs).first()).isEqualTo(2)
    }

    private fun sampleRecording(id: Long, detectedTs: Long, status: FileStatus, fileSize: Long = 1024L) = RecordingEntity(
        recordingId = id,
        originalFilename = "rec_$id.m4a",
        localFileReference = "content://audio/$id",
        fileSize = fileSize,
        fileFormat = "m4a",
        detectedTimestamp = detectedTs,
        fileStatus = status,
        sourceType = SourceType.MEDIASTORE,
        sourceKey = "key_$id"
    )

    private class FakeSettingsRepository(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) {}
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) {}
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setDriveFolderId(folderId: String?) {}
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {
            _flow.value = _flow.value.copy(backupExistingRecordings = includeExisting)
        }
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
}
