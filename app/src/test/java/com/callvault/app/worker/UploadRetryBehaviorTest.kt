package com.callvault.app.worker

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.callvault.app.data.drive.ContentStreamProvider
import com.callvault.app.data.drive.DriveRepositoryImpl
import com.callvault.app.data.local.CallVaultDatabase
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.repository.UploadRepositoryImpl
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UploadRetryBehaviorTest {

    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var db: CallVaultDatabase
    private lateinit var mockWebServer: MockWebServer
    private lateinit var settingsRepository: FakeSettingsRepo
    private lateinit var authManager: FakeAuthManager
    private lateinit var notificationHelper: RecordingNotificationHelper
    private lateinit var uploadProcessor: UploadProcessor
    private lateinit var retryScheduler: RetryScheduler
    private lateinit var streamBytesByRef: MutableMap<String, ByteArray?>
    private lateinit var unreadableRefs: MutableSet<String>
    private var fakeNowMillis: Long = 1_700_000_000_000L

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .build()
        )
        dbFile = File(context.cacheDir, "retry_behavior_test.db").apply {
            if (exists()) delete()
        }
        db = openDatabase()
        mockWebServer = MockWebServer()
        mockWebServer.start()

        settingsRepository = FakeSettingsRepo(
            AppSettings(
                googleAccountEmail = "backup@example.com",
                backupEnabled = true,
                selectedFolderUri = "content://folder/calls",
                driveFolderId = "drive_folder_1",
                wifiOnly = false,
                retryEnabled = true,
                retryScheduleMinutes = RetryScheduleConfig.DEFAULT_SCHEDULE_MINUTES
            )
        )
        authManager = FakeAuthManager()
        notificationHelper = RecordingNotificationHelper(context, settingsRepository)
        streamBytesByRef = mutableMapOf()
        unreadableRefs = mutableSetOf()

        val streamProvider = ContentStreamProvider { ref ->
            if (ref in unreadableRefs) {
                throw FileNotFoundException("Deleted file: $ref")
            }
            streamBytesByRef[ref]?.let { ByteArrayInputStream(it) }
        }
        val driveRepo = DriveRepositoryImpl(
            okHttpClient = okHttpClient,
            settingsRepository = settingsRepository,
            streamProvider = streamProvider,
            baseUrl = mockWebServer.url("/").toString().trimEnd('/')
        )

        uploadProcessor = UploadProcessor(
            context = context,
            uploadDao = db.uploadDao(),
            recordingDao = db.recordingDao(),
            driveRepository = driveRepo,
            googleAuthManager = authManager,
            settingsRepository = settingsRepository,
            notificationHelper = notificationHelper
        ).apply {
            slowUploadIndicatorDelayMs = 0L
            currentTimeMillisProvider = { fakeNowMillis }
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }

        retryScheduler = RetryScheduler(
            context = context,
            uploadDao = db.uploadDao(),
            settingsRepository = settingsRepository
        ).apply {
            currentTimeMillisProvider = { fakeNowMillis }
        }
    }

    @After
    fun tearDown() {
        WorkScheduler.onUploadWorkScheduledForTest = null
        db.close()
        dbFile.delete()
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
        mockWebServer.shutdown()
    }

    private fun openDatabase(): CallVaultDatabase {
        return Room.databaseBuilder(context, CallVaultDatabase::class.java, dbFile.absolutePath)
            .addMigrations(
                CallVaultDatabase.MIGRATION_1_2,
                CallVaultDatabase.MIGRATION_2_3,
                CallVaultDatabase.MIGRATION_3_4,
                CallVaultDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()
    }

    private fun createWorker(processor: UploadProcessor = uploadProcessor, scheduler: RetryScheduler = retryScheduler): UploadWorker {
        return TestListenableWorkerBuilder<UploadWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker {
                    return UploadWorker(
                        appContext = appContext,
                        params = workerParameters,
                        uploadDao = db.uploadDao(),
                        settingsRepository = settingsRepository,
                        notificationHelper = notificationHelper,
                        uploadProcessor = processor,
                        backgroundActivityRepository = object : BackgroundActivityRepository {
                            override fun observeLast7Days(): Flow<BackgroundActivitySummary> = flowOf(BackgroundActivitySummary())
                            override suspend fun recordWorkerRun(type: WorkerRunType) {}
                        },
                        retryScheduler = scheduler
                    )
                }
            })
            .build()
    }

    private suspend fun insertReadyRecording(
        id: Long,
        filename: String,
        detectedTs: Long = fakeNowMillis - 10_000L,
        status: UploadStatus = UploadStatus.WAITING,
        uploadId: String = "up_$id",
        retryCount: Int = 0,
        nextRetryAt: Long? = null,
        lastFailureAt: Long? = null,
        errorMessage: String? = null
    ): String {
        val ref = "content://audio/$id"
        val payload = ByteArray(1024) { (id and 0x7f).toByte() }
        streamBytesByRef[ref] = payload
        db.recordingDao().insert(
            RecordingEntity(
                recordingId = id,
                originalFilename = filename,
                localFileReference = ref,
                fileSize = payload.size.toLong(),
                fileFormat = "m4a",
                detectedTimestamp = detectedTs,
                fileStatus = FileStatus.READY,
                checksum = "chk_$id",
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "ms_$id"
            )
        )
        db.uploadDao().insert(
            UploadEntity(
                uploadId = uploadId,
                recordingId = id,
                uploadStatus = status,
                retryCount = retryCount,
                nextRetryAt = nextRetryAt,
                lastFailureAt = lastFailureAt,
                errorMessage = errorMessage
            )
        )
        return uploadId
    }

    @Test
    fun `failure schedules retry 1 at the right time and enqueues upload_retry_wakeup`() = runTest {
        val uploadId = insertReadyRecording(1L, "Private_Caller_1.m4a")
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path?.contains("/upload/drive/v3/files") == true) {
                    MockResponse().setResponseCode(503).setBody("Service Unavailable")
                } else {
                    MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                }
            }
        }

        val workerResult = createWorker().doWork()
        assertThat(workerResult).isEqualTo(ListenableWorker.Result.success())

        val upload = db.uploadDao().getUploadByIdSync(uploadId)!!
        assertThat(upload.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        assertThat(upload.retryCount).isEqualTo(1)
        assertThat(upload.lastFailureAt).isEqualTo(fakeNowMillis)
        assertThat(upload.nextRetryAt).isEqualTo(fakeNowMillis + 2L * 60_000L)
        assertThat(upload.errorMessage).isNotNull()
        assertThat(notificationHelper.failedMessages).isEmpty()

        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(RetryScheduler.WORK_NAME_RETRY_WAKEUP)
            .get()
        assertThat(workInfos).hasSize(1)
        assertThat(workInfos[0].state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(workInfos[0].initialDelayMillis).isEqualTo(2L * 60_000L)
        assertThat(workInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
    }

    @Test
    fun `3rd failed retry ends in FAILED with summary notification and no filename`() = runTest {
        val uploadId = insertReadyRecording(2L, "Secret_Boss_+15550001111.m4a")
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path?.contains("/upload/drive/v3/files") == true) {
                    MockResponse().setResponseCode(500).setBody("Internal Server Error")
                } else {
                    MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                }
            }
        }

        val expectedScheduleMinutes = listOf(2, 15, 60)
        // Initial failure + 2 failed retries (total 3 RETRY_PENDING transitions)
        for ((index, waitMin) in expectedScheduleMinutes.withIndex()) {
            val expectedAttemptAt = fakeNowMillis
            assertThat(createWorker().doWork()).isEqualTo(ListenableWorker.Result.success())

            val row = db.uploadDao().getUploadByIdSync(uploadId)!!
            assertThat(row.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
            assertThat(row.retryCount).isEqualTo(index + 1)
            assertThat(row.lastFailureAt).isEqualTo(expectedAttemptAt)
            assertThat(row.nextRetryAt).isEqualTo(expectedAttemptAt + waitMin * 60_000L)
            assertThat(notificationHelper.failedMessages).isEmpty()

            // Before nextRetryAt, worker sees no eligible upload and does not burn another slot
            fakeNowMillis += (waitMin * 60_000L) - 1_000L
            assertThat(createWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
            assertThat(db.uploadDao().getUploadByIdSync(uploadId)!!.retryCount).isEqualTo(index + 1)

            // Advance clock to exact nextRetryAt
            fakeNowMillis += 1_000L
        }

        // 3rd retry fails -> FAILED permanently with ONE summary notification (no filename)
        assertThat(createWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
        val finalRow = db.uploadDao().getUploadByIdSync(uploadId)!!
        assertThat(finalRow.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(finalRow.retryCount).isEqualTo(3)
        assertThat(finalRow.nextRetryAt).isNull()
        assertThat(finalRow.errorMessage).startsWith("Gave up after 3 retries:")
        assertThat(notificationHelper.failedMessages).hasSize(1)
        assertThat(notificationHelper.failedMessages[0]).doesNotContain("Secret_Boss")
        assertThat(notificationHelper.failedMessages[0]).doesNotContain("5550001111")
    }

    @Test
    fun `waiting for network or Wi-Fi only does not consume retry slots`() = runTest {
        val uploadId = insertReadyRecording(3L, "wait_network.m4a")

        // 1. Offline before attempt -> stays WAITING with 0 retries used, returns Result.retry()
        uploadProcessor.networkConnectedProvider = { false }
        val offlineRes = createWorker().doWork()
        assertThat(offlineRes).isEqualTo(ListenableWorker.Result.retry())
        var row = db.uploadDao().getUploadByIdSync(uploadId)!!
        assertThat(row.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(row.retryCount).isEqualTo(0)
        assertThat(row.nextRetryAt).isNull()

        // 2. Metered network with wifiOnly = true -> stays WAITING with 0 retries used
        uploadProcessor.networkConnectedProvider = { true }
        uploadProcessor.networkMeteredProvider = { true }
        settingsRepository.setWifiOnly(true)
        val meteredRes = createWorker().doWork()
        assertThat(meteredRes).isEqualTo(ListenableWorker.Result.retry())
        row = db.uploadDao().getUploadByIdSync(uploadId)!!
        assertThat(row.uploadStatus).isEqualTo(UploadStatus.WAITING)
        assertThat(row.retryCount).isEqualTo(0)
        assertThat(row.nextRetryAt).isNull()
    }

    @Test
    fun `one failing item does not block other recordings in queue`() = runTest {
        val failingUploadId = insertReadyRecording(4L, "failing_first.m4a", detectedTs = fakeNowMillis - 20_000L)
        val goodUploadId = insertReadyRecording(5L, "good_second.m4a", detectedTs = fakeNowMillis - 10_000L)

        var uploadPostCount = 0
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.contains("/upload/drive/v3/files") == true) {
                    uploadPostCount++
                    return if (uploadPostCount == 1) {
                        MockResponse().setResponseCode(500).setBody("Transient Error")
                    } else {
                        MockResponse().setResponseCode(200).setBody("""{"id":"drive_ok_5","name":"good_second.m4a","size":1024}""")
                    }
                }
                return MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
            }
        }

        val workerResult = createWorker().doWork()
        assertThat(workerResult).isEqualTo(ListenableWorker.Result.success())

        val firstRow = db.uploadDao().getUploadByIdSync(failingUploadId)!!
        val secondRow = db.uploadDao().getUploadByIdSync(goodUploadId)!!
        assertThat(firstRow.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        assertThat(firstRow.retryCount).isEqualTo(1)
        assertThat(firstRow.nextRetryAt).isEqualTo(fakeNowMillis + 2L * 60_000L)
        assertThat(secondRow.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(secondRow.googleDriveFileId).isEqualTo("drive_ok_5")
    }

    @Test
    fun `settings change recalculates nextRetryAt, exhausts shrunk schedules, and handles retryEnabled off`() = runTest {
        val tFail1 = 1_700_000_000_000L
        val tFail2 = 1_700_000_005_000L
        val id1 = insertReadyRecording(
            id = 6L,
            filename = "retry1.m4a",
            status = UploadStatus.RETRY_PENDING,
            uploadId = "up_recalc_1",
            retryCount = 1,
            lastFailureAt = tFail1,
            nextRetryAt = tFail1 + 2L * 60_000L,
            errorMessage = "Server error"
        )
        val id2 = insertReadyRecording(
            id = 7L,
            filename = "retry3.m4a",
            status = UploadStatus.RETRY_PENDING,
            uploadId = "up_recalc_3",
            retryCount = 3,
            lastFailureAt = tFail2,
            nextRetryAt = tFail2 + 60L * 60_000L,
            errorMessage = "Server error"
        )

        fakeNowMillis = tFail2 + 1_000L
        // Update schedule to [1, 5] -> id1 (retry 1) recalculates to tFail1 + 1m; id2 (retry 3 > size 2) marks FAILED
        val newSchedule = listOf(1, 5)
        settingsRepository.setRetryScheduleMinutes(newSchedule)
        retryScheduler.recalculateForRetrySettingsChange(newRetryEnabled = true, newScheduleMinutes = newSchedule)

        val row1 = db.uploadDao().getUploadByIdSync(id1)!!
        val row2 = db.uploadDao().getUploadByIdSync(id2)!!
        assertThat(row1.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        assertThat(row1.nextRetryAt).isEqualTo(tFail1 + 60_000L)
        assertThat(row2.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(row2.errorMessage).startsWith("Gave up after 3 retries:")

        // Switch retryEnabled = false: row1 stays RETRY_PENDING until its current attempt runs, then fails finally
        settingsRepository.setRetryEnabled(false)
        retryScheduler.recalculateForRetrySettingsChange(newRetryEnabled = false, newScheduleMinutes = newSchedule)
        assertThat(db.uploadDao().getUploadByIdSync(id1)!!.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)

        fakeNowMillis = tFail1 + 60_000L
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path?.contains("/upload/drive/v3/files") == true) {
                    MockResponse().setResponseCode(503).setBody("Still failing")
                } else {
                    MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                }
            }
        }
        createWorker().doWork()
        val finalRow1 = db.uploadDao().getUploadByIdSync(id1)!!
        assertThat(finalRow1.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(finalRow1.errorMessage).doesNotContain("Gave up after")
    }

    @Test
    fun `reboot persistence of nextRetryAt re-schedules future delay and runs past-due immediately`() = runTest {
        val failureTime = 1_700_000_000_000L
        val scheduledRetryAt = failureTime + 1_440L * 60_000L // 1 day long delay
        insertReadyRecording(
            id = 8L,
            filename = "reboot_persisted.m4a",
            status = UploadStatus.RETRY_PENDING,
            uploadId = "up_reboot",
            retryCount = 5,
            lastFailureAt = failureTime,
            nextRetryAt = scheduledRetryAt,
            errorMessage = "Network error"
        )
        db.close()

        // Reopen fresh DB + fresh RetryScheduler after simulated reboot (1 hour after failure -> 23 hours left)
        db = openDatabase()
        val postBootNow = failureTime + 60L * 60_000L
        val schedulerAfterBoot = RetryScheduler(
            context = context,
            uploadDao = db.uploadDao(),
            settingsRepository = settingsRepository
        ).apply {
            currentTimeMillisProvider = { postBootNow }
        }

        val futureSchedule = schedulerAfterBoot.scheduleNextWakeup()
        assertThat(futureSchedule?.initialDelayMillis).isEqualTo(23L * 60L * 60_000L)

        // When clock advances past nextRetryAt (e.g. device wakes after offline window), delay clamps to 0 (immediate)
        schedulerAfterBoot.currentTimeMillisProvider = { scheduledRetryAt + 5_000L }
        val pastDueSchedule = schedulerAfterBoot.scheduleNextWakeup()
        assertThat(pastDueSchedule?.initialDelayMillis).isEqualTo(0L)
    }

    @Test
    fun `permanent errors fail immediately without consuming retries`() = runTest {
        val badRequestUploadId = insertReadyRecording(9L, "bad_request.m4a", detectedTs = fakeNowMillis - 20_000L)
        val unreadableUploadId = insertReadyRecording(10L, "deleted.m4a", detectedTs = fakeNowMillis - 10_000L)
        unreadableRefs.add("content://audio/10")

        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path?.contains("/upload/drive/v3/files") == true) {
                    MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Invalid metadata"}}""")
                } else {
                    MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                }
            }
        }

        val res = createWorker().doWork()
        assertThat(res).isEqualTo(ListenableWorker.Result.success())

        val badReqRow = db.uploadDao().getUploadByIdSync(badRequestUploadId)!!
        assertThat(badReqRow.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(badReqRow.retryCount).isEqualTo(0)
        assertThat(badReqRow.nextRetryAt).isNull()
        assertThat(badReqRow.errorMessage).contains("400")

        val unreadableRow = db.uploadDao().getUploadByIdSync(unreadableUploadId)!!
        assertThat(unreadableRow.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(unreadableRow.retryCount).isEqualTo(0)
        assertThat(unreadableRow.nextRetryAt).isNull()
        assertThat(unreadableRow.errorMessage).contains("deleted or is unreadable")

        assertThat(notificationHelper.failedMessages).hasSize(2)
    }

    @Test
    fun `manual retryUpload and retryAllFailed reset counters and succeed on immediate run`() = runTest {
        val up1 = insertReadyRecording(
            id = 11L,
            filename = "manual_single.m4a",
            status = UploadStatus.FAILED,
            uploadId = "up_manual_1",
            retryCount = 6,
            lastFailureAt = fakeNowMillis - 10_000L,
            errorMessage = "Gave up after 6 retries: Server error"
        )
        val up2 = insertReadyRecording(
            id = 12L,
            filename = "manual_bulk.m4a",
            status = UploadStatus.FAILED,
            uploadId = "up_manual_2",
            retryCount = 6,
            lastFailureAt = fakeNowMillis - 5_000L,
            errorMessage = "Gave up after 6 retries: Server error"
        )

        val repo = UploadRepositoryImpl(db.recordingDao(), db.uploadDao(), settingsRepository)
        repo.retryUpload(up1)
        val singleAfter = db.uploadDao().getUploadByIdSync(up1)!!
        assertThat(singleAfter.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        assertThat(singleAfter.retryCount).isEqualTo(0)
        assertThat(singleAfter.nextRetryAt).isNull()
        assertThat(singleAfter.errorMessage).isNull()

        val bulkCount = repo.retryAllFailedUploads()
        assertThat(bulkCount).isEqualTo(1)
        val bulkAfter = db.uploadDao().getUploadByIdSync(up2)!!
        assertThat(bulkAfter.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        assertThat(bulkAfter.retryCount).isEqualTo(0)
        assertThat(bulkAfter.nextRetryAt).isNull()
        assertThat(bulkAfter.errorMessage).isNull()

        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path?.contains("/upload/drive/v3/files") == true) {
                    MockResponse().setResponseCode(200).setBody("""{"id":"drive_manual_ok","name":"ok.m4a","size":1024}""")
                } else {
                    MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                }
            }
        }

        WorkScheduler.scheduleUploadWork(context, settingsRepository, isExpedited = true)
        val uploadWorkInfo = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD)
            .get()
        assertThat(uploadWorkInfo).isNotEmpty()

        val workerRes = createWorker().doWork()
        assertThat(workerRes).isEqualTo(ListenableWorker.Result.success())
        assertThat(db.uploadDao().getUploadByIdSync(up1)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(db.uploadDao().getUploadByIdSync(up2)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
    }

    @Test
    fun `permanently failing oldest item does not stop three newer recordings from uploading`() = runTest {
        val u1 = insertReadyRecording(201L, "oldest_permanent_fail.m4a", detectedTs = fakeNowMillis - 40_000L)
        val u2 = insertReadyRecording(202L, "newer_ok_1.m4a", detectedTs = fakeNowMillis - 30_000L)
        val u3 = insertReadyRecording(203L, "newer_ok_2.m4a", detectedTs = fakeNowMillis - 20_000L)
        val u4 = insertReadyRecording(204L, "newer_ok_3.m4a", detectedTs = fakeNowMillis - 10_000L)

        val uploadedNames = Collections.synchronizedList(mutableListOf<String>())
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.contains("/upload/drive/v3/files") == true) {
                    val body = request.body.readUtf8()
                    return if (body.contains("oldest_permanent_fail.m4a")) {
                        MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Invalid payload"}}""")
                    } else {
                        val name = listOf("newer_ok_1.m4a", "newer_ok_2.m4a", "newer_ok_3.m4a")
                            .firstOrNull { body.contains(it) } ?: "unknown.m4a"
                        uploadedNames.add(name)
                        MockResponse().setResponseCode(200)
                            .setBody("""{"id":"drive_$name","name":"$name","size":1024}""")
                    }
                }
                return MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
            }
        }

        val result = createWorker().doWork()
        assertThat(result).isEqualTo(ListenableWorker.Result.success())

        val failedRow = db.uploadDao().getUploadByIdSync(u1)!!
        assertThat(failedRow.uploadStatus).isEqualTo(UploadStatus.FAILED)
        assertThat(failedRow.retryCount).isEqualTo(0)

        assertThat(db.uploadDao().getUploadByIdSync(u2)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(db.uploadDao().getUploadByIdSync(u3)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(db.uploadDao().getUploadByIdSync(u4)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(uploadedNames).containsExactly("newer_ok_1.m4a", "newer_ok_2.m4a", "newer_ok_3.m4a").inOrder()
    }

    @Test
    fun `pending delayed retry does not delay newly detected recording and main work runs with zero delay`() = runTest {
        val oldUploadId = insertReadyRecording(301L, "delayed_retry_old.m4a", detectedTs = fakeNowMillis - 50_000L)
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.contains("/upload/drive/v3/files") == true) {
                    val body = request.body.readUtf8()
                    return if (body.contains("delayed_retry_old.m4a")) {
                        MockResponse().setResponseCode(503).setBody("Transient outage")
                    } else {
                        MockResponse().setResponseCode(200)
                            .setBody("""{"id":"drive_new_ok","name":"fresh_new_call.m4a","size":1024}""")
                    }
                }
                return MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
            }
        }

        // Old recording fails transiently -> RETRY_PENDING (+2m), main worker finishes clean
        assertThat(createWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
        val delayedRow = db.uploadDao().getUploadByIdSync(oldUploadId)!!
        assertThat(delayedRow.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        assertThat(delayedRow.nextRetryAt).isEqualTo(fakeNowMillis + 2L * 60_000L)

        // New recording becomes READY 10s later (long before nextRetryAt)
        fakeNowMillis += 10_000L
        val newUploadId = insertReadyRecording(302L, "fresh_new_call.m4a", detectedTs = fakeNowMillis)
        WorkScheduler.scheduleUploadWork(context, settingsRepository, isExpedited = true)

        val mainWork = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD)
            .get()
        assertThat(mainWork).isNotEmpty()
        assertThat(mainWork[0].initialDelayMillis).isEqualTo(0L)

        // Drain picks new recording immediately while delayed retry remains untouched
        assertThat(createWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(db.uploadDao().getUploadByIdSync(newUploadId)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        val stillDelayed = db.uploadDao().getUploadByIdSync(oldUploadId)!!
        assertThat(stillDelayed.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        assertThat(stillDelayed.retryCount).isEqualTo(1)

        // Even once delayed retry becomes due, another brand-new (retryCount=0) recording runs before retried items;
        // among retried items, earliest nextRetryAt wins over older detectedTimestamp.
        fakeNowMillis += 20L * 60_000L
        val newerDueRetryId = insertReadyRecording(
            id = 303L,
            filename = "sooner_retry.m4a",
            detectedTs = fakeNowMillis - 5_000L,
            status = UploadStatus.RETRY_PENDING,
            retryCount = 1,
            nextRetryAt = delayedRow.nextRetryAt!! - 30_000L
        )
        val neverTriedFreshId = insertReadyRecording(304L, "never_tried_fresh.m4a", detectedTs = fakeNowMillis)

        assertThat(db.uploadDao().getNextPendingUpload(fakeNowMillis)?.uploadId).isEqualTo(neverTriedFreshId)
        assertThat(db.uploadDao().getNextPendingUploadExcluding(fakeNowMillis, listOf(neverTriedFreshId))?.uploadId)
            .isEqualTo(newerDueRetryId)
        assertThat(
            db.uploadDao().getNextPendingUploadExcluding(fakeNowMillis, listOf(neverTriedFreshId, newerDueRetryId))?.uploadId
        ).isEqualTo(oldUploadId)
    }

    @Test
    fun `wake-up work schedules for earliest nextRetryAt, executes on time, and re-schedules next due retry`() = runTest {
        settingsRepository.setRetryScheduleMinutes(listOf(2, 10))
        val failStart = fakeNowMillis
        val firstFailId = insertReadyRecording(401L, "wakeup_first.m4a", detectedTs = failStart - 20_000L)
        val secondFailId = insertReadyRecording(
            id = 402L,
            filename = "wakeup_later.m4a",
            detectedTs = failStart - 10_000L,
            status = UploadStatus.RETRY_PENDING,
            retryCount = 1,
            lastFailureAt = failStart,
            nextRetryAt = failStart + 10L * 60_000L
        )

        var recoverFirst = false
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.contains("/upload/drive/v3/files") == true) {
                    val body = request.body.readUtf8()
                    return if (body.contains("wakeup_first.m4a") && !recoverFirst) {
                        MockResponse().setResponseCode(503).setBody("Down")
                    } else {
                        val name = if (body.contains("wakeup_first.m4a")) "wakeup_first.m4a" else "wakeup_later.m4a"
                        MockResponse().setResponseCode(200).setBody("""{"id":"drv_$name","name":"$name","size":1024}""")
                    }
                }
                return MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
            }
        }

        // First worker run fails wakeup_first (+2m), while wakeup_later is already at +10m -> wakeup pinned at 2m
        assertThat(createWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
        val wm = WorkManager.getInstance(context)
        val wakeupInitial = wm.getWorkInfosForUniqueWork(RetryScheduler.WORK_NAME_RETRY_WAKEUP).get()
        assertThat(wakeupInitial).hasSize(1)
        assertThat(wakeupInitial[0].state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(wakeupInitial[0].initialDelayMillis).isEqualTo(2L * 60_000L)

        // 1 second before wake-up: nothing eligible yet, retryCount remains 1
        fakeNowMillis = failStart + 2L * 60_000L - 1_000L
        recoverFirst = true
        assertThat(createWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(db.uploadDao().getUploadByIdSync(firstFailId)?.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        assertThat(db.uploadDao().getUploadByIdSync(firstFailId)?.retryCount).isEqualTo(1)

        // Exactly at +2m: wake-up runs firstFailId to COMPLETED and re-schedules wakeup for remaining +8m
        fakeNowMillis = failStart + 2L * 60_000L
        assertThat(createWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(db.uploadDao().getUploadByIdSync(firstFailId)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(db.uploadDao().getUploadByIdSync(secondFailId)?.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
        val wakeupNext = wm.getWorkInfosForUniqueWork(RetryScheduler.WORK_NAME_RETRY_WAKEUP).get()
        assertThat(wakeupNext).hasSize(1)
        assertThat(wakeupNext[0].state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(wakeupNext[0].initialDelayMillis).isEqualTo(8L * 60_000L)

        // Exactly at +10m: final wake-up completes secondFailId and cancels wakeup work
        fakeNowMillis = failStart + 10L * 60_000L
        assertThat(createWorker().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(db.uploadDao().getUploadByIdSync(secondFailId)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        val wakeupDone = wm.getWorkInfosForUniqueWork(RetryScheduler.WORK_NAME_RETRY_WAKEUP).get()
        assertThat(wakeupDone[0].state).isEqualTo(WorkInfo.State.CANCELLED)
    }

    @Test
    fun `no item is processed twice concurrently and worker skips active upload to drain next item`() = runTest {
        val u1 = insertReadyRecording(501L, "concurrent_one.m4a", detectedTs = fakeNowMillis - 20_000L)
        val u2 = insertReadyRecording(502L, "concurrent_two.m4a", detectedTs = fakeNowMillis - 10_000L)

        val u1PostCount = AtomicInteger(0)
        val u2PostCount = AtomicInteger(0)
        val u1InFlightLatch = CountDownLatch(1)
        val releaseU1Latch = CountDownLatch(1)

        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.contains("/upload/drive/v3/files") == true) {
                    val body = request.body.readUtf8()
                    return if (body.contains("concurrent_one.m4a")) {
                        u1PostCount.incrementAndGet()
                        u1InFlightLatch.countDown()
                        releaseU1Latch.await(5, TimeUnit.SECONDS)
                        MockResponse().setResponseCode(200)
                            .setBody("""{"id":"drv_1","name":"concurrent_one.m4a","size":1024}""")
                    } else {
                        u2PostCount.incrementAndGet()
                        MockResponse().setResponseCode(200)
                            .setBody("""{"id":"drv_2","name":"concurrent_two.m4a","size":1024}""")
                    }
                }
                return MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
            }
        }

        // Start u1 upload in-flight (even before 3s UPLOADING status flip; keep slow indicator disabled would flip immediately so use real 3s delay or pre-3s)
        uploadProcessor.slowUploadIndicatorDelayMs = 3_000L
        val firstCall = async(kotlinx.coroutines.Dispatchers.IO) {
            uploadProcessor.processUpload(u1)
        }
        assertThat(u1InFlightLatch.await(5, TimeUnit.SECONDS)).isTrue()

        // Duplicate call for u1 must immediately defer without hitting network a second time
        val duplicateOutcome = uploadProcessor.processUpload(u1)
        assertThat(duplicateOutcome).isInstanceOf(UploadProcessor.UploadItemResult.DeferredToQueue::class.java)
        val deferred = duplicateOutcome as UploadProcessor.UploadItemResult.DeferredToQueue
        assertThat(deferred.isAlreadyInProgress).isTrue()
        assertThat(deferred.shouldRetryWorker).isFalse()

        // Concurrently running UploadWorker must skip active u1 and immediately upload u2 without blocking
        val workerRes = createWorker().doWork()
        assertThat(workerRes).isEqualTo(ListenableWorker.Result.success())
        assertThat(db.uploadDao().getUploadByIdSync(u2)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)

        releaseU1Latch.countDown()
        val firstOutcome = firstCall.await()
        assertThat(firstOutcome).isInstanceOf(UploadProcessor.UploadItemResult.Completed::class.java)
        assertThat(db.uploadDao().getUploadByIdSync(u1)?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(u1PostCount.get()).isEqualTo(1)
        assertThat(u2PostCount.get()).isEqualTo(1)
    }

    @Test
    fun `manual retryAllFailed uploads valid item while rejecting corrupt null-checksum local file permanently`() = runTest {
        val corruptUri = android.net.Uri.fromFile(
            File(context.cacheDir, "corrupt_zero_dur.m4a").apply {
                writeBytes(ByteArray(2048) { 0x1A })
            }
        ).toString()

        try {
            db.recordingDao().insert(
                RecordingEntity(
                    recordingId = 601L,
                    originalFilename = "corrupt_zero_dur.m4a",
                    localFileReference = corruptUri,
                    fileSize = 2048L,
                    fileFormat = "m4a",
                    detectedTimestamp = fakeNowMillis - 20_000L,
                    fileStatus = FileStatus.READY,
                    checksum = null,
                    sourceType = SourceType.MEDIASTORE,
                    sourceKey = "ms_601"
                )
            )
            db.uploadDao().insert(
                UploadEntity(
                    uploadId = "up_corrupt_601",
                    recordingId = 601L,
                    uploadStatus = UploadStatus.FAILED,
                    lastFailureAt = fakeNowMillis - 10_000L,
                    errorMessage = "File too small / invalid audio"
                )
            )
            val validUploadId = insertReadyRecording(
                id = 602L,
                filename = "valid_retry.m4a",
                detectedTs = fakeNowMillis - 5_000L,
                status = UploadStatus.FAILED,
                uploadId = "up_valid_602",
                retryCount = 6,
                lastFailureAt = fakeNowMillis - 5_000L,
                errorMessage = "Gave up after 6 retries: Timeout"
            )

            var uploadRequests = 0
            val uploadedFilenames = Collections.synchronizedList(mutableListOf<String>())
            mockWebServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path?.contains("/upload/drive/v3/files") == true) {
                        uploadRequests++
                        val body = request.body.readUtf8()
                        uploadedFilenames.add(body)
                        return MockResponse().setResponseCode(200)
                            .setBody("""{"id":"drv_valid_602","name":"valid_retry.m4a","size":1024}""")
                    }
                    return MockResponse().setResponseCode(200).setBody("""{"files":[]}""")
                }
            }

            val repo = UploadRepositoryImpl(db.recordingDao(), db.uploadDao(), settingsRepository)
            val retriedCount = repo.retryAllFailedUploads()
            assertThat(retriedCount).isEqualTo(2)

            val res = createWorker().doWork()
            assertThat(res).isEqualTo(ListenableWorker.Result.success())

            val corruptAfter = db.uploadDao().getUploadByIdSync("up_corrupt_601")!!
            assertThat(corruptAfter.uploadStatus).isEqualTo(UploadStatus.FAILED)
            assertThat(corruptAfter.errorMessage).isEqualTo("File too small / invalid audio")
            assertThat(corruptAfter.lastFailureAt).isEqualTo(fakeNowMillis)

            val validAfter = db.uploadDao().getUploadByIdSync(validUploadId)!!
            assertThat(validAfter.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
            assertThat(uploadRequests).isEqualTo(1)
            assertThat(uploadedFilenames.single()).contains("valid_retry.m4a")
            assertThat(notificationHelper.failedMessages).containsExactly("File too small / invalid audio")
        } finally {
            File(context.cacheDir, "corrupt_zero_dur.m4a").delete()
        }
    }

    @Test
    fun `scheduleNextWakeup arms 30s safety wakeup while due WAITING items remain and cancels once COMPLETED`() = runTest {
        val uploadId = insertReadyRecording(701L, "waiting_safety.m4a", status = UploadStatus.WAITING)

        retryScheduler.scheduleNextWakeup(allowWaitingWakeup = true)
        val wm = WorkManager.getInstance(context)
        val armed = wm.getWorkInfosForUniqueWork(RetryScheduler.WORK_NAME_RETRY_WAKEUP).get()
        assertThat(armed).hasSize(1)
        assertThat(armed[0].state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(armed[0].initialDelayMillis).isEqualTo(RetryScheduler.WAITING_SAFETY_WAKEUP_DELAY_MS)

        // When auth or quota is blocked, safety wakeup must not spin while paused
        retryScheduler.scheduleNextWakeup(allowWaitingWakeup = false)
        val paused = wm.getWorkInfosForUniqueWork(RetryScheduler.WORK_NAME_RETRY_WAKEUP).get()
        assertThat(paused[0].state).isEqualTo(WorkInfo.State.CANCELLED)

        // Once queued WAITING item completes, wakeup cancels cleanly
        db.uploadDao().markCompleted(uploadId, "drv_done_701", fakeNowMillis)
        retryScheduler.scheduleNextWakeup(allowWaitingWakeup = true)
        val done = wm.getWorkInfosForUniqueWork(RetryScheduler.WORK_NAME_RETRY_WAKEUP).get()
        assertThat(done[0].state).isEqualTo(WorkInfo.State.CANCELLED)
    }

    @Test
    fun `retryOrQueueRecording backfills missing WAITING upload row for orphan READY recording and ignores STABILIZING`() = runTest {
        val repo = UploadRepositoryImpl(db.recordingDao(), db.uploadDao(), settingsRepository)
        val readyRecId = 702L
        db.recordingDao().insert(
            RecordingEntity(
                recordingId = readyRecId,
                originalFilename = "ready_orphan.m4a",
                localFileReference = "content://audio/702",
                fileSize = 2048L,
                fileFormat = "m4a",
                detectedTimestamp = fakeNowMillis - 10_000L,
                fileStatus = FileStatus.READY,
                checksum = "chk_702",
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "ms_702"
            )
        )
        val stabilizingRecId = 703L
        db.recordingDao().insert(
            RecordingEntity(
                recordingId = stabilizingRecId,
                originalFilename = "still_stabilizing.m4a",
                localFileReference = "content://audio/703",
                fileSize = 2048L,
                fileFormat = "m4a",
                detectedTimestamp = fakeNowMillis - 10_000L,
                fileStatus = FileStatus.STABILIZING,
                checksum = null,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "ms_703"
            )
        )

        assertThat(repo.retryOrQueueRecording(readyRecId)).isTrue()
        val createdUpload = db.uploadDao().getUploadByRecordingId(readyRecId)
        assertThat(createdUpload).isNotNull()
        assertThat(createdUpload?.uploadStatus).isEqualTo(UploadStatus.WAITING)

        assertThat(repo.retryOrQueueRecording(stabilizingRecId)).isFalse()
        assertThat(db.uploadDao().getUploadByRecordingId(stabilizingRecId)).isNull()
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = state.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) { state.value = state.value.copy(backupEnabled = enabled) }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) { state.value = state.value.copy(wifiOnly = wifiOnly) }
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
        override suspend fun setRetryEnabled(enabled: Boolean) { state.value = state.value.copy(retryEnabled = enabled) }
        override suspend fun setRetryScheduleMinutes(minutes: List<Int>) { state.value = state.value.copy(retryScheduleMinutes = minutes) }
    }

    private class FakeAuthManager : GoogleAuthManager {
        private val _authState = MutableStateFlow(AuthState.CONNECTED)
        override val authState: StateFlow<AuthState> = _authState.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult = AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = SilentTokenResult.Token("tok_valid")
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _authState.value = state }
        override suspend fun disconnect(context: Context) { _authState.value = AuthState.DISCONNECTED }
    }

    private class RecordingNotificationHelper(
        context: Context,
        settingsRepository: SettingsRepository
    ) : NotificationHelper(context, settingsRepository) {
        val failedMessages = mutableListOf<String>()
        override fun createNotificationChannels() {}
        override fun showNewRecordingDetected(count: Int) {}
        override fun showUploadStarted() {}
        override fun cancelUploadStarted() {}
        override fun cancelUploadForeground() {}
        override fun showUploadCompleted(count: Int) {}
        override fun showUploadFailed(message: String) { failedMessages.add(message) }
        override fun showAuthRequired() {}
        override fun showDriveStorageFull() {}
    }
}
