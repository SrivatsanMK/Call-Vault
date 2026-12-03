package com.callvault.app.ui.screens.troubleshooting

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.BuildConfig
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.auth.AuthDiagnostics
import com.callvault.app.domain.auth.AuthFailureCategory
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProviderImpl
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.DailyWorkerRunCounts
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.usecase.DriveUploadManager
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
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

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TroubleshootingViewModelTest {

    private val testDispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher()

    private lateinit var dummyContext: Context
    private lateinit var tempCacheDir: File
    private lateinit var fakeSettingsRepo: FakeSettingsRepo
    private lateinit var fakeAuthManager: FakeGoogleAuthManager
    private lateinit var fakeDriveRepo: FakeDriveRepository
    private lateinit var driveUploadManager: DriveUploadManager
    private lateinit var folderAccessManager: FolderAccessManager
    private lateinit var deviceProfileManager: DeviceProfileManager
    private lateinit var mediaStoreSource: MediaStoreRecordingSource
    private lateinit var safSource: SafRecordingSource
    private lateinit var fakeBackgroundActivityRepo: FakeBackgroundActivityRepository

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(testDispatcher)
        tempCacheDir = Files.createTempDirectory("troubleshooting_vm_test_cache").toFile()
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        dummyContext = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
            override fun getApplicationInfo(): android.content.pm.ApplicationInfo =
                android.content.pm.ApplicationInfo().apply { uid = 1000 }
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                android.content.pm.PackageManager.PERMISSION_GRANTED
            override fun getSystemService(name: String): Any? = null
            override fun getCacheDir(): File = tempCacheDir
            override fun getContentResolver(): ContentResolver = object : ContentResolver(null) {}
        }
        fakeSettingsRepo = FakeSettingsRepo()
        fakeAuthManager = FakeGoogleAuthManager()
        fakeDriveRepo = FakeDriveRepository()
        val notifHelper = object : NotificationHelper(dummyContext, fakeSettingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
            override fun showUploadStarted() {}
            override fun cancelUploadStarted() {}
        }
        val uploadProcessor = UploadProcessor(
            context = dummyContext,
            uploadDao = FakeUploadDao(),
            recordingDao = FakeRecordingDao(),
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeAuthManager,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper
        )
        driveUploadManager = DriveUploadManager(
            context = dummyContext,
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeAuthManager,
            uploadProcessor = uploadProcessor
        )
        deviceProfileManager = DeviceProfileManager(dummyContext)
        mediaStoreSource = MediaStoreRecordingSource(dummyContext, deviceProfileManager)
        safSource = SafRecordingSource(dummyContext)
        folderAccessManager = FolderAccessManager(mediaStoreSource, safSource, fakeSettingsRepo, notifHelper)
        fakeBackgroundActivityRepo = FakeBackgroundActivityRepository()
    }

    @After
    fun tearDown() {
        tempCacheDir.deleteRecursively()
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    @Test
    fun `when SAF active fallback is true, troubleshooting screen states file-only recorder SAF mode`() = runTest {
        val viewModel = TroubleshootingViewModel(
            context = dummyContext,
            folderAccessManager = folderAccessManager,
            mediaStoreSource = mediaStoreSource,
            safSource = safSource,
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            deviceProfileManager = deviceProfileManager,
            driveUploadManager = driveUploadManager,
            googleClientConfigProvider = GoogleClientConfigProviderImpl(fakeSettingsRepo, buildDefaultClientId = ""),
            backgroundActivityRepository = fakeBackgroundActivityRepo
        )

        // Subscribe to StateFlow so WhileSubscribed executes
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        // Initially fallback is false
        val initialChecks = viewModel.uiState.value.checks
        assertThat(initialChecks.any { it.id == "saf_active_fallback_check" }).isFalse()

        // Simulate SAF active fallback enabled
        folderAccessManager.updateAccessState(AccessState.OK)
        // Access reflection or state update
        val field = FolderAccessManager::class.java.getDeclaredField("_isSafActiveFallback")
        field.isAccessible = true
        (field.get(folderAccessManager) as MutableStateFlow<Boolean>).value = true

        val checksWithFallback = viewModel.uiState.value.checks
        val fallbackItem = checksWithFallback.firstOrNull { it.id == "saf_active_fallback_check" }
        assertThat(fallbackItem).isNotNull()
        assertThat(fallbackItem?.title).isEqualTo("File-Only Call Recorder Mode")
        assertThat(fallbackItem?.value).isEqualTo("SAF Active")
        assertThat(fallbackItem?.status).isEqualTo(CheckStatus.GREEN)
        assertThat(fallbackItem?.description).contains("MediaStore returned zero files")
    }

    @Test
    fun `triggerDebugTestUpload uploads test file only in debug builds`() = runTest {
        fakeAuthManager.tokenResult = SilentTokenResult.Token("test-access-token")
        val viewModel = TroubleshootingViewModel(
            context = dummyContext,
            folderAccessManager = folderAccessManager,
            mediaStoreSource = mediaStoreSource,
            safSource = safSource,
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            deviceProfileManager = deviceProfileManager,
            driveUploadManager = driveUploadManager,
            googleClientConfigProvider = GoogleClientConfigProviderImpl(fakeSettingsRepo, buildDefaultClientId = ""),
            backgroundActivityRepository = fakeBackgroundActivityRepo
        )

        viewModel.triggerDebugTestUpload()

        if (BuildConfig.DEBUG) {
            val state = withContext(Dispatchers.Default) {
                withTimeout(5_000) {
                    viewModel.debugUploadState.first {
                        it is DebugUploadState.Success || it is DebugUploadState.Error
                    }
                }
            }
            assertThat(state).isInstanceOf(DebugUploadState.Success::class.java)
            assertThat((state as DebugUploadState.Success).message).contains("Call Vault Drive folder")
            assertThat(fakeDriveRepo.uploadCount).isEqualTo(1)
        } else {
            assertThat(fakeDriveRepo.uploadCount).isEqualTo(0)
            assertThat(viewModel.debugUploadState.value).isEqualTo(DebugUploadState.Idle)
        }
    }

    @Test
    fun `google sign-in check row reflects Client ID, Android account, and Drive states`() = runTest {
        val configProvider = GoogleClientConfigProviderImpl(fakeSettingsRepo, buildDefaultClientId = "")
        val viewModel = TroubleshootingViewModel(
            context = dummyContext,
            folderAccessManager = folderAccessManager,
            mediaStoreSource = mediaStoreSource,
            safSource = safSource,
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            deviceProfileManager = deviceProfileManager,
            driveUploadManager = driveUploadManager,
            googleClientConfigProvider = configProvider,
            backgroundActivityRepository = fakeBackgroundActivityRepo
        ).apply {
            deviceAccountChecker = { false }
            playServicesChecker = { true }
        }

        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        val missingClientCheck = viewModel.uiState.value.checks.first { it.id == "google_sign_in_check" }
        assertThat(missingClientCheck.title).isEqualTo("Google sign-in")
        assertThat(missingClientCheck.status).isEqualTo(CheckStatus.RED)
        assertThat(missingClientCheck.fixType).isEqualTo(FixActionType.RECONNECT_DRIVE)
        assertThat(missingClientCheck.secondaryFixType).isEqualTo(FixActionType.OPEN_ACCOUNT_SETTINGS)

        fakeSettingsRepo.setGoogleWebClientId("123456789012-valid123.apps.googleusercontent.com")
        val missingAccountCheck = viewModel.uiState.value.checks.first { it.id == "google_sign_in_check" }
        assertThat(missingAccountCheck.status).isEqualTo(CheckStatus.AMBER)
        assertThat(missingAccountCheck.fixType).isEqualTo(FixActionType.OPEN_ACCOUNT_SETTINGS)
        assertThat(missingAccountCheck.secondaryFixType).isEqualTo(FixActionType.RECONNECT_DRIVE)

        fakeAuthManager.setAuthState(AuthState.CONNECTED)
        val readyCheck = viewModel.uiState.value.checks.first { it.id == "google_sign_in_check" }
        assertThat(readyCheck.status).isEqualTo(CheckStatus.GREEN)
        assertThat(readyCheck.value).isEqualTo("Ready")
        assertThat(readyCheck.fixType).isNull()
    }

    @Test
    fun `google sign-in check flags missing Play Services and labels built-in client ID`() = runTest {
        val buildConfigProvider = GoogleClientConfigProviderImpl(
            fakeSettingsRepo,
            buildDefaultClientId = "999888777666-builtin123.apps.googleusercontent.com"
        )
        val viewModel = TroubleshootingViewModel(
            context = dummyContext,
            folderAccessManager = folderAccessManager,
            mediaStoreSource = mediaStoreSource,
            safSource = safSource,
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            deviceProfileManager = deviceProfileManager,
            driveUploadManager = driveUploadManager,
            googleClientConfigProvider = buildConfigProvider,
            backgroundActivityRepository = fakeBackgroundActivityRepo
        ).apply {
            deviceAccountChecker = { true }
            playServicesChecker = { false }
        }

        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        val check = viewModel.uiState.value.checks.first { it.id == "google_sign_in_check" }
        assertThat(check.status).isEqualTo(CheckStatus.RED)
        assertThat(check.value).isEqualTo("Play Services Required")
        assertThat(check.description).contains("Built-in")
    }

    @Test
    fun `debug state displays formatted last content-trigger fired at HHmmss`() = runTest {
        val viewModel = TroubleshootingViewModel(
            context = dummyContext,
            folderAccessManager = folderAccessManager,
            mediaStoreSource = mediaStoreSource,
            safSource = safSource,
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            deviceProfileManager = deviceProfileManager,
            driveUploadManager = driveUploadManager,
            googleClientConfigProvider = GoogleClientConfigProviderImpl(fakeSettingsRepo, buildDefaultClientId = ""),
            backgroundActivityRepository = fakeBackgroundActivityRepo
        )
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        assertThat(viewModel.uiState.value.lastContentTriggerText)
            .isEqualTo("last content-trigger fired at --:--:-- (none yet)")

        val sampleTime = 1_700_000_123_000L
        fakeSettingsRepo.setLastContentTriggerTimestamp(sampleTime)
        val expected = com.callvault.app.util.ContentTriggerTracker.formatDebugStatus(sampleTime)
        assertThat(viewModel.uiState.value.lastContentTriggerText).isEqualTo(expected)
        assertThat(expected).matches("""last content-trigger fired at \d{2}:\d{2}:\d{2}""")
    }

    @Test
    fun `google sign-in status exposes authState, token time, failure category, and testSignInNow recovers EXPIRED`() = runTest {
        var enqueueCount = 0
        val viewModel = TroubleshootingViewModel(
            context = dummyContext,
            folderAccessManager = folderAccessManager,
            mediaStoreSource = mediaStoreSource,
            safSource = safSource,
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            deviceProfileManager = deviceProfileManager,
            driveUploadManager = driveUploadManager,
            googleClientConfigProvider = GoogleClientConfigProviderImpl(fakeSettingsRepo, buildDefaultClientId = ""),
            backgroundActivityRepository = fakeBackgroundActivityRepo
        ).apply {
            uploadQueueEnqueuer = { enqueueCount++ }
        }
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        val tokenTime = 1_700_000_500_000L
        fakeAuthManager.setAuthState(AuthState.EXPIRED)
        fakeAuthManager.updateDiagnostics(
            AuthDiagnostics(
                authState = AuthState.EXPIRED,
                lastSuccessfulTokenTimestamp = tokenTime,
                lastFailureCategory = AuthFailureCategory.TRANSIENT
            )
        )

        val status = viewModel.uiState.value.signInStatus
        assertThat(status.authState).isEqualTo(AuthState.EXPIRED)
        assertThat(status.lastSuccessfulTokenText).isNotEqualTo("Never")
        assertThat(status.lastFailureCategoryText).isEqualTo("transient")

        // Transient failure leaves EXPIRED unchanged
        fakeAuthManager.tokenResult = SilentTokenResult.NetworkError("Offline")
        viewModel.testSignInNow()
        assertThat(viewModel.uiState.value.signInStatus.authState).isEqualTo(AuthState.EXPIRED)
        assertThat(viewModel.uiState.value.signInStatus.testResultSuccess).isFalse()
        assertThat(enqueueCount).isEqualTo(0)

        // Successful token recovers CONNECTED and re-enqueues queue
        fakeAuthManager.tokenResult = SilentTokenResult.Token("ok_token")
        viewModel.testSignInNow()
        assertThat(viewModel.uiState.value.signInStatus.authState).isEqualTo(AuthState.CONNECTED)
        assertThat(viewModel.uiState.value.signInStatus.testResultSuccess).isTrue()
        assertThat(enqueueCount).isEqualTo(1)
    }

    @Test
    fun `backgroundActivity exposes last 7 days worker run totals and daily breakdown`() = runTest {
        val viewModel = TroubleshootingViewModel(
            context = dummyContext,
            folderAccessManager = folderAccessManager,
            mediaStoreSource = mediaStoreSource,
            safSource = safSource,
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            deviceProfileManager = deviceProfileManager,
            driveUploadManager = driveUploadManager,
            googleClientConfigProvider = GoogleClientConfigProviderImpl(fakeSettingsRepo, buildDefaultClientId = ""),
            backgroundActivityRepository = fakeBackgroundActivityRepo
        )
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        fakeBackgroundActivityRepo.emit(
            BackgroundActivitySummary(
                days = listOf(
                    DailyWorkerRunCounts(
                        date = "2026-11-26",
                        contentTrigger = 5,
                        contentTriggerSkippedUnrelated = 4,
                        reconciliation = 2,
                        stabilityCheck = 1,
                        upload = 1
                    )
                ),
                totalContentTrigger = 5,
                totalContentTriggerSkippedUnrelated = 4,
                totalReconciliation = 2,
                totalStabilityCheck = 1,
                totalUpload = 1
            )
        )

        val bg = viewModel.uiState.value.backgroundActivity
        assertThat(bg.totalContentTrigger).isEqualTo(5)
        assertThat(bg.totalContentTriggerSkippedUnrelated).isEqualTo(4)
        assertThat(bg.totalReconciliation).isEqualTo(2)
        assertThat(bg.totalStabilityCheck).isEqualTo(1)
        assertThat(bg.totalUpload).isEqualTo(1)
        assertThat(bg.days).hasSize(1)
    }

    @Test
    fun `when background restricted or battery optimized, Troubleshooting surfaces device steps and Force stop explanation`() = runTest {
        val viewModel = TroubleshootingViewModel(
            context = dummyContext,
            folderAccessManager = folderAccessManager,
            mediaStoreSource = mediaStoreSource,
            safSource = safSource,
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            deviceProfileManager = deviceProfileManager,
            driveUploadManager = driveUploadManager,
            googleClientConfigProvider = GoogleClientConfigProviderImpl(fakeSettingsRepo, buildDefaultClientId = ""),
            backgroundActivityRepository = fakeBackgroundActivityRepo
        ).apply {
            batteryExemptionChecker = { false }
            backgroundRestrictedChecker = { true }
        }
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        val state = viewModel.uiState.value
        val alert = state.backgroundHealthAlert
        assertThat(alert).isNotNull()
        assertThat(alert?.showBatteryFix).isTrue()
        assertThat(alert?.showAppInfoFix).isTrue()
        assertThat(alert?.forceStopExplanation).contains("Swiping")
        assertThat(alert?.forceStopExplanation).contains("Force stop")

        val forceStopCheck = state.checks.first { it.id == "force_stop_check" }
        assertThat(forceStopCheck.status).isEqualTo(CheckStatus.RED)
        assertThat(forceStopCheck.fixType).isEqualTo(FixActionType.OPEN_APP_SETTINGS)

        val onePlusProfile = deviceProfileManager.getProfileFor("OnePlus", "OnePlus", "CPH2449", 35)
        assertThat(onePlusProfile.batteryGuide.steps).contains("Allow background activity")
        assertThat(onePlusProfile.batteryGuide.steps).contains("Allow auto-launch")
        assertThat(onePlusProfile.batteryGuide.steps).contains("Lock")
    }

    @Test
    fun `confirming OEM battery marks battery check GREEN OEM Allowed without Doze exemption`() = runTest {
        val viewModel = TroubleshootingViewModel(
            context = dummyContext,
            folderAccessManager = folderAccessManager,
            mediaStoreSource = mediaStoreSource,
            safSource = safSource,
            settingsRepository = fakeSettingsRepo,
            googleAuthManager = fakeAuthManager,
            deviceProfileManager = deviceProfileManager,
            driveUploadManager = driveUploadManager,
            googleClientConfigProvider = GoogleClientConfigProviderImpl(fakeSettingsRepo, buildDefaultClientId = ""),
            backgroundActivityRepository = fakeBackgroundActivityRepo
        ).apply {
            batteryExemptionChecker = { false }
            backgroundRestrictedChecker = { false }
            appStandbyBucketProvider = { android.app.usage.UsageStatsManager.STANDBY_BUCKET_ACTIVE }
            deviceProfileProvider = {
                deviceProfileManager.getProfileFor("OnePlus", "OnePlus", "CPH2723", 36)
            }
        }
        backgroundScope.launch(Dispatchers.Unconfined) {
            viewModel.uiState.collect {}
        }

        // Before confirmation on non-setup or idle: AMBER "Optimized" with Confirm OEM option
        val initialBattery = viewModel.uiState.value.checks.first { it.id == "battery_check" }
        assertThat(initialBattery.status).isEqualTo(CheckStatus.AMBER)
        assertThat(initialBattery.value).isEqualTo("Optimized")
        assertThat(initialBattery.secondaryFixType).isEqualTo(FixActionType.CONFIRM_OEM_BATTERY)

        // Confirm OEM enabled -> GREEN "OEM Allowed" and backgroundHealthAlert clears
        viewModel.confirmOemBatteryEnabled()
        val updatedBattery = viewModel.uiState.value.checks.first { it.id == "battery_check" }
        assertThat(updatedBattery.status).isEqualTo(CheckStatus.GREEN)
        assertThat(updatedBattery.value).isEqualTo("OEM Allowed")
        assertThat(viewModel.uiState.value.backgroundHealthAlert).isNull()
    }

    private class FakeBackgroundActivityRepository : BackgroundActivityRepository {
        private val flow = MutableStateFlow(BackgroundActivitySummary())
        fun emit(summary: BackgroundActivitySummary) {
            flow.value = summary
        }
        override fun observeLast7Days(): Flow<BackgroundActivitySummary> = flow.asStateFlow()
        override suspend fun recordWorkerRun(type: WorkerRunType) {}
    }

    private class FakeGoogleAuthManager : GoogleAuthManager {
        private val _state = MutableStateFlow(AuthState.DISCONNECTED)
        private val _diagnostics = MutableStateFlow(AuthDiagnostics())
        var tokenResult: SilentTokenResult = SilentTokenResult.NeedsConsent()
        override val authState: kotlinx.coroutines.flow.StateFlow<AuthState> = _state.asStateFlow()
        override val diagnostics: kotlinx.coroutines.flow.StateFlow<AuthDiagnostics> = _diagnostics.asStateFlow()
        fun updateDiagnostics(diag: AuthDiagnostics) {
            _diagnostics.value = diag
        }
        override suspend fun signInWithGoogle(activity: android.app.Activity): com.callvault.app.domain.auth.SignInResult =
            com.callvault.app.domain.auth.SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: android.app.Activity, accountEmail: String): com.callvault.app.domain.auth.AuthorizationResult =
            com.callvault.app.domain.auth.AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = tokenResult
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) {
            _state.value = state
            _diagnostics.value = _diagnostics.value.copy(authState = state)
        }
        override suspend fun disconnect(context: Context) {
            _state.value = AuthState.DISCONNECTED
            _diagnostics.value = AuthDiagnostics(AuthState.DISCONNECTED)
        }
    }

    private class FakeDriveRepository : DriveRepository {
        var uploadCount = 0
            private set

        override suspend fun ensureBackupFolder(accessToken: String): Result<String> =
            Result.success("fake-folder-id")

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
            uploadCount++
            return Result.success(
                DriveUploadResult(
                    googleDriveFileId = "fake-drive-file-$uploadCount",
                    finalFilename = filename,
                    size = fileSize
                )
            )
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
            uploadCount++
            return Result.success(
                DriveUploadResult(
                    googleDriveFileId = "fake-drive-file-$uploadCount",
                    finalFilename = filename,
                    size = fileSize
                )
            )
        }
    }

    private class FakeRecordingDao : RecordingDao {
        override suspend fun getAllSourceKeys(): List<String> = emptyList()
        override suspend fun getReadyRecordingsWithoutUpload(): List<RecordingEntity> = emptyList()
        override suspend fun insertIgnore(recording: RecordingEntity): Long = 1L
        override suspend fun insert(recording: RecordingEntity): Long = 1L
        override suspend fun insertAll(recordings: List<RecordingEntity>): List<Long> = emptyList()
        override suspend fun update(recording: RecordingEntity) {}
        override suspend fun updateFileStatus(recordingId: Long, status: FileStatus) {}
        override suspend fun updateStatusAndChecksum(recordingId: Long, status: FileStatus, checksum: String) {}
        override suspend fun updateStatusChecksumAndReadyAt(recordingId: Long, status: FileStatus, checksum: String, readyAt: Long) {}
        override fun getRecordingById(recordingId: Long): Flow<RecordingEntity?> = flowOf(null)
        override suspend fun getRecordingByIdDirect(recordingId: Long): RecordingEntity? = null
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

    private class FakeUploadDao : UploadDao {
        override suspend fun insertIgnore(upload: UploadEntity): Long = 1L
        override suspend fun insert(upload: UploadEntity) {}
        override suspend fun insertAll(uploads: List<UploadEntity>) {}
        override suspend fun update(upload: UploadEntity) {}
        override fun getUploadById(uploadId: String): Flow<UploadEntity?> = flowOf(null)
        override suspend fun getUploadByIdSync(uploadId: String): UploadEntity? = null
        override suspend fun updateUploadProgress(uploadId: String, status: UploadStatus, bytesUploaded: Long, startedAt: Long) {}
        override suspend fun markUploadingIfStillPending(uploadId: String, bytesUploaded: Long, startedAt: Long): Int = 0
        override suspend fun updateResumableSession(uploadId: String, sessionUri: String) {}
        override suspend fun updateBytesUploaded(uploadId: String, bytesUploaded: Long) {}
        override suspend fun updateUploadStatus(uploadId: String, status: UploadStatus) {}
        override suspend fun scheduleRetry(uploadId: String, lastFailureAt: Long, nextRetryAt: Long, errorMessage: String) {}
        override suspend fun updateRetryNextAttemptAt(uploadId: String, nextRetryAt: Long) {}
        override suspend fun markCompleted(uploadId: String, googleDriveFileId: String, completedAt: Long) {}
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
        override suspend fun resetStuckUploads(cutoffTimestamp: Long): Int = 0
        override suspend fun updateStatusAndErrorWithoutIncrementingRetry(uploadId: String, status: UploadStatus, errorMessage: String?) {}
        override suspend fun markFailedWithFinalError(uploadId: String, errorMessage: String) {}
        override suspend fun markFailedWithFailureTimestamp(uploadId: String, errorMessage: String, lastFailureAt: Long) {}
        override suspend fun getUploadByRecordingId(recordingId: Long): UploadEntity? = null
        override fun getUploadsByStatus(status: UploadStatus): Flow<List<UploadEntity>> = flowOf(emptyList())
        override suspend fun countCompletedUploadsWithChecksum(checksum: String): Int = 0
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
        override suspend fun deleteByRecordingId(recordingId: Long) {}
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
                googleAccountEmail = "user@example.com",
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                selectedFolderDisplayName = "Call",
                wifiOnly = true,
                notificationsEnabled = true,
                themeMode = ThemePreference.SYSTEM,
                onboardingCompleted = true,
                driveFolderId = "callvault",
                maskFilenames = true,
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = 0L,
                notifyNewRecordings = false
            )
        )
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
        override suspend fun setLastContentTriggerTimestamp(timestamp: Long) {
            _flow.value = _flow.value.copy(lastContentTriggerTimestamp = timestamp)
        }
        override suspend fun setGoogleWebClientId(id: String?) {
            _flow.value = _flow.value.copy(googleWebClientId = id)
        }
        override suspend fun setOemBatteryGuidanceConfirmed(confirmed: Boolean) {
            _flow.value = _flow.value.copy(oemBatteryGuidanceConfirmed = confirmed)
        }
        override suspend fun setBatteryOptimizationBannerDismissed(dismissed: Boolean) {
            _flow.value = _flow.value.copy(batteryOptimizationBannerDismissed = dismissed)
        }
        override suspend fun setAcknowledgedForceStopTimestamp(timestamp: Long) {
            _flow.value = _flow.value.copy(acknowledgedForceStopTimestamp = timestamp)
        }
    }
}
