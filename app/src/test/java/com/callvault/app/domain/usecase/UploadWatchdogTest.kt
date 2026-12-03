package com.callvault.app.domain.usecase

import android.app.Activity
import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.CallVaultDatabase
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
class UploadWatchdogTest {

    private val baseTime = 1_700_000_000_000L
    private var fakeNow = baseTime

    private lateinit var context: Context
    private lateinit var db: CallVaultDatabase
    private lateinit var settingsRepo: FakeSettingsRepo
    private lateinit var authManager: FakeAuthManager
    private lateinit var uploadProcessor: UploadProcessor
    private lateinit var watchdog: UploadWatchdog

    private var networkConnected = true
    private var networkMetered = false
    private var kickCount = 0
    private val loggedEvents = mutableListOf<LoggedEvent>()

    private data class LoggedEvent(
        val stage: PipelineStage,
        val result: PipelineResult,
        val reasonCode: PipelineReasonCode,
        val recordingId: Long?,
        val details: String?
    )

    @Before
    fun setUp() {
        fakeNow = baseTime
        networkConnected = true
        networkMetered = false
        kickCount = 0
        loggedEvents.clear()

        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, CallVaultDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsRepo = FakeSettingsRepo(
            AppSettings(
                googleAccountEmail = "user@example.com",
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                wifiOnly = false
            )
        )
        authManager = FakeAuthManager(AuthState.CONNECTED)
        val notifHelper = object : NotificationHelper(context, settingsRepo) {
            override fun createNotificationChannels() {}
            override fun showNewRecordingDetected(count: Int) {}
            override fun showUploadStarted() {}
            override fun cancelUploadStarted() {}
            override fun showUploadCompleted(count: Int) {}
            override fun showUploadFailed(message: String) {}
            override fun showAuthRequired() {}
        }
        val logger = object : PipelineEventLogger {
            override suspend fun log(
                stage: PipelineStage,
                result: PipelineResult,
                reasonCode: PipelineReasonCode,
                recordingId: Long?,
                details: String?
            ) {
                loggedEvents.add(LoggedEvent(stage, result, reasonCode, recordingId, details))
            }
        }
        uploadProcessor = UploadProcessor(
            context = context,
            uploadDao = db.uploadDao(),
            recordingDao = db.recordingDao(),
            driveRepository = FakeDriveRepo(),
            googleAuthManager = authManager,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper,
            pipelineEventLogger = logger
        ).apply {
            currentTimeMillisProvider = { fakeNow }
            networkConnectedProvider = { networkConnected }
            networkMeteredProvider = { networkMetered }
        }
        watchdog = UploadWatchdog(
            context = context,
            uploadDao = db.uploadDao(),
            recordingDao = db.recordingDao(),
            settingsRepository = settingsRepo,
            googleAuthManager = authManager,
            uploadProcessor = uploadProcessor,
            pipelineEventLogger = logger
        ).apply {
            currentTimeMillisProvider = { fakeNow }
            scheduleExpeditedUploadOverride = { kickCount++ }
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `kicks expedited upload and logs WATCHDOG_KICK when READY WAITING item eligible over 3 minutes`() = runTest {
        val recId = seedReadyRecordingWithUpload(
            sourceKey = "ms_1",
            status = UploadStatus.WAITING,
            enqueuedAt = baseTime - 3L * 60_000L - 1_000L
        )

        val kicked = watchdog.checkAndKickIfStalled()

        assertThat(kicked).isTrue()
        assertThat(kickCount).isEqualTo(1)
        assertThat(settingsRepo.settings.first().lastUploadRunTimestamp).isEqualTo(fakeNow)
        val event = loggedEvents.single()
        assertThat(event.reasonCode).isEqualTo(PipelineReasonCode.WATCHDOG_KICK)
        assertThat(event.recordingId).isEqualTo(recId)
    }

    @Test
    fun `kicks expedited upload when RETRY_PENDING item is due over 3 minutes ago`() = runTest {
        val recId = seedReadyRecordingWithUpload(
            sourceKey = "ms_2",
            status = UploadStatus.RETRY_PENDING,
            enqueuedAt = baseTime - 10L * 60_000L,
            nextRetryAt = baseTime - 3L * 60_000L - 5_000L
        )

        val kicked = watchdog.checkAndKickIfStalled()

        assertThat(kicked).isTrue()
        assertThat(kickCount).isEqualTo(1)
        assertThat(loggedEvents.single().reasonCode).isEqualTo(PipelineReasonCode.WATCHDOG_KICK)
        assertThat(loggedEvents.single().recordingId).isEqualTo(recId)
    }

    @Test
    fun `detects older stalled RETRY_PENDING item even when newer WAITING item sits ahead in queue`() = runTest {
        val olderRecId = seedReadyRecordingWithUpload(
            sourceKey = "ms_old_stalled",
            status = UploadStatus.RETRY_PENDING,
            enqueuedAt = baseTime - 20L * 60_000L,
            nextRetryAt = baseTime - 10L * 60_000L
        )
        // Newly queued item has retryCount=0 so getNextPendingUpload returns it first
        seedReadyRecordingWithUpload(
            sourceKey = "ms_brand_new",
            status = UploadStatus.WAITING,
            enqueuedAt = baseTime - 5_000L
        )

        val kicked = watchdog.checkAndKickIfStalled()

        assertThat(kicked).isTrue()
        assertThat(kickCount).isEqualTo(1)
        assertThat(loggedEvents.single().recordingId).isEqualTo(olderRecId)
    }

    @Test
    fun `does not kick when eligible age is 3 minutes or less or recent upload run occurred`() = runTest {
        // Eligible only 3 minutes exact -> NOT > 3 min
        seedReadyRecordingWithUpload(
            sourceKey = "ms_3",
            status = UploadStatus.WAITING,
            enqueuedAt = baseTime - 3L * 60_000L
        )
        assertThat(watchdog.checkAndKickIfStalled()).isFalse()

        // Move forward 10s (eligible > 3m), but an upload ran 2 minutes ago -> do not kick
        fakeNow += 10_000L
        settingsRepo.setLastUploadRunTimestamp(fakeNow - 2L * 60_000L)
        assertThat(watchdog.checkAndKickIfStalled()).isFalse()
        assertThat(kickCount).isEqualTo(0)
        assertThat(loggedEvents).isEmpty()
    }

    @Test
    fun `does not kick when auth is EXPIRED or network constraint unmet`() = runTest {
        seedReadyRecordingWithUpload(
            sourceKey = "ms_4",
            status = UploadStatus.WAITING,
            enqueuedAt = baseTime - 5L * 60_000L
        )

        authManager.setAuthState(AuthState.EXPIRED)
        assertThat(watchdog.checkAndKickIfStalled()).isFalse()

        authManager.setAuthState(AuthState.CONNECTED)
        networkConnected = false
        assertThat(watchdog.checkAndKickIfStalled()).isFalse()

        // Wi-Fi only on metered network -> unmet
        networkConnected = true
        networkMetered = true
        settingsRepo.setWifiOnly(true)
        assertThat(watchdog.checkAndKickIfStalled()).isFalse()

        assertThat(kickCount).isEqualTo(0)
        assertThat(loggedEvents).isEmpty()
    }

    private suspend fun seedReadyRecordingWithUpload(
        sourceKey: String,
        status: UploadStatus,
        enqueuedAt: Long,
        nextRetryAt: Long? = null
    ): Long {
        val recId = db.recordingDao().insertIgnore(
            RecordingEntity(
                originalFilename = "$sourceKey.m4a",
                localFileReference = "content://audio/$sourceKey",
                fileSize = 2048L,
                fileFormat = "m4a",
                detectedTimestamp = enqueuedAt,
                fileStatus = FileStatus.READY,
                checksum = "sha_$sourceKey",
                sourceType = SourceType.MEDIASTORE,
                sourceKey = sourceKey,
                detectedAt = enqueuedAt,
                readyAt = enqueuedAt
            )
        )
        db.uploadDao().insertIgnore(
            UploadEntity(
                uploadId = "upload_$sourceKey",
                recordingId = recId,
                uploadStatus = status,
                uploadEnqueuedAt = enqueuedAt,
                nextRetryAt = nextRetryAt,
                retryCount = if (status == UploadStatus.RETRY_PENDING) 1 else 0
            )
        )
        return recId
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) { _flow.value = _flow.value.copy(googleAccountEmail = email) }
        override suspend fun setBackupEnabled(enabled: Boolean) { _flow.value = _flow.value.copy(backupEnabled = enabled) }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) { _flow.value = _flow.value.copy(selectedFolderUri = uri) }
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
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {}
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setLastUploadRunTimestamp(timestamp: Long) {
            _flow.value = _flow.value.copy(lastUploadRunTimestamp = timestamp)
        }
        override suspend fun setGoogleWebClientId(id: String?) {}
    }

    private class FakeAuthManager(initial: AuthState) : GoogleAuthManager {
        private val _state = MutableStateFlow(initial)
        override val authState: StateFlow<AuthState> = _state.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity) = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String) =
            AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context) = SilentTokenResult.Token("tok")
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _state.value = state }
        override suspend fun disconnect(context: Context) { _state.value = AuthState.DISCONNECTED }
    }

    private class FakeDriveRepo : DriveRepository {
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
        ) = Result.success(DriveUploadResult("drive_1", filename, fileSize))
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
}
