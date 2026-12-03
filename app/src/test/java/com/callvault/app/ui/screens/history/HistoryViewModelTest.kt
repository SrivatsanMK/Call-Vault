package com.callvault.app.ui.screens.history

import android.app.Activity
import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.CallVaultDatabase
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.repository.PipelineDiagnosticsRepository
import com.callvault.app.data.repository.UploadRepositoryImpl
import com.callvault.app.data.repository.toHistoryItemModel
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.auth.AuthDiagnostics
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.usecase.DriveUploadManager
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HistoryViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private lateinit var tempCacheDir: File
    private lateinit var testContext: Context
    private lateinit var db: CallVaultDatabase
    private lateinit var fakeSettingsRepo: FakeSettingsRepo
    private lateinit var fakeAuthManager: FakeAuthManager
    private lateinit var diagnosticsRepo: PipelineDiagnosticsRepository
    private lateinit var uploadRepo: UploadRepositoryImpl
    private lateinit var retryScheduler: RetryScheduler
    private lateinit var viewModel: HistoryViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        tempCacheDir = Files.createTempDirectory("history_vm_test_cache").toFile()
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        testContext = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
            override fun getCacheDir(): File = tempCacheDir
            override fun getSystemService(name: String): Any? =
                if (name == Context.CONNECTIVITY_SERVICE) null else super.getSystemService(name)
            override fun getContentResolver(): ContentResolver = object : ContentResolver(null) {}
        }

        db = Room.inMemoryDatabaseBuilder(testContext, CallVaultDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        fakeSettingsRepo = FakeSettingsRepo(
            AppSettings(
                googleAccountEmail = "user@example.com",
                selectedFolderUri = "content://tree/calls",
                backupEnabled = true,
                maskFilenames = false
            )
        )
        fakeAuthManager = FakeAuthManager()
        val fakeDriveRepo = FakeDriveRepo()
        val notifHelper = object : NotificationHelper(testContext, fakeSettingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
            override fun showUploadStarted() {}
            override fun cancelUploadStarted() {}
        }
        val deviceProfileManager = DeviceProfileManager(testContext)
        val folderAccessManager = FolderAccessManager(
            MediaStoreRecordingSource(testContext, deviceProfileManager),
            SafRecordingSource(testContext),
            fakeSettingsRepo,
            notifHelper
        )
        diagnosticsRepo = PipelineDiagnosticsRepository(
            context = testContext,
            pipelineEventDao = db.pipelineEventDao(),
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            folderAccessManager = folderAccessManager
        ).apply {
            mediaPermissionProvider = { true }
        }
        uploadRepo = UploadRepositoryImpl(
            recordingDao = db.recordingDao(),
            uploadDao = db.uploadDao(),
            settingsRepository = fakeSettingsRepo,
            pipelineEventLogger = diagnosticsRepo
        )
        val uploadProcessor = UploadProcessor(
            context = testContext,
            uploadDao = db.uploadDao(),
            recordingDao = db.recordingDao(),
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeAuthManager,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper
        )
        val driveUploadManager = DriveUploadManager(
            context = testContext,
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeAuthManager,
            uploadProcessor = uploadProcessor
        )
        val stabilityChecker = StabilityChecker(
            context = testContext,
            recordingDao = db.recordingDao(),
            uploadDao = db.uploadDao(),
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = fakeAuthManager,
            driveRepository = fakeDriveRepo,
            uploadProcessor = uploadProcessor,
            pipelineEventLogger = diagnosticsRepo
        )
        val recordingScanner = RecordingScanner(
            folderAccessManager = folderAccessManager,
            recordingDao = db.recordingDao(),
            settingsRepository = fakeSettingsRepo,
            stabilityChecker = stabilityChecker,
            pipelineEventLogger = diagnosticsRepo
        )
        retryScheduler = RetryScheduler(
            context = testContext,
            uploadDao = db.uploadDao(),
            settingsRepository = fakeSettingsRepo,
            pipelineEventLogger = diagnosticsRepo
        ).apply {
            onWakeupScheduledForTest = {}
        }

        WorkScheduler.onUploadWorkScheduledForTest = { _, _ -> }
        WorkScheduler.onReconciliationScheduledForTest = { _, _, _, _, _ -> }
        WorkScheduler.onExpeditedScanScheduledForTest = {}

        viewModel = HistoryViewModel(
            context = testContext,
            uploadRepository = uploadRepo,
            settingsRepository = fakeSettingsRepo,
            recordingScanner = recordingScanner,
            driveUploadManager = driveUploadManager,
            retryScheduler = retryScheduler,
            diagnosticsRepository = diagnosticsRepo
        )
    }

    @After
    fun tearDown() {
        retryScheduler.onWakeupScheduledForTest = null
        WorkScheduler.onUploadWorkScheduledForTest = null
        WorkScheduler.onReconciliationScheduledForTest = null
        WorkScheduler.onExpeditedScanScheduledForTest = null
        db.close()
        tempCacheDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun `selectedItem and selectedItemEvents stay live when Room updates`() = runTest {
        db.recordingDao().insertIgnore(
            RecordingEntity(
                recordingId = 101L,
                sourceKey = "rec_101",
                localFileReference = "content://audio/101",
                originalFilename = "Call_101.m4a",
                fileSize = 2048L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_000_000L,
                fileStatus = FileStatus.READY,
                checksum = "abc101",
                readyAt = 1_700_000_010_000L,
                sourceType = SourceType.MEDIASTORE
            )
        )
        db.uploadDao().insertIgnore(
            UploadEntity(
                uploadId = "up_101",
                recordingId = 101L,
                uploadStatus = UploadStatus.FAILED,
                retryCount = 1,
                errorMessage = "Temporary timeout"
            )
        )
        diagnosticsRepo.log(
            stage = PipelineStage.UPLOAD,
            result = PipelineResult.RETRY_SCHEDULED,
            reasonCode = PipelineReasonCode.UPLOAD_FAILED,
            recordingId = 101L
        )

        backgroundScope.launch(UnconfinedTestDispatcher()) { viewModel.selectedItem.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher()) { viewModel.selectedItemEvents.collect {} }

        val initial = db.pipelineEventDao().observeRecordingWithUploadById(101L).first()!!.toHistoryItemModel()
        viewModel.selectItem(initial)

        assertThat(viewModel.selectedItem.value?.uploadStatus).isEqualTo(UploadStatus.FAILED)
        val events = withContext(Dispatchers.Default) {
            withTimeout(3_000L) {
                viewModel.selectedItemEvents.first { it.isNotEmpty() }
            }
        }
        assertThat(events).isNotEmpty()

        // Mutate DB directly -> selectedItem in sheet must update live
        db.uploadDao().markCompleted("up_101", "drive_101", 1_700_000_050_000L)
        val updated = withContext(Dispatchers.Default) {
            withTimeout(3_000L) {
                viewModel.selectedItem.first { it?.uploadStatus == UploadStatus.COMPLETED }
            }
        }
        assertThat(updated?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(updated?.googleDriveFileId).isEqualTo("drive_101")
    }

    @Test
    fun `retryUpload and ignoreRecording guard COMPLETED and UPLOADING states`() = runTest {
        db.recordingDao().insertIgnore(
            RecordingEntity(
                recordingId = 201L,
                sourceKey = "rec_201",
                localFileReference = "content://audio/201",
                originalFilename = "Call_Completed.m4a",
                fileSize = 2048L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_000_000L,
                fileStatus = FileStatus.READY,
                checksum = "chk_201",
                sourceType = SourceType.MEDIASTORE
            )
        )
        db.uploadDao().insertIgnore(
            UploadEntity(
                uploadId = "up_201",
                recordingId = 201L,
                uploadStatus = UploadStatus.COMPLETED,
                googleDriveFileId = "drive_201",
                uploadCompletedAt = 1_700_000_050_000L
            )
        )
        db.recordingDao().insertIgnore(
            RecordingEntity(
                recordingId = 202L,
                sourceKey = "rec_202",
                localFileReference = "content://audio/202",
                originalFilename = "Call_Uploading.m4a",
                fileSize = 2048L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_005_000L,
                fileStatus = FileStatus.READY,
                checksum = "chk_202",
                sourceType = SourceType.MEDIASTORE
            )
        )
        db.uploadDao().insertIgnore(
            UploadEntity(
                uploadId = "up_202",
                recordingId = 202L,
                uploadStatus = UploadStatus.UPLOADING,
                uploadStartedAt = 1_700_000_010_000L
            )
        )

        backgroundScope.launch(UnconfinedTestDispatcher()) { viewModel.selectedItem.collect {} }

        val completedModel = db.pipelineEventDao().observeRecordingWithUploadById(201L).first()!!.toHistoryItemModel()
        viewModel.selectItem(completedModel)
        viewModel.retryUpload("up_201", 201L)
        assertThat(db.uploadDao().getUploadByIdSync("up_201")?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)

        val uploadingModel = db.pipelineEventDao().observeRecordingWithUploadById(202L).first()!!.toHistoryItemModel()
        viewModel.selectItem(uploadingModel)
        viewModel.ignoreRecording(202L, "up_202")
        assertThat(db.recordingDao().getRecordingByIdDirect(202L)?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(db.uploadDao().getUploadByIdSync("up_202")?.uploadStatus).isEqualTo(UploadStatus.UPLOADING)
    }

    @Test
    fun `paged history tie-breaks identical timestamps descending by id and flags duplicate skipped items`() = runTest {
        db.recordingDao().insertIgnore(
            RecordingEntity(
                recordingId = 10L,
                sourceKey = "rec_10",
                localFileReference = "content://audio/10",
                originalFilename = "Call_10.m4a",
                fileSize = 1024L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_000_000L,
                fileStatus = FileStatus.READY,
                checksum = "chk_10",
                readyAt = 1_700_000_001_000L,
                sourceType = SourceType.MEDIASTORE
            )
        )
        db.recordingDao().insertIgnore(
            RecordingEntity(
                recordingId = 20L,
                sourceKey = "rec_20",
                localFileReference = "content://audio/20",
                originalFilename = "Call_20.m4a",
                fileSize = 1024L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_000_000L,
                fileStatus = FileStatus.READY,
                checksum = "chk_20",
                readyAt = 1_700_000_001_000L,
                sourceType = SourceType.MEDIASTORE
            )
        )
        db.recordingDao().insertIgnore(
            RecordingEntity(
                recordingId = 30L,
                sourceKey = "rec_30",
                localFileReference = "content://audio/30",
                originalFilename = "Call_Dup.m4a",
                fileSize = 1024L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_000_000L,
                fileStatus = FileStatus.IGNORED,
                checksum = "dup_sha256",
                readyAt = null,
                sourceType = SourceType.MEDIASTORE
            )
        )

        val activeResult = db.uploadDao()
            .getPagedHistoryWithFilters(status = null, startDate = null, endDate = null)
            .load(PagingSource.LoadParams.Refresh(key = null, loadSize = 20, placeholdersEnabled = false))
            as PagingSource.LoadResult.Page
        assertThat(activeResult.data.map { it.recording.recordingId }).containsExactly(20L, 10L).inOrder()

        val skippedResult = db.uploadDao()
            .getPagedSkippedHistory(startDate = null, endDate = null)
            .load(PagingSource.LoadParams.Refresh(key = null, loadSize = 20, placeholdersEnabled = false))
            as PagingSource.LoadResult.Page
        val skippedModel = skippedResult.data.single().toHistoryItemModel()
        assertThat(skippedModel.isDuplicateSkipped).isTrue()

        // Trying to queue duplicate skipped item leaves it IGNORED with no upload row
        uploadRepo.backUpSkippedRecording(30L)
        assertThat(db.recordingDao().getRecordingByIdDirect(30L)?.fileStatus).isEqualTo(FileStatus.IGNORED)
        assertThat(db.uploadDao().getUploadByRecordingId(30L)).isNull()
    }

    @Test
    fun `retryUpload emits paused message and diagnosticContext suppresses noisy scan telemetry`() = runTest {
        fakeSettingsRepo.setBackupEnabled(false)
        db.recordingDao().insertIgnore(
            RecordingEntity(
                recordingId = 301L,
                sourceKey = "rec_301",
                localFileReference = "content://audio/301",
                originalFilename = "Call_301.m4a",
                fileSize = 1024L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_000_000L,
                fileStatus = FileStatus.READY,
                checksum = "chk_301",
                sourceType = SourceType.MEDIASTORE
            )
        )
        db.uploadDao().insertIgnore(
            UploadEntity(
                uploadId = "up_301",
                recordingId = 301L,
                uploadStatus = UploadStatus.FAILED
            )
        )

        val contextEmissions = mutableListOf<HistoryDiagnosticContext>()
        val ctxJob = launch(UnconfinedTestDispatcher()) {
            viewModel.diagnosticContext.collect { contextEmissions.add(it) }
        }
        withContext(Dispatchers.Default) {
            withTimeout(3_000L) {
                viewModel.diagnosticContext.first {
                    it.settings.googleAccountEmail == "user@example.com" && !it.settings.backupEnabled
                }
            }
        }

        val countBeforeTelemetry = contextEmissions.size
        fakeSettingsRepo.setLastScanTimestamp(9_999_999L)
        fakeSettingsRepo.setLastContentTriggerTimestamp(9_999_999L)
        withContext(Dispatchers.Default) { kotlinx.coroutines.delay(50L) }
        assertThat(contextEmissions.size).isEqualTo(countBeforeTelemetry)

        val messageDeferred = async(UnconfinedTestDispatcher()) {
            withContext(Dispatchers.Default) {
                withTimeout(3_000L) {
                    viewModel.userMessage.first()
                }
            }
        }
        viewModel.retryUpload("up_301", 301L)
        assertThat(messageDeferred.await()).contains("Automatic backup")
        assertThat(db.uploadDao().getUploadByIdSync("up_301")?.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)

        ctxJob.cancel()
    }

    @Test
    fun `pagedHistory and pagedHistoryRows both collect cleanly without double-caching errors`() = runTest {
        db.recordingDao().insertIgnore(
            RecordingEntity(
                recordingId = 401L,
                sourceKey = "rec_401",
                localFileReference = "content://audio/401",
                originalFilename = "Call_401.m4a",
                fileSize = 1024L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_000_000L,
                fileStatus = FileStatus.READY,
                checksum = "chk_401",
                sourceType = SourceType.MEDIASTORE
            )
        )

        val rawJob = launch(UnconfinedTestDispatcher()) { viewModel.pagedHistory.collect {} }
        val rowsJob = launch(UnconfinedTestDispatcher()) { viewModel.pagedHistoryRows.collect {} }

        val firstRaw = withContext(Dispatchers.Default) {
            withTimeout(3_000L) { viewModel.pagedHistory.first() }
        }
        val firstRows = withContext(Dispatchers.Default) {
            withTimeout(3_000L) { viewModel.pagedHistoryRows.first() }
        }

        assertThat(firstRaw).isNotNull()
        assertThat(firstRows).isNotNull()

        rawJob.cancel()
        rowsJob.cancel()
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) { flow.value = flow.value.copy(googleAccountEmail = email) }
        override suspend fun setBackupEnabled(enabled: Boolean) { flow.value = flow.value.copy(backupEnabled = enabled) }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {
            flow.value = flow.value.copy(selectedFolderUri = uri, selectedFolderDisplayName = displayName)
        }
        override suspend fun setWifiOnly(wifiOnly: Boolean) { flow.value = flow.value.copy(wifiOnly = wifiOnly) }
        override suspend fun setNotificationsEnabled(enabled: Boolean) { flow.value = flow.value.copy(notificationsEnabled = enabled) }
        override suspend fun setThemeMode(theme: ThemePreference) { flow.value = flow.value.copy(themeMode = theme) }
        override suspend fun setOnboardingCompleted(completed: Boolean) { flow.value = flow.value.copy(onboardingCompleted = completed) }
        override suspend fun setDriveFolderId(folderId: String?) { flow.value = flow.value.copy(driveFolderId = folderId) }
        override suspend fun setMaskFilenames(mask: Boolean) { flow.value = flow.value.copy(maskFilenames = mask) }
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {
            flow.value = flow.value.copy(backupExistingRecordings = includeExisting)
        }
        override suspend fun setNotifyNewRecordings(notify: Boolean) { flow.value = flow.value.copy(notifyNewRecordings = notify) }
        override suspend fun setNotifyDetected(notify: Boolean) { flow.value = flow.value.copy(notifyDetected = notify) }
        override suspend fun setNotifyStarted(notify: Boolean) { flow.value = flow.value.copy(notifyStarted = notify) }
        override suspend fun setNotifyCompleted(notify: Boolean) { flow.value = flow.value.copy(notifyCompleted = notify) }
        override suspend fun setNotifyFailed(notify: Boolean) { flow.value = flow.value.copy(notifyFailed = notify) }
        override suspend fun setFlagSecureEnabled(enabled: Boolean) { flow.value = flow.value.copy(flagSecureEnabled = enabled) }
        override suspend fun setBiometricLockEnabled(enabled: Boolean) { flow.value = flow.value.copy(biometricLockEnabled = enabled) }
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {
            flow.value = flow.value.copy(isFirstRunSetupCompleted = completed)
        }
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {
            if (flow.value.backupFirstEnabledTimestamp == 0L) {
                flow.value = flow.value.copy(backupFirstEnabledTimestamp = timestamp)
            }
        }
        override suspend fun setLastScanTimestamp(timestamp: Long) { flow.value = flow.value.copy(lastScanTimestamp = timestamp) }
        override suspend fun setLastContentTriggerTimestamp(timestamp: Long) {
            flow.value = flow.value.copy(lastContentTriggerTimestamp = timestamp)
        }
        override suspend fun setGoogleWebClientId(id: String?) { flow.value = flow.value.copy(googleWebClientId = id) }
    }

    private class FakeAuthManager : GoogleAuthManager {
        private val state = MutableStateFlow(AuthState.CONNECTED)
        override val authState: StateFlow<AuthState> = state.asStateFlow()
        override val diagnostics: StateFlow<AuthDiagnostics> =
            MutableStateFlow(AuthDiagnostics(lastFailureCategory = null)).asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult =
            AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = SilentTokenResult.Token("tok")
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { this.state.value = state }
        override suspend fun disconnect(context: Context) { this.state.value = AuthState.DISCONNECTED }
    }

    private class FakeDriveRepo : DriveRepository {
        override suspend fun ensureBackupFolder(accessToken: String): Result<String> = Result.success("folder-1")
        override suspend fun findFileByName(accessToken: String, folderId: String, filename: String): Result<DriveFileMetadata?> =
            Result.success(null)
        override suspend fun uploadFileMultipart(
            accessToken: String,
            folderId: String,
            localFileReference: String,
            filename: String,
            mimeType: String,
            fileSize: Long,
            onProgress: suspend (Long, Long) -> Unit
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("drive-1", filename, fileSize))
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
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("drive-1", filename, fileSize))
    }
}
