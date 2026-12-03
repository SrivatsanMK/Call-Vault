package com.callvault.app.ui.screens.settings

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.biometric.BiometricManager
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProviderImpl
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.RetryScheduleValidation
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.usecase.EnableBackupUseCase
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.ui.components.PendingClientIdAction
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var dummyContext: Context
    private lateinit var settingsRepo: FakeSettingsRepo
    private lateinit var authManager: FakeGoogleAuthManager
    private lateinit var uploadRepo: FakeUploadRepo
    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        dummyContext = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
            override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply { uid = 1000 }
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                PackageManager.PERMISSION_GRANTED
            override fun getSystemService(name: String): Any? = baseContext.getSystemService(name)
        }
        settingsRepo = FakeSettingsRepo(
            AppSettings(
                googleAccountEmail = "alice.secret@gmail.com",
                backupEnabled = true,
                selectedFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ACallRecordings",
                selectedFolderDisplayName = "SecretCallFolder",
                driveFolderId = "1DriveFolderSecretId987654",
                biometricLockEnabled = false
            )
        )
        val recordingDao = FakeRecordingDao()
        val uploadDao = FakeUploadDao()
        val profileManager = DeviceProfileManager(dummyContext)
        val mediaSource = MediaStoreRecordingSource(dummyContext, profileManager)
        val safSource = SafRecordingSource(dummyContext)
        val notifHelper = object : NotificationHelper(dummyContext, settingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
        }
        val folderAccessManager = FolderAccessManager(mediaSource, safSource, settingsRepo, notifHelper)
        authManager = FakeGoogleAuthManager()
        val driveRepo = FakeDriveRepo()
        val uploadProcessor = UploadProcessor(
            context = dummyContext,
            uploadDao = uploadDao,
            recordingDao = recordingDao,
            driveRepository = driveRepo,
            googleAuthManager = authManager,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper
        )
        val stabilityChecker = StabilityChecker(
            context = dummyContext,
            recordingDao = recordingDao,
            uploadDao = uploadDao,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = authManager,
            driveRepository = driveRepo,
            uploadProcessor = uploadProcessor
        )
        val scanner = RecordingScanner(folderAccessManager, recordingDao, settingsRepo, stabilityChecker)

        uploadRepo = FakeUploadRepo()
        viewModel = SettingsViewModel(
            context = dummyContext,
            settingsRepository = settingsRepo,
            uploadRepository = uploadRepo,
            recordingDao = recordingDao,
            recordingScanner = scanner,
            googleAuthManager = authManager,
            folderAccessManager = folderAccessManager,
            enableBackupUseCase = EnableBackupUseCase(settingsRepo),
            googleClientConfigProvider = GoogleClientConfigProviderImpl(settingsRepo, buildDefaultClientId = ""),
            retryScheduler = RetryScheduler(dummyContext, uploadDao, settingsRepo)
        )
    }

    @After
    fun tearDown() {
        WorkScheduler.onExistingBackfillScheduledForTest = null
        WorkScheduler.onExistingBackfillCancelledForTest = null
        Dispatchers.resetMain()
    }

    @Test
    fun `enabling biometric lock shows clear message when device has no screen lock`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.settings.collect {} }
        viewModel.canAuthenticateCheck = { BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED }

        viewModel.setBiometricLockEnabled(true)

        assertThat(viewModel.settings.value.biometricLockEnabled).isFalse()
        assertThat(viewModel.biometricCapabilityError.value).contains("screen lock")
    }

    @Test
    fun `enabling biometric lock shows clear message when hardware capability unavailable`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.settings.collect {} }
        viewModel.canAuthenticateCheck = { BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE }

        viewModel.setBiometricLockEnabled(true)

        assertThat(viewModel.settings.value.biometricLockEnabled).isFalse()
        assertThat(viewModel.biometricCapabilityError.value).contains("unavailable")
    }

    @Test
    fun `enabling biometric lock succeeds when strong biometric or device credential available`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.settings.collect {} }
        viewModel.canAuthenticateCheck = { BiometricManager.BIOMETRIC_SUCCESS }

        viewModel.setBiometricLockEnabled(true)

        assertThat(viewModel.settings.value.biometricLockEnabled).isTrue()
        assertThat(viewModel.biometricCapabilityError.value).isNull()
    }

    @Test
    fun `exported diagnostic log contains no filenames emails folder URIs or Drive IDs`() = runTest {
        val log = viewModel.generateRedactedDiagnosticLog()

        assertThat(log).contains("Call Vault Diagnostic Log (Redacted)")
        assertThat(log).contains("Drive Folder Configured: true")
        assertThat(log).contains("Zero PII statement")
        assertThat(log).doesNotContain("alice.secret@gmail.com")
        assertThat(log).doesNotContain("content://")
        assertThat(log).doesNotContain("CallRecordings")
        assertThat(log).doesNotContain("SecretCallFolder")
        assertThat(log).doesNotContain("1DriveFolderSecretId987654")
        assertThat(log).doesNotContain("1DriveFol")
    }

    @Test
    fun `upload network setting defaults to Mobile data and Wi-Fi and diagnostic log reflects Upload over choice`() = runTest {
        assertThat(AppSettings().wifiOnly).isFalse()
        assertThat(settingsRepo.settings.value.wifiOnly).isFalse()

        val defaultLog = viewModel.generateRedactedDiagnosticLog()
        assertThat(defaultLog).contains("Upload over: Mobile data & Wi-Fi")
        assertThat(defaultLog).doesNotContain("Wi-Fi Only:")

        viewModel.setWifiOnly(true)
        assertThat(settingsRepo.settings.value.wifiOnly).isTrue()

        val wifiOnlyLog = viewModel.generateRedactedDiagnosticLog()
        assertThat(wifiOnlyLog).contains("Upload over: Wi-Fi only")
    }

    @Test
    fun `setMobileAndWifi and setWifiOnly are mutually exclusive and re-enqueue upload work with REPLACE`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.settings.collect {} }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            dummyContext,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        val wm = WorkManager.getInstance(dummyContext)

        // Default is Mobile data & Wi-Fi (wifiOnly = false)
        assertThat(viewModel.settings.value.wifiOnly).isFalse()

        // Turn Wi-Fi only ON -> UNMETERED constraint
        viewModel.setWifiOnly(true)
        assertThat(viewModel.settings.value.wifiOnly).isTrue()
        val wifiOnlyInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(wifiOnlyInfos).hasSize(1)
        val wifiOnlyId = wifiOnlyInfos[0].id
        assertThat(wifiOnlyInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)

        // Turn Mobile data & Wi-Fi ON -> replaces work with CONNECTED constraint
        viewModel.setMobileAndWifi(true)
        assertThat(viewModel.settings.value.wifiOnly).isFalse()
        val mobileInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(mobileInfos).hasSize(1)
        assertThat(mobileInfos[0].id).isNotEqualTo(wifiOnlyId)
        assertThat(mobileInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)

        // Turn active Mobile data & Wi-Fi OFF -> switches to Wi-Fi only (UNMETERED)
        viewModel.setMobileAndWifi(false)
        assertThat(viewModel.settings.value.wifiOnly).isTrue()
        val switchedBackInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(switchedBackInfos).hasSize(1)
        assertThat(switchedBackInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)

        // Turn active Wi-Fi only OFF -> switches back to Mobile data & Wi-Fi (CONNECTED)
        viewModel.setWifiOnly(false)
        assertThat(viewModel.settings.value.wifiOnly).isFalse()
        val finalInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(finalInfos).hasSize(1)
        assertThat(finalInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
    }

    @Test
    fun `failedCount reflects dashboardCounters failedCount`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.failedCount.collect {} }

        assertThat(viewModel.failedCount.value).isEqualTo(0)
        uploadRepo.countersFlow.value = DashboardCounters(
            totalRecordings = 10,
            uploadedCount = 4,
            pendingCount = 3,
            failedCount = 3
        )
        assertThat(viewModel.failedCount.value).isEqualTo(3)
    }

    @Test
    fun `googleCloudConfig prompts disconnect confirmation when saving or resetting while connected`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.googleCloudConfig.collect {} }

        // While connected (alice.secret@gmail.com in setUp), saving prompts confirmation
        val validId = "123456789012-settings123.apps.googleusercontent.com"
        viewModel.onClientIdInputChange(validId)
        viewModel.saveGoogleWebClientId()

        assertThat(viewModel.googleCloudConfig.value.pendingAction)
            .isEqualTo(PendingClientIdAction.Save(validId))
        assertThat(authManager.disconnectCalled).isFalse()

        viewModel.confirmPendingClientIdAction()
        assertThat(authManager.disconnectCalled).isTrue()
        assertThat(viewModel.googleCloudConfig.value.webClientId).isEqualTo(validId)
        assertThat(viewModel.googleCloudConfig.value.clientIdSource).isEqualTo(ClientIdSource.USER_ENTERED)

        // Now disconnected; reset executes immediately without pending dialog
        viewModel.resetGoogleWebClientId()
        assertThat(viewModel.googleCloudConfig.value.pendingAction).isNull()
        assertThat(viewModel.googleCloudConfig.value.webClientId).isNull()
        assertThat(viewModel.googleCloudConfig.value.clientIdSource).isEqualTo(ClientIdSource.NONE)
    }

    @Test
    fun `retry settings update repository, validate invalid schedules, and appear in diagnostic log`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.settings.collect {} }

        val invalidResult = viewModel.setRetryScheduleMinutes(emptyList())
        assertThat(invalidResult).isInstanceOf(RetryScheduleValidation.Invalid::class.java)
        assertThat(viewModel.settings.value.retryScheduleMinutes).containsExactly(2, 15, 60).inOrder()

        val validResult = viewModel.setRetryScheduleMinutes(listOf(1, 1, 1))
        assertThat(validResult).isEqualTo(RetryScheduleValidation.Valid(listOf(1, 1, 1)))
        assertThat(viewModel.settings.value.retryScheduleMinutes).containsExactly(1, 1, 1).inOrder()

        viewModel.setRetryEnabled(false)
        assertThat(viewModel.settings.value.retryEnabled).isFalse()

        val diagLog = viewModel.generateRedactedDiagnosticLog()
        assertThat(diagLog).contains("Automatic Retries: OFF")
        assertThat(diagLog).contains("Retry Schedule: 1m, 1m, 1m (1,1,1 min)")
    }

    @Test
    fun `olderRecordingsCount and isBackfillInProgress reactively track pre-setup skipped rows and backfill flag`() = runTest {
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.olderRecordingsCount.collect {} }
        backgroundScope.launch(Dispatchers.Unconfined) { viewModel.isBackfillInProgress.collect {} }

        assertThat(viewModel.olderRecordingsCount.value).isEqualTo(0)
        assertThat(viewModel.isBackfillInProgress.value).isFalse()

        // Pre-setup count updates reactively once backupFirstEnabledTimestamp is recorded and count emits
        settingsRepo.setBackupEnabled(true)
        settingsRepo.recordBackupFirstEnabledTimestampIfZero(1_700_000_000_000L)
        val recordingDaoField = SettingsViewModel::class.java.getDeclaredField("recordingDao").apply {
            isAccessible = true
        }.get(viewModel) as FakeRecordingDao
        recordingDaoField.preSetupSkippedCountFlow.value = 18

        assertThat(viewModel.olderRecordingsCount.value).isEqualTo(18)

        var scheduledCount = 0
        var cancelledCount = 0
        WorkScheduler.onExistingBackfillScheduledForTest = { scheduledCount++ }
        WorkScheduler.onExistingBackfillCancelledForTest = { cancelledCount++ }

        // Turn ON existing recordings -> marks pending, exposes isBackfillInProgress, schedules backfill
        viewModel.setBackupExistingRecordings(true)
        assertThat(settingsRepo.settings.value.backupExistingRecordings).isTrue()
        assertThat(settingsRepo.settings.value.existingBackfillPending).isTrue()
        assertThat(viewModel.isBackfillInProgress.value).isTrue()
        assertThat(scheduledCount).isEqualTo(1)
        assertThat(uploadRepo.revertedTimestamps).isEmpty()

        // Turn OFF existing recordings -> cancels backfill, clears pending, reverts unstarted pre-setup uploads
        viewModel.setBackupExistingRecordings(false)
        assertThat(settingsRepo.settings.value.backupExistingRecordings).isFalse()
        assertThat(settingsRepo.settings.value.existingBackfillPending).isFalse()
        assertThat(viewModel.isBackfillInProgress.value).isFalse()
        assertThat(cancelledCount).isEqualTo(1)
        assertThat(uploadRepo.revertedTimestamps).containsExactly(1_700_000_000_000L)

        // Calling false again while already OFF is a no-op for revert
        viewModel.setBackupExistingRecordings(false)
        assertThat(uploadRepo.revertedTimestamps).hasSize(1)
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: StateFlow<AppSettings> = _flow.asStateFlow()

        override suspend fun setGoogleAccountEmail(email: String?) { _flow.value = _flow.value.copy(googleAccountEmail = email) }
        override suspend fun setBackupEnabled(enabled: Boolean) { _flow.value = _flow.value.copy(backupEnabled = enabled) }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) { _flow.value = _flow.value.copy(wifiOnly = wifiOnly) }
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setDriveFolderId(folderId: String?) {}
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {
            _flow.value = _flow.value.copy(backupExistingRecordings = includeExisting)
        }
        override suspend fun setExistingBackfillPending(pending: Boolean) {
            _flow.value = _flow.value.copy(existingBackfillPending = pending)
        }
        override suspend fun setNotifyNewRecordings(notify: Boolean) {}
        override suspend fun setNotifyDetected(notify: Boolean) {}
        override suspend fun setNotifyStarted(notify: Boolean) {}
        override suspend fun setNotifyCompleted(notify: Boolean) {}
        override suspend fun setNotifyFailed(notify: Boolean) {}
        override suspend fun setFlagSecureEnabled(enabled: Boolean) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {
            _flow.value = _flow.value.copy(biometricLockEnabled = enabled)
        }
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {
            if (_flow.value.backupFirstEnabledTimestamp == 0L) {
                _flow.value = _flow.value.copy(backupFirstEnabledTimestamp = timestamp)
            }
        }
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {
            _flow.value = _flow.value.copy(googleWebClientId = id?.trim()?.takeIf { it.isNotEmpty() })
        }
        override suspend fun setRetryEnabled(enabled: Boolean) {
            _flow.value = _flow.value.copy(retryEnabled = enabled)
        }
        override suspend fun setRetryScheduleMinutes(minutes: List<Int>) {
            _flow.value = _flow.value.copy(retryScheduleMinutes = minutes)
        }
    }

    private class FakeUploadRepo : UploadRepository {
        override suspend fun saveUpload(upload: UploadEntity) {}
        override suspend fun updateUpload(upload: UploadEntity) {}
        val countersFlow = MutableStateFlow(DashboardCounters(totalRecordings = 5, uploadedCount = 3))
        override val dashboardCounters: Flow<DashboardCounters> = countersFlow
        override val lastBackupTimestamp: Flow<Long?> = flowOf(null)
        override val skippedCount: Flow<Int> = flowOf(0)
        override fun getPagedHistory(filterStatus: UploadStatus?, startDate: Long?, endDate: Long?): Flow<PagingData<HistoryItemModel>> = emptyFlow()
        override fun getPagedSkippedHistory(startDate: Long?, endDate: Long?): Flow<PagingData<HistoryItemModel>> = emptyFlow()
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailedUploads(): Int = 0
        override suspend fun ignoreUpload(uploadId: String) {}
        override suspend fun ignoreRecording(recordingId: Long) {}
        override suspend fun unignoreUpload(uploadId: String) {}
        override suspend fun backUpSkippedRecording(recordingId: Long) {}
        val revertedTimestamps = mutableListOf<Long>()
        override suspend fun revertUnstartedPreSetupUploads(firstEnabledTs: Long): Int {
            revertedTimestamps.add(firstEnabledTs)
            return 2
        }
        override suspend fun seedFakeData() {}
        override suspend fun clearAll() {}
    }

    private inner class FakeGoogleAuthManager : GoogleAuthManager {
        private val _state = MutableStateFlow(AuthState.CONNECTED)
        var disconnectCalled = false
        override val authState: StateFlow<AuthState> = _state.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult = AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = SilentTokenResult.NeedsConsent()
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _state.value = state }
        override suspend fun disconnect(context: Context) {
            disconnectCalled = true
            settingsRepo.setGoogleAccountEmail(null)
            settingsRepo.setBackupEnabled(false)
            _state.value = AuthState.DISCONNECTED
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
        val preSetupSkippedCountFlow = MutableStateFlow(0)
        override suspend fun countRecordingsOlderThan(timestamp: Long): Int = 0
        override fun observePreSetupSkippedCount(firstEnabledTs: Long): Flow<Int> = preSetupSkippedCountFlow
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

    private class FakeDriveRepo : DriveRepository {
        override suspend fun ensureBackupFolder(accessToken: String): Result<String> = Result.success("folder")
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
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("id", filename, fileSize))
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
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("id", filename, fileSize))
    }
}
