package com.callvault.app.domain.scanner

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.DiscoveredRecording
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.domain.source.RecordingSource
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.ContentTriggerTracker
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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.app.Activity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MediaStoreAudioObserverTest {

    private lateinit var context: Context
    private lateinit var fakeSettingsRepo: FakeSettingsRepo
    private lateinit var recordingDao: FakeRecordingDao
    private lateinit var scanCountSource: CountingRecordingSource
    private lateinit var observer: MediaStoreAudioObserver
    private val testDispatcher = StandardTestDispatcher()

    private var registerCalls = 0
    private var unregisterCalls = 0
    private var hasPermission = true

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fakeSettingsRepo = FakeSettingsRepo()
        recordingDao = FakeRecordingDao()
        scanCountSource = CountingRecordingSource()
        registerCalls = 0
        unregisterCalls = 0
        hasPermission = true

        val notifHelper = object : NotificationHelper(context, fakeSettingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
            override fun showUploadStarted() {}
            override fun cancelUploadStarted() {}
            override fun showUploadCompleted(count: Int) {}
            override fun showUploadFailed(message: String) {}
            override fun showAuthRequired() {}
        }
        val uploadDao = FakeUploadDao()
        val mediaSource = MediaStoreRecordingSource(context, DeviceProfileManager(context))
        val safSource = SafRecordingSource(context)
        val folderAccessManager = FolderAccessManager(mediaSource, safSource, fakeSettingsRepo, notifHelper).apply {
            customActiveSource = scanCountSource
        }
        val uploadProcessor = UploadProcessor(
            context = context,
            uploadDao = uploadDao,
            recordingDao = recordingDao,
            driveRepository = FakeDriveRepo(),
            googleAuthManager = FakeAuthManager(),
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper
        )
        val stabilityChecker = StabilityChecker(
            context = context,
            recordingDao = recordingDao,
            uploadDao = uploadDao,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = FakeAuthManager(),
            driveRepository = FakeDriveRepo(),
            uploadProcessor = uploadProcessor
        )
        val scanner = RecordingScanner(folderAccessManager, recordingDao, fakeSettingsRepo, stabilityChecker).apply {
            ioDispatcher = testDispatcher
        }

        observer = MediaStoreAudioObserver(
            context = context,
            recordingScanner = scanner,
            settingsRepository = fakeSettingsRepo
        ).apply {
            ioDispatcher = testDispatcher
            delayProvider = { ms -> delay(ms) }
            permissionChecker = { hasPermission }
            contentResolverRegistrar = { registerCalls++ }
            contentResolverUnregistrar = { unregisterCalls++ }
        }
    }

    @After
    fun tearDown() {
        observer.stopAll()
    }

    @Test
    fun `registers when backup enabled and unregisters cleanly when disabled or stopped`() = runTest(testDispatcher) {
        observer.startObservingSettings()
        runCurrent()

        assertThat(observer.isRegistered).isTrue()
        assertThat(registerCalls).isEqualTo(1)
        assertThat(unregisterCalls).isEqualTo(0)

        // Disabling backup unregisters immediately
        fakeSettingsRepo.setBackupEnabled(false)
        runCurrent()

        assertThat(observer.isRegistered).isFalse()
        assertThat(unregisterCalls).isEqualTo(1)

        // Re-enabling re-registers once
        fakeSettingsRepo.setBackupEnabled(true)
        runCurrent()
        assertThat(observer.isRegistered).isTrue()
        assertThat(registerCalls).isEqualTo(2)

        // Clean teardown unregisters cleanly
        observer.stopAll()
        assertThat(observer.isRegistered).isFalse()
        assertThat(unregisterCalls).isEqualTo(2)
    }

    @Test
    fun `debounces rapid ContentObserver bursts by 1s, triggers scan once, and logs HHmmss`() = runTest(testDispatcher) {
        val baseEpoch = 1_700_000_000_000L
        observer.currentTimeMillisProvider = { baseEpoch + testScheduler.currentTime }
        observer.startObservingSettings()
        runCurrent()

        val debugLogs = mutableListOf<String>()
        val prevPrinter = RedactingLogger.printer
        RedactingLogger.printer = object : RedactingLogger.LogPrinter {
            override fun print(priority: Int, tag: String, message: String, throwable: Throwable?) {
                if (tag == "ContentTrigger") debugLogs.add(message)
            }
        }

        try {
            // Burst of 3 MediaStore updates at 0ms, 400ms, 800ms
            observer.onMediaStoreChanged()
            advanceTimeBy(400L)
            observer.onMediaStoreChanged()
            advanceTimeBy(400L)
            observer.onMediaStoreChanged()

            // Before 1,000ms after last change (at 1,799ms): scan must not run yet
            advanceTimeBy(999L)
            runCurrent()
            assertThat(scanCountSource.scanCount).isEqualTo(0)

            // Cross 1,000ms debounce boundary -> single scan executes
            advanceTimeBy(2L)
            advanceUntilIdle()
            assertThat(scanCountSource.scanCount).isEqualTo(1)
        } finally {
            RedactingLogger.printer = prevPrinter
        }

        assertThat(fakeSettingsRepo.lastTriggerTimestamp).isEqualTo(baseEpoch + 1_800L)
        assertThat(debugLogs).hasSize(1)
        assertThat(debugLogs[0]).matches("""last content-trigger fired at \d{2}:\d{2}:\d{2} \(source=AppContentObserver\)""")
        assertThat(ContentTriggerTracker.formatDebugStatus(fakeSettingsRepo.lastTriggerTimestamp))
            .matches("""last content-trigger fired at \d{2}:\d{2}:\d{2}""")
    }

    @Test
    fun `unregister cancels pending debounced scan cleanly`() = runTest(testDispatcher) {
        observer.startObservingSettings()
        runCurrent()

        observer.onMediaStoreChanged()
        advanceTimeBy(500L)
        observer.unregister()
        advanceTimeBy(2_000L)
        advanceUntilIdle()

        assertThat(observer.isRegistered).isFalse()
        assertThat(scanCountSource.scanCount).isEqualTo(0)
    }

    private class CountingRecordingSource : RecordingSource {
        var scanCount = 0
        override fun isAccessible(): AccessState = AccessState.OK
        override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
        override suspend fun scan(): List<DiscoveredRecording> = scan(FolderConfig(), 0L)
        override suspend fun scan(sinceTimestamp: Long): List<DiscoveredRecording> = scan(FolderConfig(), sinceTimestamp)
        override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> {
            scanCount++
            return emptyList()
        }
        override suspend fun testAccess(limit: Int): List<DiscoveredRecording> = emptyList()
        override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = emptyList()
    }

    private class FakeSettingsRepo : SettingsRepository {
        var lastTriggerTimestamp: Long = 0L
        private val _flow = MutableStateFlow(
            AppSettings(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupFirstEnabledTimestamp = 1L
            )
        )
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) { _flow.value = _flow.value.copy(backupEnabled = enabled) }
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
        override suspend fun setLastScanTimestamp(timestamp: Long) { _flow.value = _flow.value.copy(lastScanTimestamp = timestamp) }
        override suspend fun setLastContentTriggerTimestamp(timestamp: Long) {
            lastTriggerTimestamp = timestamp
            _flow.value = _flow.value.copy(lastContentTriggerTimestamp = timestamp)
        }
        override suspend fun setGoogleWebClientId(id: String?) {}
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

    private class FakeAuthManager : GoogleAuthManager {
        private val _state = MutableStateFlow(AuthState.CONNECTED)
        override val authState: StateFlow<AuthState> = _state.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult =
            AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = SilentTokenResult.Token("tok")
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _state.value = state }
        override suspend fun disconnect(context: Context) {}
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
