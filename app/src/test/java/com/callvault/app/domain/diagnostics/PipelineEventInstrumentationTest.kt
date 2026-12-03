package com.callvault.app.domain.diagnostics

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.callvault.app.data.drive.ContentStreamProvider
import com.callvault.app.data.drive.DriveRepositoryImpl
import com.callvault.app.data.local.CallVaultDatabase
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.auth.AuthDiagnostics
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
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.DiscoveredRecording
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.domain.source.RecordingSource
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.callvault.app.worker.ContentUriTriggerWorker
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import com.callvault.app.worker.WorkerEntryPoint
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PipelineEventInstrumentationTest {

    private lateinit var context: Context
    private lateinit var db: CallVaultDatabase
    private lateinit var recordedEvents: MutableList<PipelineEventEntity>
    private lateinit var recordingLogger: PipelineEventLogger
    private var nowMillis = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        db = Room.inMemoryDatabaseBuilder(context, CallVaultDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        recordedEvents = mutableListOf()
        recordingLogger = object : PipelineEventLogger {
            override suspend fun log(
                stage: PipelineStage,
                result: PipelineResult,
                reasonCode: PipelineReasonCode,
                recordingId: Long?,
                details: String?
            ) {
                recordedEvents.add(
                    PipelineEventEntity(
                        id = recordedEvents.size + 1L,
                        recordingId = recordingId,
                        timestamp = nowMillis,
                        stage = stage.name,
                        result = result.name,
                        reasonCode = reasonCode.name,
                        details = PipelineEventLogger.sanitizeDetails(details)
                    )
                )
            }
        }
    }

    @After
    fun tearDown() {
        WorkScheduler.onContentTriggerScheduledForTest = null
        WorkScheduler.onUploadWorkScheduledForTest = null
        db.close()
    }

    @Test
    fun `scanner, stability checker, upload processor, and retry scheduler emit full reasonCode chain`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = MockWebServer().apply { start() }
        try {
            val baseTime = 1_700_000_000_000L
            nowMillis = baseTime
            val settingsRepo = FakeSettingsRepo(
                AppSettings(
                    googleAccountEmail = "user@example.com",
                    backupEnabled = true,
                    selectedFolderUri = "Recordings/Call",
                    driveFolderId = "drive_folder",
                    backupExistingRecordings = false,
                    backupFirstEnabledTimestamp = baseTime - 50_000L,
                    wifiOnly = false
                )
            )
            val authManager = FakeAuthManager()
            val notifHelper = NotificationHelper(context, settingsRepo)
            val bytes = ByteArray(16_384) { 0x11 }
            val driveRepo = DriveRepositoryImpl(
                okHttpClient = OkHttpClient(),
                settingsRepository = settingsRepo,
                streamProvider = ContentStreamProvider { ByteArrayInputStream(bytes) },
                baseUrl = server.url("/").toString().trimEnd('/')
            )

            val uploadProcessor = UploadProcessor(
                context = context,
                uploadDao = db.uploadDao(),
                recordingDao = db.recordingDao(),
                driveRepository = driveRepo,
                googleAuthManager = authManager,
                settingsRepository = settingsRepo,
                notificationHelper = notifHelper,
                pipelineEventLogger = recordingLogger
            ).apply {
                ioDispatcher = dispatcher
                slowUploadIndicatorDelayMs = 0L
                currentTimeMillisProvider = { nowMillis }
                networkConnectedProvider = { true }
                networkMeteredProvider = { false }
            }

            val stabilityChecker = StabilityChecker(
                context = context,
                recordingDao = db.recordingDao(),
                uploadDao = db.uploadDao(),
                settingsRepository = settingsRepo,
                notificationHelper = notifHelper,
                googleAuthManager = authManager,
                driveRepository = driveRepo,
                uploadProcessor = uploadProcessor,
                pipelineEventLogger = recordingLogger
            ).apply {
                ioDispatcher = dispatcher
                delayProvider = { _ -> }
                currentTimeMillisProvider = { nowMillis }
                fileProbeOverride = { _, _ ->
                    StabilityChecker.FileSample(exists = true, sizeBytes = bytes.size.toLong(), lastModifiedMillis = baseTime, isPending = false)
                }
                canOpenReadableOverride = { true }
                durationExtractorOverride = { 10_000L }
                checksumOverride = { "sha-rec-new" }
                onStabilityCheckEnqueued = { _, _ -> }
                onUploadWorkScheduled = {}
            }

            val fakeSource = object : RecordingSource {
                override fun isAccessible(config: FolderConfig) = AccessState.OK
                override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = emptyList()
                override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = listOf(
                    DiscoveredRecording(
                        originalFilename = "Old_Call.m4a",
                        contentUri = "content://media/1",
                        fileSize = 4_000L,
                        fileFormat = "m4a",
                        detectedTimestamp = baseTime - 200_000L,
                        sourceType = SourceType.MEDIASTORE,
                        sourceKey = "old_1",
                        isPending = false
                    ),
                    DiscoveredRecording(
                        originalFilename = "New_Call.m4a",
                        contentUri = "content://media/2",
                        fileSize = bytes.size.toLong(),
                        fileFormat = "m4a",
                        detectedTimestamp = baseTime - 5_000L,
                        sourceType = SourceType.MEDIASTORE,
                        sourceKey = "new_2",
                        isPending = false
                    )
                )
            }

            val folderAccessManager = FolderAccessManager(
                MediaStoreRecordingSource(context, DeviceProfileManager(context)),
                SafRecordingSource(context),
                settingsRepo,
                notifHelper
            ).apply { customActiveSource = fakeSource }

            val scanner = RecordingScanner(
                folderAccessManager = folderAccessManager,
                recordingDao = db.recordingDao(),
                settingsRepository = settingsRepo,
                stabilityChecker = stabilityChecker,
                pipelineEventLogger = recordingLogger
            ).apply {
                ioDispatcher = dispatcher
                currentTimeMillisProvider = { nowMillis }
            }

            // Enqueue HTTP 503 on first attempt, then 200 on retry
            server.enqueue(MockResponse().setResponseCode(503).setBody("unavailable"))
            scanner.scanNow()

            val retryScheduler = RetryScheduler(context, db.uploadDao(), settingsRepo, recordingLogger)
            retryScheduler.scheduleNextWakeup()

            val firstCodes = recordedEvents.map { it.reasonCode }
            assertThat(firstCodes).containsAtLeast(
                "SCAN_STARTED",
                "FILE_IGNORED_OLD",
                "FILE_DISCOVERED",
                "STABILITY_OK",
                "UPLOAD_QUEUED",
                "UPLOAD_STARTED",
                "UPLOAD_FAILED",
                "SCAN_FINISHED",
                "WORK_RESCHEDULED"
            )
            val failedEv = recordedEvents.first { it.reasonCode == "UPLOAD_FAILED" }
            assertThat(failedEv.details).contains("SERVER_ERROR")
            assertThat(failedEv.details).contains("503")
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `content trigger worker logs TRIGGER_SKIPPED_UNRELATED, TRIGGER_FALLBACK_SCAN, and TRIGGER_FIRED`() = runTest {
        val settingsRepo = FakeSettingsRepo(
            AppSettings(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call"
            )
        )
        val notifHelper = NotificationHelper(context, settingsRepo)
        val folderAccess = FolderAccessManager(
            MediaStoreRecordingSource(context, DeviceProfileManager(context)),
            SafRecordingSource(context),
            settingsRepo,
            notifHelper
        )
        val processor = UploadProcessor(
            context, db.uploadDao(), db.recordingDao(),
            DriveRepositoryImpl(OkHttpClient(), settingsRepo, { null }),
            FakeAuthManager(), settingsRepo, notifHelper, recordingLogger
        )
        val checker = StabilityChecker(
            context, db.recordingDao(), db.uploadDao(), settingsRepo, notifHelper,
            FakeAuthManager(), DriveRepositoryImpl(OkHttpClient(), settingsRepo, { null }),
            processor, recordingLogger
        )
        val scanner = RecordingScanner(folderAccess, db.recordingDao(), settingsRepo, checker, recordingLogger)
        val entryPoint = object : WorkerEntryPoint {
            override fun recordingScanner() = scanner
            override fun stabilityChecker() = checker
            override fun notificationHelper() = notifHelper
            override fun settingsRepository() = settingsRepo
            override fun googleAuthManager() = FakeAuthManager()
            override fun uploadDao() = db.uploadDao()
            override fun backgroundActivityRepository() = object : BackgroundActivityRepository {
                override fun observeLast7Days() = flowOf(BackgroundActivitySummary())
                override suspend fun recordWorkerRun(type: WorkerRunType) {}
            }
            override fun retryScheduler() = RetryScheduler(context, db.uploadDao(), settingsRepo, recordingLogger)
            override fun pipelineEventLogger() = recordingLogger
            override fun uploadWatchdog() = com.callvault.app.domain.usecase.UploadWatchdog(
                context, db.uploadDao(), db.recordingDao(), settingsRepo, FakeAuthManager(), processor, recordingLogger
            )
            override fun pendingTooLongDetector() = com.callvault.app.domain.usecase.PendingTooLongDetector(
                context, db.pipelineEventDao(), settingsRepo, FakeAuthManager(), folderAccess, processor, notifHelper, recordingLogger
            )
        }
        WorkScheduler.onContentTriggerScheduledForTest = {}

        // 1. Unrelated trigger
        val w1 = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .setTriggeredContentUris(listOf(Uri.parse("content://media/external/audio/media/10")))
            .build().apply {
                entryPointOverride = entryPoint
                audioQueryOverride = {
                    ContentUriTriggerWorker.TriggeredMediaQueryResult.Resolved(
                        listOf(ContentUriTriggerWorker.TriggeredAudioItem(10L, "Music/", "song.mp3"))
                    )
                }
            }
        w1.doWork()

        // 2. Fallback scan (empty URIs)
        val w2 = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .build().apply { entryPointOverride = entryPoint }
        w2.doWork()

        // 3. Matched scan
        val w3 = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .setTriggeredContentUris(listOf(Uri.parse("content://media/external/audio/media/11")))
            .build().apply {
                entryPointOverride = entryPoint
                audioQueryOverride = {
                    ContentUriTriggerWorker.TriggeredMediaQueryResult.Resolved(
                        listOf(ContentUriTriggerWorker.TriggeredAudioItem(11L, "Recordings/Call/", "call.m4a"))
                    )
                }
            }
        w3.doWork()

        assertThat(recordedEvents.map { it.reasonCode }).containsAtLeast(
            "TRIGGER_SKIPPED_UNRELATED",
            "TRIGGER_FALLBACK_SCAN",
            "TRIGGER_FIRED"
        )
    }

    @Test
    fun `upload processor logs UPLOAD_SKIPPED_WIFI_ONLY, UPLOAD_SKIPPED_NO_NETWORK, UPLOAD_PAUSED_AUTH, and UPLOAD_PAUSED_QUOTA`() = runTest {
        val settingsFlow = MutableStateFlow(
            AppSettings(
                googleAccountEmail = "u@gmail.com",
                backupEnabled = true,
                selectedFolderUri = "content://folder",
                driveFolderId = "folder_id",
                wifiOnly = true
            )
        )
        val settingsRepo = object : SettingsRepository by FakeSettingsRepo(settingsFlow.value) {
            override val settings: Flow<AppSettings> = settingsFlow
        }
        val authManager = FakeAuthManager()
        val notifHelper = NotificationHelper(context, settingsRepo)
        var connected = true
        var metered = true
        var failWithQuota = false

        val fakeDriveRepo = object : DriveRepository {
            override suspend fun ensureBackupFolder(accessToken: String) = Result.success("folder_id")
            override suspend fun getOrResolveBackupFolder(accessToken: String) = Result.success("folder_id")
            override suspend fun invalidateAndRecreateBackupFolder(accessToken: String, staleFolderId: String?) = Result.success("folder_id")
            override suspend fun findFileByName(accessToken: String, folderId: String, filename: String): Result<DriveFileMetadata?> = Result.success(null)
            override suspend fun uploadFileMultipart(accessToken: String, folderId: String, localFileReference: String, filename: String, mimeType: String, fileSize: Long, onProgress: suspend (Long, Long) -> Unit) =
                if (failWithQuota) Result.failure(DriveError.QuotaExceeded()) else Result.success(DriveUploadResult("df", filename, fileSize))
            override suspend fun uploadFileResumable(accessToken: String, folderId: String, localFileReference: String, filename: String, mimeType: String, fileSize: Long, existingSessionUri: String?, onSessionInitiated: suspend (String) -> Unit, onProgress: suspend (Long, Long) -> Unit) =
                if (failWithQuota) Result.failure(DriveError.QuotaExceeded()) else Result.success(DriveUploadResult("df", filename, fileSize))
        }

        val processor = UploadProcessor(
            context, db.uploadDao(), db.recordingDao(), fakeDriveRepo, authManager, settingsRepo, notifHelper, recordingLogger
        ).apply {
            slowUploadIndicatorDelayMs = 0L
            networkConnectedProvider = { connected }
            networkMeteredProvider = { metered }
        }

        val rId = db.recordingDao().insert(
            RecordingEntity(
                recordingId = 50L,
                originalFilename = "Call_50.m4a",
                localFileReference = "content://audio/50",
                fileSize = 2048L,
                fileFormat = "m4a",
                detectedTimestamp = nowMillis,
                fileStatus = FileStatus.READY,
                checksum = "chk-50",
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "k50"
            )
        )
        db.uploadDao().insert(UploadEntity("u-50", rId, uploadStatus = UploadStatus.WAITING))

        // Metered + wifiOnly -> UPLOAD_SKIPPED_WIFI_ONLY
        processor.processUpload("u-50")
        // Offline -> UPLOAD_SKIPPED_NO_NETWORK
        connected = false
        processor.processUpload("u-50")
        // Auth expired -> UPLOAD_PAUSED_AUTH
        connected = true
        metered = false
        authManager.nextToken = SilentTokenResult.NeedsConsent("Need consent")
        processor.processUpload("u-50")
        // Quota exceeded -> UPLOAD_PAUSED_QUOTA
        authManager.nextToken = SilentTokenResult.Token("tok")
        failWithQuota = true
        processor.processUpload("u-50")

        assertThat(recordedEvents.map { it.reasonCode }).containsAtLeast(
            "UPLOAD_SKIPPED_WIFI_ONLY",
            "UPLOAD_SKIPPED_NO_NETWORK",
            "UPLOAD_PAUSED_AUTH",
            "UPLOAD_PAUSED_QUOTA"
        )
    }

    @Test
    fun `logs FILE_STILL_GROWING, STABILITY_GAVE_UP, UPLOAD_COMPLETED, and WORKER_STOPPED`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val settingsRepo = FakeSettingsRepo(
            AppSettings(
                googleAccountEmail = "u@gmail.com",
                backupEnabled = true,
                selectedFolderUri = "content://folder",
                driveFolderId = "folder_id"
            )
        )
        val authManager = FakeAuthManager()
        val notifHelper = NotificationHelper(context, settingsRepo)
        val fakeDriveRepo = object : DriveRepository {
            override suspend fun ensureBackupFolder(accessToken: String) = Result.success("folder_id")
            override suspend fun getOrResolveBackupFolder(accessToken: String) = Result.success("folder_id")
            override suspend fun invalidateAndRecreateBackupFolder(accessToken: String, staleFolderId: String?) = Result.success("folder_id")
            override suspend fun findFileByName(accessToken: String, folderId: String, filename: String): Result<DriveFileMetadata?> = Result.success(null)
            override suspend fun uploadFileMultipart(accessToken: String, folderId: String, localFileReference: String, filename: String, mimeType: String, fileSize: Long, onProgress: suspend (Long, Long) -> Unit) =
                Result.success(DriveUploadResult("df-ok", filename, fileSize))
            override suspend fun uploadFileResumable(accessToken: String, folderId: String, localFileReference: String, filename: String, mimeType: String, fileSize: Long, existingSessionUri: String?, onSessionInitiated: suspend (String) -> Unit, onProgress: suspend (Long, Long) -> Unit) =
                Result.success(DriveUploadResult("df-ok", filename, fileSize))
        }
        val processor = UploadProcessor(
            context, db.uploadDao(), db.recordingDao(), fakeDriveRepo, authManager, settingsRepo, notifHelper, recordingLogger
        ).apply {
            ioDispatcher = dispatcher
            slowUploadIndicatorDelayMs = 0L
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        var samplePending = true
        val checker = StabilityChecker(
            context, db.recordingDao(), db.uploadDao(), settingsRepo, notifHelper, authManager, fakeDriveRepo, processor, recordingLogger
        ).apply {
            ioDispatcher = dispatcher
            delayProvider = { _ -> }
            currentTimeMillisProvider = { nowMillis }
            fileProbeOverride = { _, _ ->
                StabilityChecker.FileSample(exists = true, sizeBytes = 20_000L, lastModifiedMillis = nowMillis, isPending = samplePending)
            }
            canOpenReadableOverride = { true }
            durationExtractorOverride = { 8_000L }
            checksumOverride = { "chk-60" }
            onStabilityCheckEnqueued = { _, _ -> }
            onUploadWorkScheduled = {}
        }

        val rPending = db.recordingDao().insert(
            RecordingEntity(
                recordingId = 60L,
                originalFilename = "Call_60.m4a",
                localFileReference = "content://audio/60",
                fileSize = 20_000L,
                fileFormat = "m4a",
                detectedTimestamp = nowMillis,
                fileStatus = FileStatus.STABILIZING,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "k60"
            )
        )
        checker.stabilizeFastPathOrFallback(rPending, isPending = true, sourceType = SourceType.MEDIASTORE)
        // Stuck beyond max attempts after pending clears while unreadable -> STABILITY_GAVE_UP
        samplePending = false
        checker.canOpenReadableOverride = { false }
        checker.verifyAndAdvance(rPending, attempt = StabilityChecker.MAX_STABILITY_ATTEMPTS + 1)

        // Successful upload -> UPLOAD_COMPLETED
        checker.canOpenReadableOverride = { true }
        val rOk = db.recordingDao().insert(
            RecordingEntity(
                recordingId = 61L,
                originalFilename = "Call_61.m4a",
                localFileReference = "content://audio/61",
                fileSize = 20_000L,
                fileFormat = "m4a",
                detectedTimestamp = nowMillis,
                fileStatus = FileStatus.STABILIZING,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "k61"
            )
        )
        checker.stabilizeFastPathOrFallback(rOk, isPending = false, sourceType = SourceType.MEDIASTORE)

        // Stopped UploadWorker -> WORKER_STOPPED
        val worker = TestListenableWorkerBuilder<com.callvault.app.worker.UploadWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker = com.callvault.app.worker.UploadWorker(
                    appContext = appContext,
                    params = workerParameters,
                    uploadDao = db.uploadDao(),
                    settingsRepository = settingsRepo,
                    notificationHelper = notifHelper,
                    uploadProcessor = processor,
                    backgroundActivityRepository = object : BackgroundActivityRepository {
                        override fun observeLast7Days() = flowOf(BackgroundActivitySummary())
                        override suspend fun recordWorkerRun(type: WorkerRunType) {}
                    },
                    retryScheduler = RetryScheduler(context, db.uploadDao(), settingsRepo, recordingLogger),
                    pipelineEventLogger = recordingLogger
                )
            })
            .build()
        worker.stop(androidx.work.WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY)
        worker.doWork()

        assertThat(recordedEvents.map { it.reasonCode }).containsAtLeast(
            "FILE_STILL_GROWING",
            "STABILITY_GAVE_UP",
            "UPLOAD_COMPLETED",
            "WORKER_STOPPED"
        )
    }

    private open class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val flow = MutableStateFlow(initial)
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
        override suspend fun setLastContentTriggerTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {}
        override suspend fun setRetryEnabled(enabled: Boolean) {}
        override suspend fun setRetryScheduleMinutes(minutes: List<Int>) {}
    }

    private class FakeAuthManager : GoogleAuthManager {
        var nextToken: SilentTokenResult = SilentTokenResult.Token("tok")
        private val state = MutableStateFlow(AuthState.CONNECTED)
        override val authState: StateFlow<AuthState> = state.asStateFlow()
        override val diagnostics = MutableStateFlow(AuthDiagnostics())
        override suspend fun signInWithGoogle(activity: Activity) = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String) = AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context) = nextToken
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { this.state.value = state }
        override suspend fun disconnect(context: Context) {}
    }
}
