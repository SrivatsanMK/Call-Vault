package com.callvault.app.ui.screens.dashboard

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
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
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.ActiveUploadProgress
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.usecase.EnableBackupUseCase
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
class DashboardViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var dummyContext: Context
    private lateinit var settingsRepo: FakeSettingsRepo
    private lateinit var authManager: FakeGoogleAuthManager
    private lateinit var folderAccessManager: FolderAccessManager
    private lateinit var recordingScanner: RecordingScanner

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        dummyContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
            override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply { uid = 1000 }
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                PackageManager.PERMISSION_GRANTED
            override fun getSystemService(name: String): Any? = null
        }
        settingsRepo = FakeSettingsRepo(
            AppSettings(
                googleAccountEmail = "user@example.com",
                selectedFolderUri = "Recordings/Call",
                selectedFolderDisplayName = "Call",
                backupEnabled = false,
                isFirstRunSetupCompleted = false
            )
        )
        authManager = FakeGoogleAuthManager(AuthState.CONNECTED)
        val recordingDao = FakeRecordingDao()
        val uploadDao = FakeUploadDao()
        val profileManager = DeviceProfileManager(dummyContext)
        val mediaSource = MediaStoreRecordingSource(dummyContext, profileManager)
        val safSource = SafRecordingSource(dummyContext)
        val notifHelper = object : NotificationHelper(dummyContext, settingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
        }
        folderAccessManager = FolderAccessManager(mediaSource, safSource, settingsRepo, notifHelper)
        val driveRepo = FakeDriveRepo()
        val uploadProcessor = UploadProcessor(
            context = dummyContext,
            uploadDao = uploadDao,
            recordingDao = recordingDao,
            driveRepository = driveRepo,
            googleAuthManager = authManager,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper
        ).apply { ioDispatcher = testDispatcher }
        val stabilityChecker = StabilityChecker(
            context = dummyContext,
            recordingDao = recordingDao,
            uploadDao = uploadDao,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = authManager,
            driveRepository = driveRepo,
            uploadProcessor = uploadProcessor
        ).apply { ioDispatcher = testDispatcher }
        recordingScanner = RecordingScanner(
            folderAccessManager = folderAccessManager,
            recordingDao = recordingDao,
            settingsRepository = settingsRepo,
            stabilityChecker = stabilityChecker
        ).apply { ioDispatcher = testDispatcher }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        mediaGranted: Boolean = false,
        notifGranted: Boolean = false,
        batteryExempt: Boolean = false,
        uploadRepo: UploadRepository = FakeUploadRepo()
    ): DashboardViewModel = DashboardViewModel(
        context = dummyContext,
        uploadRepository = uploadRepo,
        settingsRepository = settingsRepo,
        folderAccessManager = folderAccessManager,
        recordingScanner = recordingScanner,
        googleAuthManager = authManager,
        enableBackupUseCase = EnableBackupUseCase(settingsRepo)
    ).apply {
        mediaPermissionChecker = { mediaGranted }
        notificationPermissionChecker = { notifGranted }
        batteryExemptionChecker = { batteryExempt }
    }

    @Test
    fun `setup checklist tracks all 5 real states and blocks enable when folder access missing`() = runTest {
        var mediaGranted = false
        var notifGranted = false
        var batteryExempt = false

        val vm = DashboardViewModel(
            context = dummyContext,
            uploadRepository = FakeUploadRepo(),
            settingsRepository = settingsRepo,
            folderAccessManager = folderAccessManager,
            recordingScanner = recordingScanner,
            googleAuthManager = authManager,
            enableBackupUseCase = EnableBackupUseCase(settingsRepo)
        ).apply {
            mediaPermissionChecker = { mediaGranted }
            notificationPermissionChecker = { notifGranted }
            batteryExemptionChecker = { batteryExempt }
        }
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        folderAccessManager.updateAccessState(AccessState.PERMISSION_REVOKED, backupEnabled = false)
        vm.refreshSystemState()

        val initialChecklist = vm.uiState.value.setupChecklist
        assertThat(initialChecklist.totalStepsCount).isEqualTo(5)
        assertThat(initialChecklist.isDriveConnected).isTrue()
        assertThat(initialChecklist.isFolderSelected).isFalse()
        assertThat(initialChecklist.canEnableBackup).isFalse()
        assertThat(initialChecklist.completedStepsCount).isEqualTo(1)

        // Restore folder access while optional permissions still missing
        folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = false)
        vm.refreshSystemState()
        val withFolderChecklist = vm.uiState.value.setupChecklist
        assertThat(withFolderChecklist.isFolderSelected).isTrue()
        assertThat(withFolderChecklist.canEnableBackup).isTrue()
        assertThat(withFolderChecklist.completedStepsCount).isEqualTo(2)
        assertThat(withFolderChecklist.isComplete).isFalse()

        // Grant media, notifications, battery exemption
        mediaGranted = true
        notifGranted = true
        batteryExempt = true
        vm.refreshSystemState()
        folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = false)

        val fullChecklist = vm.uiState.value.setupChecklist
        assertThat(fullChecklist.isMediaPermissionGranted).isTrue()
        assertThat(fullChecklist.areNotificationsAllowed).isTrue()
        assertThat(fullChecklist.isBackgroundActivityAllowed).isTrue()
        assertThat(fullChecklist.completedStepsCount).isEqualTo(5)
        assertThat(fullChecklist.isComplete).isTrue()
    }

    @Test
    fun `completeChecklistAndEnableBackup refuses when folder not accessible and succeeds when OK`() = runTest {
        val vm = createViewModel(mediaGranted = true, notifGranted = true, batteryExempt = true)
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        folderAccessManager.updateAccessState(AccessState.NO_PERMISSION, backupEnabled = false)
        vm.completeChecklistAndEnableBackup()
        assertThat(vm.uiState.value.settings.backupEnabled).isFalse()
        assertThat(vm.uiState.value.settings.isFirstRunSetupCompleted).isFalse()

        folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = false)
        vm.completeChecklistAndEnableBackup()
        testScheduler.advanceTimeBy(3_000L)
        testScheduler.runCurrent()

        assertThat(vm.uiState.value.settings.backupEnabled).isTrue()
        assertThat(vm.uiState.value.settings.isFirstRunSetupCompleted).isTrue()
        assertThat(vm.uiState.value.settings.backupFirstEnabledTimestamp).isGreaterThan(0L)
        assertThat(vm.uiState.value.isCelebrating).isFalse()
    }

    @Test
    fun `manual refresh enqueues expedited one-time scan alongside immediate scan`() = runTest {
        var expeditedScheduledCount = 0
        val vm = createViewModel(mediaGranted = true, notifGranted = true, batteryExempt = true).apply {
            expeditedScanScheduler = { expeditedScheduledCount++ }
        }
        testScheduler.runCurrent()
        assertThat(expeditedScheduledCount).isEqualTo(0)

        vm.triggerManualSync(scheduleExpeditedWorker = true)
        testScheduler.runCurrent()

        assertThat(expeditedScheduledCount).isEqualTo(1)
    }

    @Test
    fun `EXPIRED auth keeps toggle enabled and backupEnabled true while showing Sign In banner`() = runTest {
        settingsRepo.setBackupEnabled(true)
        settingsRepo.setFirstRunSetupCompleted(true)
        authManager.setAuthState(AuthState.EXPIRED)

        val vm = createViewModel(mediaGranted = true, notifGranted = true, batteryExempt = true)
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        val state = vm.uiState.value
        assertThat(state.setupChecklist.isDriveConnected).isTrue()
        assertThat(state.setupChecklist.canEnableBackup).isTrue()
        assertThat(state.settings.backupEnabled).isTrue()
        assertThat(state.attentionIssue).isEqualTo(VaultAttentionIssue.AUTH_EXPIRED)
    }

    @Test
    fun `Sign In banner tries silent re-auth first and opens consent only if needed`() = runTest {
        settingsRepo.setBackupEnabled(true)
        settingsRepo.setFirstRunSetupCompleted(true)
        authManager.setAuthState(AuthState.EXPIRED)

        var enqueueCount = 0
        val vm = createViewModel(mediaGranted = true, notifGranted = true, batteryExempt = true).apply {
            uploadQueueEnqueuer = { enqueueCount++ }
        }
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        // Case 1: silent re-auth succeeds -> CONNECTED + re-enqueues, no interactive consent call
        authManager.nextSilentTokenResult = SilentTokenResult.Token("silent_recovered")
        var navCount = 0
        vm.onAuthExpiredSignInClick(activity = Activity(), onNavigateToConnectDrive = { navCount++ })

        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)
        assertThat(authManager.requestDriveAuthCalls).isEqualTo(0)
        assertThat(enqueueCount).isEqualTo(1)
        assertThat(navCount).isEqualTo(0)

        // Case 2: silent re-auth returns NeedsConsent -> requests interactive consent
        authManager.setAuthState(AuthState.EXPIRED)
        authManager.nextSilentTokenResult = SilentTokenResult.NeedsConsent("Consent required")
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val pendingIntent = PendingIntent.getActivity(appContext, 0, Intent("test"), PendingIntent.FLAG_IMMUTABLE)
        authManager.nextAuthResult = AuthorizationResult.RequiresConsent(pendingIntent)

        vm.onAuthExpiredSignInClick(activity = Activity(), onNavigateToConnectDrive = { navCount++ })

        assertThat(authManager.requestDriveAuthCalls).isEqualTo(1)
        assertThat(vm.uiState.value.pendingConsentIntent).isEqualTo(pendingIntent)
    }

    @Test
    fun `folderAccessState in uiState reflects FolderAccessManager transitions`() = runTest {
        settingsRepo.setFirstRunSetupCompleted(true)
        val vm = createViewModel(mediaGranted = true, notifGranted = true, batteryExempt = true)
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        assertThat(vm.uiState.value.folderAccessState).isEqualTo(AccessState.OK)

        folderAccessManager.updateAccessState(AccessState.FOLDER_MISSING, backupEnabled = false)
        assertThat(vm.uiState.value.folderAccessState).isEqualTo(AccessState.FOLDER_MISSING)
        assertThat(vm.uiState.value.attentionIssue).isEqualTo(VaultAttentionIssue.FOLDER_PERMISSION_LOST)

        folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = false)
        assertThat(vm.uiState.value.folderAccessState).isEqualTo(AccessState.OK)
    }

    @Test
    fun `dashboard ViewModel surfaces Waiting for Wi-Fi then Battery restriction when pending over 15 minutes`() = runTest {
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            com.callvault.app.data.local.CallVaultDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val now = 1_700_000_000_000L
            settingsRepo.setBackupEnabled(true)
            settingsRepo.setWifiOnly(true)
            settingsRepo.setFirstRunSetupCompleted(true)
            authManager.setAuthState(AuthState.CONNECTED)
            folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = true)

            val recId = db.recordingDao().insertIgnore(
                RecordingEntity(
                    originalFilename = "stalled_call.m4a",
                    localFileReference = "content://audio/99",
                    fileSize = 24_576L,
                    fileFormat = "m4a",
                    detectedTimestamp = now - 25L * 60_000L,
                    fileStatus = FileStatus.READY,
                    checksum = "sha_99",
                    sourceType = com.callvault.app.data.local.entity.SourceType.MEDIASTORE,
                    sourceKey = "ms_99"
                )
            )
            db.uploadDao().insertIgnore(
                UploadEntity(
                    uploadId = "up_99",
                    recordingId = recId,
                    uploadStatus = UploadStatus.WAITING,
                    uploadEnqueuedAt = now - 25L * 60_000L
                )
            )

            val diagRepo = com.callvault.app.data.repository.PipelineDiagnosticsRepository(
                context = dummyContext,
                pipelineEventDao = db.pipelineEventDao(),
                settingsRepository = settingsRepo,
                googleAuthManager = authManager,
                folderAccessManager = folderAccessManager
            ).apply {
                currentTimeMillisProvider = { now }
                networkStateProvider = { com.callvault.app.domain.diagnostics.PipelineNetworkState.METERED }
                mediaPermissionProvider = { true }
                forceStopEvaluatorOverride = { _, _, _ -> com.callvault.app.domain.diagnostics.ForceStopAssessment() }
            }

            var currentNetwork = com.callvault.app.domain.diagnostics.PipelineNetworkState.METERED
            val vm = DashboardViewModel(
                context = dummyContext,
                uploadRepository = FakeUploadRepo(),
                settingsRepository = settingsRepo,
                folderAccessManager = folderAccessManager,
                recordingScanner = recordingScanner,
                googleAuthManager = authManager,
                enableBackupUseCase = EnableBackupUseCase(settingsRepo),
                pipelineDiagnosticsRepository = diagRepo
            ).apply {
                mediaPermissionChecker = { true }
                notificationPermissionChecker = { false }
                batteryExemptionChecker = { false }
                appBackgroundRestrictedChecker = { false }
                networkStateProvider = { currentNetwork }
            }
            backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

            val wifiState = kotlinx.coroutines.withContext(Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(5_000L) {
                    vm.uiState.first { it.attentionBanner?.reasonKey == "Waiting for Wi-Fi" }
                }
            }
            assertThat(wifiState.attentionBanner?.reasonKey).isEqualTo("Waiting for Wi-Fi")

            // Once Wi-Fi is available, banner falls through to Battery restrictions may delay uploads
            currentNetwork = com.callvault.app.domain.diagnostics.PipelineNetworkState.CONNECTED
            vm.refreshSystemState()
            val batteryState = kotlinx.coroutines.withContext(Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(5_000L) {
                    vm.uiState.first { it.attentionBanner?.reasonKey == "Battery restrictions may delay uploads" }
                }
            }
            assertThat(batteryState.attentionBanner?.reasonKey).isEqualTo("Battery restrictions may delay uploads")
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        } finally {
            db.close()
        }
    }

    @Test
    fun `lastBackupRelativeTime formats Never Just now minutes hours Yesterday and days`() {
        val now = 10 * 24 * 60 * 60_000L
        fun stateWithCompletedAt(ts: Long?): DashboardUiState = DashboardUiState(
            counters = DashboardCounters(lastSuccessfulBackupTimestamp = ts),
            currentTimeMillis = now
        )

        assertThat(stateWithCompletedAt(null).lastBackupRelativeTime).isEqualTo("Never")
        assertThat(stateWithCompletedAt(now - 20_000L).lastBackupRelativeTime).isEqualTo("Just now")
        assertThat(stateWithCompletedAt(now - 60_000L).lastBackupRelativeTime).isEqualTo("1 min ago")
        assertThat(stateWithCompletedAt(now - 5 * 60_000L).lastBackupRelativeTime).isEqualTo("5 min ago")
        assertThat(stateWithCompletedAt(now - 60 * 60_000L).lastBackupRelativeTime).isEqualTo("1 hour ago")
        assertThat(stateWithCompletedAt(now - 3 * 60 * 60_000L).lastBackupRelativeTime).isEqualTo("3 hours ago")
        assertThat(stateWithCompletedAt(now - 24 * 60 * 60_000L).lastBackupRelativeTime).isEqualTo("Yesterday")
        assertThat(stateWithCompletedAt(now - 4 * 24 * 60 * 60_000L).lastBackupRelativeTime).isEqualTo("4 days ago")
    }

    @Test
    fun `OnePlus OEM battery return prompts confirmation and persists OEM allowed state`() = runTest {
        settingsRepo.setFirstRunSetupCompleted(true)
        settingsRepo.setBackupEnabled(true)
        var isRestricted = false
        val vm = createViewModel(mediaGranted = true, notifGranted = true, batteryExempt = false).apply {
            appBackgroundRestrictedChecker = { isRestricted }
            deviceProfileProvider = {
                com.callvault.app.domain.profile.DeviceProfileManager(dummyContext)
                    .getProfileFor("OnePlus", "OnePlus", "CPH2723", 36)
            }
        }
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        // Initially shows BATTERY_RESTRICTION banner when unconfirmed and 0 worker runs
        assertThat(vm.uiState.value.attentionIssue).isEqualTo(VaultAttentionIssue.BATTERY_RESTRICTION)

        // User launches battery exemption, sets Allow background activity, and returns with isIgnoring=false
        vm.onBatteryExemptionLaunched()
        vm.refreshSystemState()
        assertThat(vm.uiState.value.oemBatteryDialog).isNotNull()
        assertThat(vm.uiState.value.oemBatteryDialog?.deviceName).contains("OnePlus")

        // Confirming persists OEM confirmation and clears the banner permanently across ON_RESUME
        vm.confirmOemBatteryEnabled()
        assertThat(vm.uiState.value.oemBatteryDialog).isNull()
        assertThat(vm.uiState.value.isOemBackgroundConfirmed).isTrue()
        assertThat(vm.uiState.value.attentionIssue).isNull()

        vm.refreshSystemState()
        assertThat(vm.uiState.value.attentionIssue).isNull()

        // If OS later actually restricts background activity, banner returns
        isRestricted = true
        vm.refreshSystemState()
        assertThat(vm.uiState.value.attentionIssue).isEqualTo(VaultAttentionIssue.BATTERY_RESTRICTION)
        assertThat(vm.uiState.value.attentionBanner?.action).isEqualTo(DashboardBannerAction.OPEN_APP_SETTINGS)
    }

    @Test
    fun `retryAllFailedUploads triggers repository retry and schedules upload queue`() = runTest {
        settingsRepo.setFirstRunSetupCompleted(true)
        var enqueueCount = 0
        val fakeUploadRepo = FakeUploadRepo().apply { retryAllCountToReturn = 3 }
        val vm = createViewModel(
            mediaGranted = true,
            notifGranted = true,
            batteryExempt = true,
            uploadRepo = fakeUploadRepo
        ).apply {
            uploadQueueEnqueuer = { enqueueCount++ }
        }
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        vm.retryAllFailedUploads()
        testScheduler.runCurrent()

        assertThat(fakeUploadRepo.retryAllCalls).isEqualTo(1)
        assertThat(enqueueCount).isEqualTo(1)
        assertThat(vm.uiState.value.isRetryingFailed).isFalse()
    }

    @Test
    fun `uiState exposes live activeUpload and recentBackups from UploadRepository`() = runTest {
        settingsRepo.setFirstRunSetupCompleted(true)
        val active = ActiveUploadProgress(
            recordingId = 55L,
            uploadId = "up_55",
            originalFilename = "Call_Live.m4a",
            maskedFilename = "Recording_55.m4a",
            fileSize = 2_000_000L,
            bytesUploaded = 1_300_000L
        )
        val recent = listOf(
            HistoryItemModel(
                recordingId = 54L,
                uploadId = "up_54",
                originalFilename = "Call_Done.m4a",
                maskedFilename = "Recording_54.m4a",
                localUri = "content://audio/54",
                fileSize = 1_500_000L,
                fileFormat = "m4a",
                detectedTimestamp = 1_000_000L,
                uploadStatus = UploadStatus.COMPLETED,
                uploadCompletedAt = 1_010_000L,
                googleDriveFileId = "drv_54",
                retryCount = 0,
                errorMessage = null
            )
        )
        val fakeUploadRepo = FakeUploadRepo().apply {
            activeFlow.value = active
            recentFlow.value = recent
        }
        val vm = createViewModel(
            mediaGranted = true,
            notifGranted = true,
            batteryExempt = true,
            uploadRepo = fakeUploadRepo
        )
        backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        assertThat(vm.uiState.value.activeUpload).isEqualTo(active)
        assertThat(vm.uiState.value.activeUpload?.progressPercent).isEqualTo(65)
        assertThat(vm.uiState.value.recentBackups).isEqualTo(recent)
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()

        override suspend fun setGoogleAccountEmail(email: String?) { _flow.value = _flow.value.copy(googleAccountEmail = email) }
        override suspend fun setBackupEnabled(enabled: Boolean) { _flow.value = _flow.value.copy(backupEnabled = enabled) }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) { _flow.value = _flow.value.copy(wifiOnly = wifiOnly) }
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
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {
            _flow.value = _flow.value.copy(isFirstRunSetupCompleted = completed)
        }
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {
            if (_flow.value.backupFirstEnabledTimestamp == 0L) {
                _flow.value = _flow.value.copy(backupFirstEnabledTimestamp = timestamp)
            }
        }
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {}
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

    private class FakeUploadRepo : UploadRepository {
        val activeFlow = MutableStateFlow<ActiveUploadProgress?>(null)
        val recentFlow = MutableStateFlow<List<HistoryItemModel>>(emptyList())
        var retryAllCalls = 0
        var retryAllCountToReturn = 0

        override suspend fun saveUpload(upload: UploadEntity) {}
        override suspend fun updateUpload(upload: UploadEntity) {}
        override val dashboardCounters: Flow<DashboardCounters> = flowOf(DashboardCounters())
        override val lastBackupTimestamp: Flow<Long?> = flowOf(null)
        override val skippedCount: Flow<Int> = flowOf(0)
        override val activeUploadProgress: Flow<ActiveUploadProgress?> = activeFlow.asStateFlow()
        override val recentCompletedBackups: Flow<List<HistoryItemModel>> = recentFlow.asStateFlow()
        override fun getPagedHistory(filterStatus: UploadStatus?, startDate: Long?, endDate: Long?): Flow<PagingData<HistoryItemModel>> = emptyFlow()
        override fun getPagedSkippedHistory(startDate: Long?, endDate: Long?): Flow<PagingData<HistoryItemModel>> = emptyFlow()
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailedUploads(): Int {
            retryAllCalls++
            return retryAllCountToReturn
        }
        override suspend fun ignoreUpload(uploadId: String) {}
        override suspend fun ignoreRecording(recordingId: Long) {}
        override suspend fun unignoreUpload(uploadId: String) {}
        override suspend fun backUpSkippedRecording(recordingId: Long) {}
        override suspend fun seedFakeData() {}
        override suspend fun clearAll() {}
    }

    private class FakeGoogleAuthManager(initial: AuthState) : GoogleAuthManager {
        private val _state = MutableStateFlow(initial)
        var nextSilentTokenResult: SilentTokenResult = SilentTokenResult.NeedsConsent()
        var nextAuthResult: AuthorizationResult = AuthorizationResult.Cancelled()
        var requestDriveAuthCalls = 0
        override val authState: StateFlow<AuthState> = _state.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult {
            requestDriveAuthCalls++
            return nextAuthResult
        }
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = nextSilentTokenResult
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _state.value = state }
        override suspend fun disconnect(context: Context) { _state.value = AuthState.DISCONNECTED }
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
