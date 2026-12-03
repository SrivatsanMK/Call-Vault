package com.callvault.app.worker

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.callvault.app.data.drive.DriveRepositoryImpl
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
import com.callvault.app.domain.scanner.MediaStoreAudioObserver
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WorkSchedulerTest {

    @After
    fun tearDown() {
        WorkScheduler.onContentTriggerScheduledForTest = null
        WorkScheduler.onReconciliationScheduledForTest = null
        WorkScheduler.onReconciliationCancelledForTest = null
        WorkScheduler.onExistingBackfillScheduledForTest = null
        WorkScheduler.onExistingBackfillCancelledForTest = null
    }

    @Test
    fun `scheduleUploadWork network constraint is UNMETERED when wifiOnly is true`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        val wm = WorkManager.getInstance(context)
        val repo = FakeSettingsRepo(wifiOnly = true)

        val request = WorkScheduler.buildUploadWorkRequest(wifiOnly = true)
        assertThat(request.workSpec.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)

        WorkScheduler.scheduleUploadWork(context, repo, policy = ExistingWorkPolicy.REPLACE)
        val infos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(infos).hasSize(1)
        assertThat(infos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
    }

    @Test
    fun `scheduleUploadWork network constraint is CONNECTED when wifiOnly is false`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        val wm = WorkManager.getInstance(context)
        val repo = FakeSettingsRepo(wifiOnly = false)

        val request = WorkScheduler.buildUploadWorkRequest(wifiOnly = false)
        assertThat(request.workSpec.constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)

        WorkScheduler.scheduleUploadWork(context, repo, policy = ExistingWorkPolicy.REPLACE)
        val infos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(infos).hasSize(1)
        assertThat(infos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
    }

    @Test
    fun `scheduleUploadWork defaults to CONNECTED for fresh install and REPLACE updates constraint on setting change`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        val wm = WorkManager.getInstance(context)
        val defaults = AppSettings()
        assertThat(defaults.wifiOnly).isFalse()

        val repo = FakeSettingsRepo(wifiOnly = defaults.wifiOnly)
        WorkScheduler.scheduleUploadWork(context, repo, policy = ExistingWorkPolicy.APPEND_OR_REPLACE)
        val initialInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(initialInfos).hasSize(1)
        assertThat(initialInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)

        // Switch to Wi-Fi only and re-enqueue with REPLACE
        repo.setWifiOnly(true)
        WorkScheduler.scheduleUploadWork(context, repo, policy = ExistingWorkPolicy.REPLACE)
        val wifiOnlyInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(wifiOnlyInfos).hasSize(1)
        assertThat(wifiOnlyInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)

        // Switch back to Mobile data & Wi-Fi and re-enqueue with REPLACE
        repo.setWifiOnly(false)
        WorkScheduler.scheduleUploadWork(context, repo, policy = ExistingWorkPolicy.REPLACE)
        val mobileAndWifiInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(mobileAndWifiInfos).hasSize(1)
        assertThat(mobileAndWifiInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
    }

    @Test
    fun `scheduleUploadWork does not enqueue when backupEnabled is false`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        val wm = WorkManager.getInstance(context)
        val disabledRepo = FakeSettingsRepo(wifiOnly = false, backupEnabled = false)

        WorkScheduler.scheduleUploadWork(context, disabledRepo, policy = ExistingWorkPolicy.REPLACE)

        assertThat(wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()).isEmpty()
    }

    @Test
    fun `content trigger work request uses 1s update delay, 8s max delay, and MediaStore Audio URI only`() {
        assertThat(WorkScheduler.CONTENT_TRIGGER_UPDATE_DELAY_SECONDS).isEqualTo(1L)
        assertThat(WorkScheduler.CONTENT_TRIGGER_MAX_DELAY_SECONDS).isEqualTo(8L)

        val request = WorkScheduler.buildContentTriggerWorkRequest()
        val constraints = request.workSpec.constraints

        assertThat(constraints.contentTriggerUpdateDelayMillis).isEqualTo(TimeUnit.SECONDS.toMillis(1L))
        assertThat(constraints.contentTriggerMaxDelayMillis).isEqualTo(TimeUnit.SECONDS.toMillis(8L))
        assertThat(constraints.contentUriTriggers).hasSize(1)
        val trigger = constraints.contentUriTriggers.first()
        assertThat(trigger.uri).isEqualTo(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        assertThat(trigger.isTriggeredForDescendants).isTrue()
    }

    @Test
    fun `expedited scan work request runs ReconciliationWorker with RUN_AS_NON_EXPEDITED_WORK_REQUEST fallback`() {
        val request = WorkScheduler.buildExpeditedScanWorkRequest()

        assertThat(request.workSpec.workerClassName).isEqualTo(ReconciliationWorker::class.java.name)
        assertThat(request.workSpec.expedited).isTrue()
        assertThat(request.workSpec.outOfQuotaPolicy)
            .isEqualTo(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        assertThat(request.workSpec.initialDelay).isEqualTo(0L)
    }

    @Test
    fun `upload work request always runs with zero delay while wakeup work holds retry delay`() {
        val immediateReq = WorkScheduler.buildUploadWorkRequest(wifiOnly = false, isExpedited = true)
        assertThat(immediateReq.workSpec.initialDelay).isEqualTo(0L)
        assertThat(immediateReq.workSpec.expedited).isTrue()

        val nonExpeditedReq = WorkScheduler.buildUploadWorkRequest(wifiOnly = true, isExpedited = false)
        assertThat(nonExpeditedReq.workSpec.initialDelay).isEqualTo(0L)
        assertThat(nonExpeditedReq.workSpec.expedited).isFalse()

        val wakeupReq = RetryScheduler.buildWakeupWorkRequest(
            wifiOnly = false,
            initialDelayMillis = TimeUnit.MINUTES.toMillis(15L)
        )
        assertThat(wakeupReq.workSpec.initialDelay).isEqualTo(TimeUnit.MINUTES.toMillis(15L))
        assertThat(wakeupReq.workSpec.expedited).isFalse()
    }

    @Test
    fun `BootReceiver re-registers content trigger on reboot and MY_PACKAGE_REPLACED app update`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var registeredCount = 0
        WorkScheduler.onContentTriggerScheduledForTest = { registeredCount++ }

        val receiver = BootReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        receiver.onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        assertThat(registeredCount).isEqualTo(2)
    }

    @Test
    fun `reconciliation is not scheduled when backup off, no folder, or no Drive`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        val wm = WorkManager.getInstance(context)

        // 1. Backup disabled
        val backupOffRepo = FakeSettingsRepo(
            wifiOnly = false,
            backupEnabled = false,
            googleAccountEmail = "user@example.com",
            selectedFolderUri = "Recordings/Call"
        )
        WorkScheduler.scheduleReconciliationWorker(context, backupOffRepo)
        assertThat(wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_RECONCILIATION).get()).isEmpty()

        // 2. No folder selected
        val noFolderRepo = FakeSettingsRepo(
            wifiOnly = false,
            backupEnabled = true,
            googleAccountEmail = "user@example.com",
            selectedFolderUri = null
        )
        WorkScheduler.scheduleReconciliationWorker(context, noFolderRepo)
        assertThat(wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_RECONCILIATION).get()).isEmpty()

        // 3. Drive disconnected
        val noDriveRepo = FakeSettingsRepo(
            wifiOnly = false,
            backupEnabled = true,
            googleAccountEmail = null,
            selectedFolderUri = "Recordings/Call"
        )
        WorkScheduler.scheduleReconciliationWorker(context, noDriveRepo)
        assertThat(wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_RECONCILIATION).get()).isEmpty()
    }

    @Test
    fun `reconciliation schedules 30m flex 10m for MediaStore, 15m for SAF with UPDATE policy, and cancels when disabled`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        val wm = WorkManager.getInstance(context)

        val repo = FakeSettingsRepo(
            wifiOnly = false,
            backupEnabled = true,
            googleAccountEmail = "user@example.com",
            selectedFolderUri = "Recordings/Call"
        )

        // MediaStore source -> 30 minutes (flex 10)
        WorkScheduler.scheduleReconciliationWorker(context, repo)
        val mediaInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_RECONCILIATION).get()
        assertThat(mediaInfos).hasSize(1)
        assertThat(mediaInfos[0].state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(mediaInfos[0].periodicityInfo?.repeatIntervalMillis)
            .isEqualTo(TimeUnit.MINUTES.toMillis(30L))
        assertThat(mediaInfos[0].periodicityInfo?.flexIntervalMillis)
            .isEqualTo(TimeUnit.MINUTES.toMillis(10L))

        // Switch source to SAF -> updated via ExistingPeriodicWorkPolicy.UPDATE to 15 minutes
        repo.setSelectedFolderUri(
            "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall",
            "Call"
        )
        WorkScheduler.scheduleReconciliationWorker(context, repo)
        val safInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_RECONCILIATION).get()
        assertThat(safInfos).hasSize(1)
        assertThat(safInfos[0].state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(safInfos[0].periodicityInfo?.repeatIntervalMillis)
            .isEqualTo(TimeUnit.MINUTES.toMillis(15L))
        assertThat(safInfos[0].periodicityInfo?.flexIntervalMillis)
            .isEqualTo(TimeUnit.MINUTES.toMillis(5L))

        // Turn backup off -> cancelled
        repo.setBackupEnabled(false)
        WorkScheduler.scheduleReconciliationWorker(context, repo)
        val cancelledInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_RECONCILIATION).get()
        assertThat(cancelledInfos).hasSize(1)
        assertThat(cancelledInfos[0].state).isEqualTo(WorkInfo.State.CANCELLED)
    }

    @Test
    fun `regression - speed-critical constants and direct hand-off path remain unchanged`() = runTest {
        // 1s / 8s MediaStore content-trigger delays
        assertThat(WorkScheduler.CONTENT_TRIGGER_UPDATE_DELAY_SECONDS).isEqualTo(1L)
        assertThat(WorkScheduler.CONTENT_TRIGGER_MAX_DELAY_SECONDS).isEqualTo(8L)
        assertThat(MediaStoreAudioObserver.DEBOUNCE_DELAY_MS).isEqualTo(1_000L)

        // In-process stability loop timings
        assertThat(StabilityChecker.FAST_PATH_SAMPLE_INTERVAL_MS).isEqualTo(1_500L)
        assertThat(StabilityChecker.FAST_PATH_MAX_WAIT_MS).isEqualTo(15_000L)
        assertThat(StabilityChecker.MEDIASTORE_REQUIRED_SAMPLES).isEqualTo(2)
        assertThat(StabilityChecker.SAF_REQUIRED_SAMPLES).isEqualTo(3)

        // 5 MB resumable chunking
        assertThat(DriveRepository.MULTIPART_THRESHOLD_BYTES).isEqualTo(5L * 1024L * 1024L)
        assertThat(DriveRepositoryImpl.CHUNK_SIZE).isEqualTo(5 * 1024 * 1024)

        // Expedited upload work
        val uploadReq = WorkScheduler.buildUploadWorkRequest(wifiOnly = false, isExpedited = true)
        assertThat(uploadReq.workSpec.expedited).isTrue()
        assertThat(uploadReq.workSpec.outOfQuotaPolicy)
            .isEqualTo(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        assertThat(uploadReq.workSpec.initialDelay).isEqualTo(0L)

        // Direct hand-off enabled: StabilityChecker completes upload in-process via UploadProcessor
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = FakeSettingsRepo(
            wifiOnly = false,
            backupEnabled = true,
            googleAccountEmail = "user@example.com",
            selectedFolderUri = "Recordings/Call"
        )
        val recordingDao = InMemoryRecordingDao().apply {
            recordings[1L] = RecordingEntity(
                recordingId = 1L,
                originalFilename = "call.m4a",
                localFileReference = "content://media/external/audio/media/1",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_000_000L,
                fileStatus = FileStatus.STABILIZING,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "ms_1",
                fileModifiedAt = 1_700_000_000_000L
            )
        }
        val uploadDao = InMemoryUploadDao()
        var directMultipartUploads = 0
        val driveRepo = object : DriveRepository {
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
            ): Result<DriveUploadResult> {
                directMultipartUploads++
                return Result.success(DriveUploadResult("drive_1", filename, fileSize))
            }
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
            ) = Result.success(DriveUploadResult("drive_1", filename, fileSize))
        }
        val authManager = object : GoogleAuthManager {
            override val authState: StateFlow<AuthState> = MutableStateFlow(AuthState.CONNECTED)
            override suspend fun signInWithGoogle(activity: Activity) = SignInResult.Cancelled()
            override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String) =
                AuthorizationResult.Cancelled()
            override suspend fun getSilentAccessToken(context: Context) = SilentTokenResult.Token("tok")
            override fun invalidateCachedToken() {}
            override fun setAuthState(state: AuthState) {}
            override suspend fun disconnect(context: Context) {}
        }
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
            delayProvider = { ms -> delay(ms) }
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        var fallbackWorkerScheduled = 0
        val checker = StabilityChecker(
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
            delayProvider = { ms -> delay(ms) }
            onUploadWorkScheduled = { fallbackWorkerScheduled++ }
            fileProbeOverride = { _, _ ->
                StabilityChecker.FileSample(true, 4096L, 1_700_000_000_000L, isPending = false)
            }
            canOpenReadableOverride = { true }
            durationExtractorOverride = { 10_000L }
            checksumOverride = { "sha_1" }
        }

        val outcome = checker.stabilizeFastPathOrFallback(1L, isPending = false, SourceType.MEDIASTORE)
        assertThat(outcome).isEqualTo(StabilityChecker.FastPathResult.READY)
        assertThat(directMultipartUploads).isEqualTo(1)
        assertThat(fallbackWorkerScheduled).isEqualTo(0)
        assertThat(uploadDao.uploads.values.first().uploadStatus).isEqualTo(UploadStatus.COMPLETED)
    }

    @Test
    fun `scheduleContentTriggerWorker avoids duplicate queued trigger work when already ENQUEUED`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        val wm = WorkManager.getInstance(context)

        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            WorkScheduler.scheduleContentTriggerWorker(context)
            WorkScheduler.scheduleContentTriggerWorker(context)
        }

        val infos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_CONTENT_TRIGGER).get()
        assertThat(infos).hasSize(1)
        assertThat(infos.first().state).isEqualTo(WorkInfo.State.ENQUEUED)
    }

    @Test
    fun `scheduleExistingBackfillScan enqueues unique work with KEY_BACKFILL_EXISTING and cancelExistingBackfillScan cancels it`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Use a synchronous task executor (for DB state transitions) with a deferred worker executor
        // so the unconstrained expedited request stays ENQUEUED for state inspection and cancellation.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setTaskExecutor(SynchronousExecutor())
                .setExecutor { /* defer execution */ }
                .build()
        )
        val wm = WorkManager.getInstance(context)

        val request = WorkScheduler.buildExistingBackfillWorkRequest()
        assertThat(request.workSpec.workerClassName).isEqualTo(ReconciliationWorker::class.java.name)
        assertThat(request.workSpec.input.getBoolean(WorkScheduler.KEY_BACKFILL_EXISTING, false)).isTrue()
        assertThat(request.workSpec.expedited).isTrue()
        assertThat(request.workSpec.outOfQuotaPolicy)
            .isEqualTo(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)

        WorkScheduler.scheduleExistingBackfillScan(context)
        val enqueuedInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_EXISTING_BACKFILL).get()
        assertThat(enqueuedInfos).hasSize(1)
        assertThat(enqueuedInfos.first().state).isIn(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING))

        WorkScheduler.cancelExistingBackfillScan(context)
        val afterCancelInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_EXISTING_BACKFILL).get()
        assertThat(afterCancelInfos.first().state).isEqualTo(WorkInfo.State.CANCELLED)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private class FakeSettingsRepo(
        wifiOnly: Boolean,
        backupEnabled: Boolean = true,
        googleAccountEmail: String? = "user@example.com",
        selectedFolderUri: String? = "Recordings/Call"
    ) : SettingsRepository {
        private val _flow = MutableStateFlow(
            AppSettings(
                wifiOnly = wifiOnly,
                backupEnabled = backupEnabled,
                googleAccountEmail = googleAccountEmail,
                selectedFolderUri = selectedFolderUri,
                driveFolderId = "cached_folder"
            )
        )
        override val settings: Flow<AppSettings> = _flow.asStateFlow()

        override suspend fun setGoogleAccountEmail(email: String?) {
            _flow.value = _flow.value.copy(googleAccountEmail = email)
        }
        override suspend fun setBackupEnabled(enabled: Boolean) {
            _flow.value = _flow.value.copy(backupEnabled = enabled)
        }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {
            _flow.value = _flow.value.copy(selectedFolderUri = uri, selectedFolderDisplayName = displayName)
        }
        override suspend fun setWifiOnly(wifiOnly: Boolean) {
            _flow.value = _flow.value.copy(wifiOnly = wifiOnly)
        }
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

    private class InMemoryRecordingDao : RecordingDao {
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
        override fun getRecordingById(recordingId: Long) = kotlinx.coroutines.flow.flowOf(recordings[recordingId])
        override suspend fun getRecordingByIdDirect(recordingId: Long) = recordings[recordingId]
        override suspend fun getRecordingBySourceKey(sourceKey: String) = recordings.values.firstOrNull { it.sourceKey == sourceKey }
        override fun getRecordingsByStatus(status: FileStatus) = kotlinx.coroutines.flow.flowOf(emptyList<RecordingEntity>())
        override suspend fun getStuckOrStabilizingRecordings(): List<RecordingEntity> = emptyList()
        override suspend fun countRecordingsOlderThan(timestamp: Long) = 0
        override fun observePreSetupSkippedCount(firstEnabledTs: Long) = kotlinx.coroutines.flow.flowOf(0)
        override suspend fun getPreSetupSkippedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override suspend fun getUnstartedPreSetupQueuedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override fun getAllRecordings() = kotlinx.coroutines.flow.flowOf(recordings.values.toList())
        override suspend fun delete(recording: RecordingEntity) {}
        override suspend fun deleteAll() {}
    }

    private class InMemoryUploadDao : UploadDao {
        val uploads = mutableMapOf<String, UploadEntity>()
        override suspend fun insertIgnore(upload: UploadEntity): Long {
            uploads[upload.uploadId] = upload
            return 1L
        }
        override suspend fun insert(upload: UploadEntity) { uploads[upload.uploadId] = upload }
        override suspend fun insertAll(uploads: List<UploadEntity>) {}
        override suspend fun update(upload: UploadEntity) { uploads[upload.uploadId] = upload }
        override fun getUploadById(uploadId: String) = kotlinx.coroutines.flow.flowOf(uploads[uploadId])
        override suspend fun getUploadByIdSync(uploadId: String) = uploads[uploadId]
        override suspend fun updateUploadProgress(uploadId: String, status: UploadStatus, bytesUploaded: Long, startedAt: Long) {}
        override suspend fun markUploadingIfStillPending(uploadId: String, bytesUploaded: Long, startedAt: Long) = 0
        override suspend fun updateResumableSession(uploadId: String, sessionUri: String) {}
        override suspend fun updateBytesUploaded(uploadId: String, bytesUploaded: Long) {}
        override suspend fun updateUploadStatus(uploadId: String, status: UploadStatus) {}
        override suspend fun scheduleRetry(uploadId: String, lastFailureAt: Long, nextRetryAt: Long, errorMessage: String) {}
        override suspend fun updateRetryNextAttemptAt(uploadId: String, nextRetryAt: Long) {}
        override suspend fun markCompleted(uploadId: String, googleDriveFileId: String, completedAt: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(uploadStatus = UploadStatus.COMPLETED, googleDriveFileId = googleDriveFileId, uploadCompletedAt = completedAt, nextRetryAt = null) }
        }
        override suspend fun markUploadEnqueuedIfNull(recordingId: Long, enqueuedAt: Long) {}
        override suspend fun markUploadStartedIfNull(uploadId: String, startedAt: Long) {}
        override suspend fun markTokenReadyIfNull(uploadId: String, tokenReadyAt: Long) {}
        override suspend fun markFolderReadyIfNull(uploadId: String, folderReadyAt: Long) {}
        override suspend fun getNextPendingUpload(now: Long): UploadEntity? = null
        override suspend fun getNextPendingUploadExcluding(now: Long, excludedUploadIds: List<String>): UploadEntity? = null
        override suspend fun getOldestEligiblePendingUpload(now: Long): UploadEntity? = null
        override suspend fun getPendingUploadsCount(): Int = 0
        override suspend fun getDuePendingUploadsCount(now: Long): Int = 0
        override suspend fun getMinNextRetryAt(): Long? = null
        override suspend fun hasDueRetryPending(now: Long): Boolean = false
        override suspend fun getRetryPendingUploads(): List<UploadEntity> = emptyList()
        override suspend fun resetStuckUploads(cutoffTimestamp: Long) = 0
        override suspend fun updateStatusAndErrorWithoutIncrementingRetry(uploadId: String, status: UploadStatus, errorMessage: String?) {}
        override suspend fun markFailedWithFinalError(uploadId: String, errorMessage: String) {}
        override suspend fun markFailedWithFailureTimestamp(uploadId: String, errorMessage: String, lastFailureAt: Long) {}
        override suspend fun getUploadByRecordingId(recordingId: Long) = uploads.values.firstOrNull { it.recordingId == recordingId }
        override fun getUploadsByStatus(status: UploadStatus) = kotlinx.coroutines.flow.flowOf(emptyList<UploadEntity>())
        override suspend fun countCompletedUploadsWithChecksum(checksum: String) = 0
        override fun getTotalRecordingsCount() = kotlinx.coroutines.flow.flowOf(0)
        override fun getUploadedCount() = kotlinx.coroutines.flow.flowOf(0)
        override fun getPendingCount() = kotlinx.coroutines.flow.flowOf(0)
        override fun getFailedCount() = kotlinx.coroutines.flow.flowOf(0)
        override fun getUploadedCountSince(minTimestamp: Long) = kotlinx.coroutines.flow.flowOf(0)
        override fun getPendingCountSince(minTimestamp: Long) = kotlinx.coroutines.flow.flowOf(0)
        override fun getFailedCountSince(minTimestamp: Long) = kotlinx.coroutines.flow.flowOf(0)
        override fun getLastSuccessfulBackupTimestamp() = kotlinx.coroutines.flow.flowOf<Long?>(null)
        override fun getLastSuccessfulBackupTimestampSince(minTimestamp: Long) = kotlinx.coroutines.flow.flowOf<Long?>(null)
        override fun getUploadedTotalBytesSince(minTimestamp: Long) = kotlinx.coroutines.flow.flowOf(0L)
        override fun getActiveUploading() = kotlinx.coroutines.flow.flowOf<RecordingWithUpload?>(null)
        override fun getRecentCompletedBackups(minTimestamp: Long, limit: Int) = kotlinx.coroutines.flow.flowOf(emptyList<RecordingWithUpload>())
        override fun getPagedHistory() = emptyPaging()
        override fun getPagedHistoryFiltered(status: UploadStatus) = emptyPaging()
        override fun getAllHistory() = kotlinx.coroutines.flow.flowOf(emptyList<RecordingWithUpload>())
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailed() = 0
        override fun getPagedHistoryWithFilters(status: UploadStatus?, startDate: Long?, endDate: Long?) = emptyPaging()
        override fun getSkippedCount() = kotlinx.coroutines.flow.flowOf(0)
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
