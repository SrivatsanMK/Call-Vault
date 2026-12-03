package com.callvault.app.domain.usecase

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import com.callvault.app.data.local.CallVaultDatabase
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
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
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.DiscoveredRecording
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.domain.source.RecordingSource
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PendingTooLongDetectorTest {

    private val baseTime = 1_700_000_000_000L
    private var fakeNow = baseTime

    private lateinit var context: Application
    private lateinit var db: CallVaultDatabase
    private lateinit var settingsRepo: FakeSettingsRepo
    private lateinit var authManager: FakeAuthManager
    private lateinit var fakeSource: FakeSource
    private lateinit var folderAccessManager: FolderAccessManager
    private lateinit var notifHelper: NotificationHelper
    private lateinit var uploadProcessor: UploadProcessor
    private lateinit var detector: PendingTooLongDetector

    private var networkConnected = true
    private var networkMetered = false
    private val kickedPolicies = mutableListOf<ExistingWorkPolicy>()
    private val loggedReasons = mutableListOf<PipelineReasonCode>()

    @Before
    fun setUp() {
        fakeNow = baseTime
        networkConnected = true
        networkMetered = false
        kickedPolicies.clear()
        loggedReasons.clear()

        context = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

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
        fakeSource = FakeSource()
        notifHelper = NotificationHelper(context, settingsRepo)
        val deviceProfileManager = DeviceProfileManager(context)
        folderAccessManager = FolderAccessManager(
            mediaStoreSource = MediaStoreRecordingSource(context, deviceProfileManager),
            safSource = SafRecordingSource(context),
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper
        ).apply {
            customActiveSource = fakeSource
            updateAccessState(AccessState.OK, backupEnabled = true)
        }
        val logger = object : PipelineEventLogger {
            override suspend fun log(
                stage: PipelineStage,
                result: PipelineResult,
                reasonCode: PipelineReasonCode,
                recordingId: Long?,
                details: String?
            ) {
                loggedReasons.add(reasonCode)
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
        detector = PendingTooLongDetector(
            context = context,
            pipelineEventDao = db.pipelineEventDao(),
            settingsRepository = settingsRepo,
            googleAuthManager = authManager,
            folderAccessManager = folderAccessManager,
            uploadProcessor = uploadProcessor,
            notificationHelper = notifHelper,
            pipelineEventLogger = logger
        ).apply {
            currentTimeMillisProvider = { fakeNow }
            scheduleExpeditedUploadOverride = { policy -> kickedPolicies.add(policy) }
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `does not kick or notify when READY recording has waited 15 minutes or less`() = runTest {
        seedReadyUpload("ms_recent", baseTime - 15L * 60_000L)

        val outcome = detector.checkAndRecover()

        assertThat(outcome.pendingTooLongDetected).isFalse()
        assertThat(outcome.forcedExpeditedUpload).isFalse()
        assertThat(outcome.showedNotification).isFalse()
        assertThat(kickedPolicies).isEmpty()
        assertThat(postedPendingTooLongNotification()).isNull()
    }

    @Test
    fun `forces expedited upload on over-15-minute stall and shows single generic notification linking to diagnostics after 2 more reconciliations`() = runTest {
        val secretFilename = "Call_Alice_+15559876543.m4a"
        seedReadyUpload("ms_stalled", baseTime - 16L * 60_000L, filename = secretFilename)

        // Reconciliation #1 (initial detection): forces expedited upload, no notification yet
        val first = detector.checkAndRecover()
        assertThat(first.pendingTooLongDetected).isTrue()
        assertThat(first.forcedExpeditedUpload).isTrue()
        assertThat(first.showedNotification).isFalse()
        assertThat(first.consecutiveStallCount).isEqualTo(1)
        assertThat(kickedPolicies).containsExactly(ExistingWorkPolicy.REPLACE)
        assertThat(postedPendingTooLongNotification()).isNull()

        // Reconciliation #2 (1st follow-up): forces expedited upload again, still no notification
        fakeNow += 30L * 60_000L
        val second = detector.checkAndRecover()
        assertThat(second.forcedExpeditedUpload).isTrue()
        assertThat(second.showedNotification).isFalse()
        assertThat(second.consecutiveStallCount).isEqualTo(2)
        assertThat(postedPendingTooLongNotification()).isNull()

        // Reconciliation #3 (2nd follow-up = "still blocked after 2 more reconciliations"): posts ONE notification
        fakeNow += 30L * 60_000L
        val third = detector.checkAndRecover()
        assertThat(third.forcedExpeditedUpload).isTrue()
        assertThat(third.showedNotification).isTrue()
        assertThat(third.consecutiveStallCount).isEqualTo(3)
        assertThat(loggedReasons).contains(PipelineReasonCode.PENDING_TOO_LONG_NOTIFY)

        val notif = postedPendingTooLongNotification()
        assertThat(notif).isNotNull()
        val extras = notif!!.extras
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        assertThat(text).isEqualTo("Some recordings are waiting to upload. Tap to see why.")
        assertThat(text).doesNotContain(secretFilename)
        assertThat(text).doesNotContain("Alice")

        // Verify notification intent links to Troubleshooting > Why isn't my recording uploaded?
        val pendingIntent = notif.contentIntent
        assertThat(pendingIntent).isNotNull()
        val launchedIntent: Intent = Shadows.shadowOf(pendingIntent).savedIntent
        assertThat(launchedIntent.getStringExtra(NotificationHelper.EXTRA_NAVIGATE_TO))
            .isEqualTo(NotificationHelper.DEST_PIPELINE_DIAGNOSTICS)

        // Reconciliation #4 while still stalled: forces upload, must NOT re-post a second notification
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NotificationHelper.NOTIFICATION_ID_PENDING_TOO_LONG)
        fakeNow += 30L * 60_000L
        val fourth = detector.checkAndRecover()
        assertThat(fourth.forcedExpeditedUpload).isTrue()
        assertThat(fourth.showedNotification).isFalse()
        assertThat(postedPendingTooLongNotification()).isNull()
        assertThat(settingsRepo.settings.first().pendingTooLongNotified).isTrue()
    }

    @Test
    fun `resets streak and notification latch once queue drains`() = runTest {
        val uploadId = seedReadyUpload("ms_recover", baseTime - 20L * 60_000L)
        repeat(3) {
            fakeNow += 15L * 60_000L
            detector.checkAndRecover()
        }
        assertThat(settingsRepo.settings.first().pendingTooLongNotified).isTrue()
        assertThat(postedPendingTooLongNotification()).isNotNull()

        // Mark completed
        db.uploadDao().markCompleted(uploadId, "drive_1", fakeNow)
        val afterClear = detector.checkAndRecover()
        assertThat(afterClear.pendingTooLongDetected).isFalse()
        assertThat(settingsRepo.settings.first().pendingTooLongStallStreak).isEqualTo(0)
        assertThat(settingsRepo.settings.first().pendingTooLongNotified).isFalse()
        assertThat(postedPendingTooLongNotification()).isNull()
    }

    @Test
    fun `resets streak and skips kicking when network, auth, or folder access is unmet`() = runTest {
        seedReadyUpload("ms_wifi", baseTime - 25L * 60_000L)
        detector.checkAndRecover()
        assertThat(settingsRepo.settings.first().pendingTooLongStallStreak).isEqualTo(1)

        // Now Wi-Fi only unmet
        settingsRepo.setWifiOnly(true)
        networkMetered = true
        val blockedWifi = detector.checkAndRecover()
        assertThat(blockedWifi.pendingTooLongDetected).isFalse()
        assertThat(blockedWifi.forcedExpeditedUpload).isFalse()
        assertThat(settingsRepo.settings.first().pendingTooLongStallStreak).isEqualTo(0)

        // Restore Wi-Fi, revoke auth
        networkMetered = false
        authManager.setAuthState(AuthState.EXPIRED)
        assertThat(detector.checkAndRecover().forcedExpeditedUpload).isFalse()

        // Restore auth, revoke folder access
        authManager.setAuthState(AuthState.CONNECTED)
        fakeSource.accessState = AccessState.PERMISSION_REVOKED
        assertThat(detector.checkAndRecover().forcedExpeditedUpload).isFalse()
    }

    @Test
    fun `resets streak and suppresses pending-too-long alert while uploadProcessor has active uploads`() = runTest {
        seedReadyUpload("ms_backlog", baseTime - 25L * 60_000L)

        // Cycle 1: stalled while idle -> streak becomes 1
        val first = detector.checkAndRecover()
        assertThat(first.forcedExpeditedUpload).isTrue()
        assertThat(settingsRepo.settings.first().pendingTooLongStallStreak).isEqualTo(1)

        // Now an upload from the large backfill queue is actively uploading
        uploadProcessor.setActiveUploadForTest("active_upload_1", true)
        fakeNow += 30L * 60_000L
        val whileUploading = detector.checkAndRecover()
        assertThat(whileUploading.pendingTooLongDetected).isFalse()
        assertThat(whileUploading.forcedExpeditedUpload).isFalse()
        assertThat(whileUploading.showedNotification).isFalse()
        assertThat(settingsRepo.settings.first().pendingTooLongStallStreak).isEqualTo(0)
        assertThat(postedPendingTooLongNotification()).isNull()

        uploadProcessor.setActiveUploadForTest("active_upload_1", false)
    }

    private suspend fun seedReadyUpload(
        sourceKey: String,
        enqueuedAt: Long,
        filename: String = "$sourceKey.m4a"
    ): String {
        val recId = db.recordingDao().insertIgnore(
            RecordingEntity(
                originalFilename = filename,
                localFileReference = "content://audio/$sourceKey",
                fileSize = 24_576L,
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
        val uploadId = "up_$sourceKey"
        db.uploadDao().insertIgnore(
            UploadEntity(
                uploadId = uploadId,
                recordingId = recId,
                uploadStatus = UploadStatus.WAITING,
                uploadEnqueuedAt = enqueuedAt
            )
        )
        return uploadId
    }

    private fun postedPendingTooLongNotification(): Notification? {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return Shadows.shadowOf(nm).getNotification(NotificationHelper.NOTIFICATION_ID_PENDING_TOO_LONG)
    }

    private class FakeSource : RecordingSource {
        var accessState: AccessState = AccessState.OK
        override fun isAccessible(): AccessState = accessState
        override fun isAccessible(config: FolderConfig): AccessState = accessState
        override suspend fun scan(): List<DiscoveredRecording> = emptyList()
        override suspend fun scan(sinceTimestamp: Long): List<DiscoveredRecording> = emptyList()
        override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = emptyList()
        override suspend fun testAccess(limit: Int): List<DiscoveredRecording> = emptyList()
        override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = emptyList()
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) {}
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
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {}
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun updatePendingTooLongMonitorState(stallStreak: Int, notified: Boolean) {
            _flow.value = _flow.value.copy(
                pendingTooLongStallStreak = stallStreak,
                pendingTooLongNotified = notified
            )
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
        override suspend fun disconnect(context: Context) {}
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
