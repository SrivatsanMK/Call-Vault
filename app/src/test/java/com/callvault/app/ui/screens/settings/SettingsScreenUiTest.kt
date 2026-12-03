package com.callvault.app.ui.screens.settings

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.repository.SettingsRepositoryImpl
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProviderImpl
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.usecase.EnableBackupUseCase
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.util.NotificationHelper
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-xxhdpi")
class SettingsScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `backup card shows Upload over options with fresh-install defaults and enforces mutual exclusivity`() {
        var latestWifiOnly = AppSettings().wifiOnly
        assertThat(latestWifiOnly).isFalse()

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                var wifiOnly by remember { mutableStateOf(AppSettings().wifiOnly) }
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    SettingsBackupCard(
                        isDriveConnected = true,
                        isFolderSelected = true,
                        folderAccessState = AccessState.OK,
                        backupEnabled = true,
                        wifiOnly = wifiOnly,
                        backupExistingRecordings = false,
                        olderRecordingsCount = 0,
                        retryingCount = null,
                        onAutomaticBackupChange = {},
                        onWifiOnlyChange = { newValue ->
                            wifiOnly = newValue
                            latestWifiOnly = newValue
                        },
                        onBackupExistingChange = {},
                        onRetryFailedUploads = {}
                    )
                }
            }
        }

        // Caption & exact descriptions are displayed
        composeRule.onNodeWithText("Upload over").assertIsDisplayed()
        composeRule.onNodeWithText("Back up as soon as the recording is ready. May use your mobile data.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Pause uploads on mobile data.")
            .assertIsDisplayed()

        val mobileAndWifiNode = composeRule.onNodeWithText("Mobile data & Wi-Fi").assertIsDisplayed()
        val wifiOnlyNode = composeRule.onNodeWithText("Wi-Fi only").assertIsDisplayed()

        // Default state: Mobile data & Wi-Fi ON, Wi-Fi only OFF
        mobileAndWifiNode.assertIsOn()
        wifiOnlyNode.assertIsOff()

        // 1. Turning Wi-Fi only ON turns Mobile data & Wi-Fi OFF
        wifiOnlyNode.performClick()
        composeRule.waitForIdle()
        wifiOnlyNode.assertIsOn()
        mobileAndWifiNode.assertIsOff()
        assertThat(latestWifiOnly).isTrue()

        // 2. Turning active Wi-Fi only OFF turns Mobile data & Wi-Fi ON
        wifiOnlyNode.performClick()
        composeRule.waitForIdle()
        wifiOnlyNode.assertIsOff()
        mobileAndWifiNode.assertIsOn()
        assertThat(latestWifiOnly).isFalse()

        // 3. Turning active Mobile data & Wi-Fi OFF turns Wi-Fi only ON
        mobileAndWifiNode.performClick()
        composeRule.waitForIdle()
        mobileAndWifiNode.assertIsOff()
        wifiOnlyNode.assertIsOn()
        assertThat(latestWifiOnly).isTrue()

        // 4. Turning inactive Mobile data & Wi-Fi ON turns Wi-Fi only OFF
        mobileAndWifiNode.performClick()
        composeRule.waitForIdle()
        mobileAndWifiNode.assertIsOn()
        wifiOnlyNode.assertIsOff()
        assertThat(latestWifiOnly).isFalse()
    }

    @Test
    fun `backup card existing recordings toggle shows default, count, scanning, and included descriptions`() {
        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                var backupExisting by remember { mutableStateOf(false) }
                var backfillInProgress by remember { mutableStateOf(false) }
                var olderCount by remember { mutableStateOf(0) }
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    SettingsBackupCard(
                        isDriveConnected = true,
                        isFolderSelected = true,
                        folderAccessState = AccessState.OK,
                        backupEnabled = true,
                        wifiOnly = false,
                        backupExistingRecordings = backupExisting,
                        olderRecordingsCount = olderCount,
                        isBackfillInProgress = backfillInProgress,
                        retryingCount = null,
                        onAutomaticBackupChange = {},
                        onWifiOnlyChange = {},
                        onBackupExistingChange = {
                            backupExisting = it
                            backfillInProgress = it
                        },
                        onRetryFailedUploads = {}
                    )
                }
            }
        }

        val toggleNode = composeRule.onNodeWithText("Back up existing recordings").assertIsDisplayed()
        toggleNode.assertIsOff()
        composeRule.onNodeWithText("Only recordings detected after setup will be uploaded")
            .assertIsDisplayed()

        toggleNode.performClick()
        composeRule.waitForIdle()
        toggleNode.assertIsOn()
        composeRule.onNodeWithText("Scanning and queuing existing recordings in background…")
            .assertIsDisplayed()
    }

    @Test
    fun `settings screen toggles update SettingsRepositoryImpl wifi_only key and WorkManager constraints`() = runTest {
        val (dummyContext, settingsRepo, viewModel) = createTestHarness()
        val wm = WorkManager.getInstance(dummyContext)

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                SettingsScreen(
                    onNavigateToTroubleshooting = {},
                    onNavigateToConnectDrive = {},
                    onNavigateToFolderSelect = {},
                    viewModel = viewModel
                )
            }
        }
        composeRule.waitForIdle()

        val mobileAndWifiNode = composeRule.onNodeWithText("Mobile data & Wi-Fi")
        val wifiOnlyNode = composeRule.onNodeWithText("Wi-Fi only")

        mobileAndWifiNode.assertIsOn()
        wifiOnlyNode.assertIsOff()
        assertThat(settingsRepo.settings.first().wifiOnly).isFalse()

        // Tap Wi-Fi only -> turns ON, Mobile data & Wi-Fi turns OFF, WorkManager gets UNMETERED
        wifiOnlyNode.performClick()
        composeRule.waitForIdle()
        assertThat(settingsRepo.settings.first().wifiOnly).isTrue()
        wifiOnlyNode.assertIsOn()
        mobileAndWifiNode.assertIsOff()
        val wifiInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(wifiInfos).hasSize(1)
        assertThat(wifiInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)

        // Tap active Wi-Fi only -> turns OFF, Mobile data & Wi-Fi turns ON, WorkManager gets CONNECTED
        wifiOnlyNode.performClick()
        composeRule.waitForIdle()
        assertThat(settingsRepo.settings.first().wifiOnly).isFalse()
        wifiOnlyNode.assertIsOff()
        mobileAndWifiNode.assertIsOn()
        val mobileInfos = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_UPLOAD).get()
        assertThat(mobileInfos).hasSize(1)
        assertThat(mobileInfos[0].constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
    }

    @Test
    fun `privacy policy row opens live hosted URL and falls back to summary dialog if no browser exists`() {
        val expectedUrl = "https://srivatsanmk.github.io/Call-Vault/privacy.html"
        val (dummyContext, _, viewModel) = createTestHarness()
        assertThat(dummyContext.getString(com.callvault.app.R.string.settings_privacy_policy_url))
            .isEqualTo(expectedUrl)

        val launchedIntents = mutableListOf<Intent>()
        var failIntentLaunch = false
        val spyContext = object : ContextWrapper(dummyContext) {
            override fun startActivity(intent: Intent) {
                if (failIntentLaunch) {
                    throw ActivityNotFoundException("No browser installed")
                }
                launchedIntents.add(intent)
            }
        }

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                CompositionLocalProvider(LocalContext provides spyContext) {
                    SettingsScreen(
                        onNavigateToTroubleshooting = {},
                        onNavigateToConnectDrive = {},
                        onNavigateToFolderSelect = {},
                        viewModel = viewModel
                    )
                }
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Privacy Policy"))
        composeRule.onNodeWithText("Privacy Policy").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertThat(launchedIntents).hasSize(1)
        val viewIntent = launchedIntents.single()
        assertThat(viewIntent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(viewIntent.data).isEqualTo(expectedUrl.toUri())

        // Verify fallback dialog when no activity handles Intent.ACTION_VIEW
        failIntentLaunch = true
        composeRule.onNodeWithText("Privacy Policy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("OK").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("OK").assertDoesNotExist()
    }

    @Test
    fun `contact support row opens mailto intent for updated support email`() {
        val expectedEmail = "srivatsanmk2004@gmail.com"
        val (dummyContext, _, viewModel) = createTestHarness()
        assertThat(dummyContext.getString(com.callvault.app.R.string.settings_support_email))
            .isEqualTo(expectedEmail)

        val launchedIntents = mutableListOf<Intent>()
        val spyContext = object : ContextWrapper(dummyContext) {
            override fun startActivity(intent: Intent) {
                launchedIntents.add(intent)
            }
        }

        composeRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                CompositionLocalProvider(LocalContext provides spyContext) {
                    SettingsScreen(
                        onNavigateToTroubleshooting = {},
                        onNavigateToConnectDrive = {},
                        onNavigateToFolderSelect = {},
                        viewModel = viewModel
                    )
                }
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Contact Support"))
        composeRule.onNodeWithText("Contact Support").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertThat(launchedIntents).hasSize(1)
        val mailIntent = launchedIntents.single()
        assertThat(mailIntent.action).isEqualTo(Intent.ACTION_SENDTO)
        assertThat(mailIntent.data?.scheme).isEqualTo("mailto")
        assertThat(mailIntent.data?.schemeSpecificPart).startsWith("$expectedEmail?subject=")
    }

    private fun createTestHarness(): Triple<Context, SettingsRepositoryImpl, SettingsViewModel> {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val dummyContext = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
            override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply { uid = 1000 }
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                PackageManager.PERMISSION_GRANTED
            override fun getSystemService(name: String): Any? = baseContext.getSystemService(name)
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            dummyContext,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )

        val dataStore = object : DataStore<Preferences> {
            private val state = MutableStateFlow(emptyPreferences())
            override val data: Flow<Preferences> = state
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                val updated = transform(state.value)
                state.value = updated
                return updated
            }
        }
        val settingsRepo = SettingsRepositoryImpl(dataStore).apply {
            runBlockingSetBackupEnabled(true)
        }
        val recordingDao = FakeRecordingDao()
        val uploadDao = FakeUploadDao()
        val notifHelper = object : NotificationHelper(dummyContext, settingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
        }
        val profileManager = DeviceProfileManager(dummyContext)
        val folderAccessManager = FolderAccessManager(
            MediaStoreRecordingSource(dummyContext, profileManager),
            SafRecordingSource(dummyContext),
            settingsRepo,
            notifHelper
        )
        val authManager = FakeGoogleAuthManager()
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
        val viewModel = SettingsViewModel(
            context = dummyContext,
            settingsRepository = settingsRepo,
            uploadRepository = FakeUploadRepo(),
            recordingDao = recordingDao,
            recordingScanner = RecordingScanner(folderAccessManager, recordingDao, settingsRepo, stabilityChecker),
            googleAuthManager = authManager,
            folderAccessManager = folderAccessManager,
            enableBackupUseCase = EnableBackupUseCase(settingsRepo),
            googleClientConfigProvider = GoogleClientConfigProviderImpl(settingsRepo, buildDefaultClientId = ""),
            retryScheduler = RetryScheduler(dummyContext, uploadDao, settingsRepo)
        )
        return Triple(dummyContext, settingsRepo, viewModel)
    }

    private fun SettingsRepositoryImpl.runBlockingSetBackupEnabled(enabled: Boolean) {
        kotlinx.coroutines.runBlocking { setBackupEnabled(enabled) }
    }

    private class FakeUploadRepo : UploadRepository {
        override suspend fun saveUpload(upload: UploadEntity) {}
        override suspend fun updateUpload(upload: UploadEntity) {}
        override val dashboardCounters: Flow<DashboardCounters> = flowOf(DashboardCounters())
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
        override suspend fun seedFakeData() {}
        override suspend fun clearAll() {}
    }

    private class FakeGoogleAuthManager : GoogleAuthManager {
        private val _state = MutableStateFlow(AuthState.DISCONNECTED)
        override val authState: StateFlow<AuthState> = _state.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult = AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = SilentTokenResult.NeedsConsent()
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
