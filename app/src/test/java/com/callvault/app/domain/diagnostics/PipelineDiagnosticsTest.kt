package com.callvault.app.domain.diagnostics

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import com.callvault.app.data.local.CallVaultDatabase
import com.callvault.app.data.local.dao.PendingQueueCandidate
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.repository.PipelineDiagnosticsRepository
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.auth.AuthFailureCategory
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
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
import java.io.IOException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PipelineDiagnosticsTest {

    private lateinit var context: Context
    private lateinit var db: CallVaultDatabase
    private lateinit var settingsRepo: FakeSettingsRepo
    private lateinit var authManager: FakeAuthManager
    private lateinit var folderAccessManager: FolderAccessManager
    private lateinit var repository: PipelineDiagnosticsRepository
    private var fakeNowMillis = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, CallVaultDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsRepo = FakeSettingsRepo(
            AppSettings(
                googleAccountEmail = "private.user@gmail.com",
                backupEnabled = true,
                selectedFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ACalls",
                selectedFolderDisplayName = "Calls",
                wifiOnly = true,
                backupFirstEnabledTimestamp = 1_699_990_000_000L
            )
        )
        authManager = FakeAuthManager()
        val notifHelper = NotificationHelper(context, settingsRepo)
        folderAccessManager = FolderAccessManager(
            mediaStoreSource = MediaStoreRecordingSource(context, DeviceProfileManager(context)),
            safSource = SafRecordingSource(context),
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper
        )
        folderAccessManager.updateAccessState(AccessState.OK)

        repository = PipelineDiagnosticsRepository(
            context = context,
            pipelineEventDao = db.pipelineEventDao(),
            settingsRepository = settingsRepo,
            googleAuthManager = authManager,
            folderAccessManager = folderAccessManager
        ).apply {
            currentTimeMillisProvider = { fakeNowMillis }
            networkStateProvider = { PipelineNetworkState.METERED }
            mediaPermissionProvider = { true }
            forceStopEvaluatorOverride = { _, _, _ -> ForceStopAssessment() }
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `logging sanitizes sensitive filenames, URIs, emails, and tokens before storing`() = runTest {
        repository.log(
            stage = PipelineStage.UPLOAD,
            result = PipelineResult.FAILED,
            reasonCode = PipelineReasonCode.UPLOAD_FAILED,
            recordingId = 42L,
            details = "File Call_Secret_+15551234567.m4a at content://media/external/audio/media/42 for user@example.com token=ya29.a0SecretTokenValue"
        )

        val stored = db.pipelineEventDao().getRecentEventsSync(10)
        assertThat(stored).hasSize(1)
        val row = stored.first()
        assertThat(row.recordingId).isEqualTo(42L)
        assertThat(row.reasonCode).isEqualTo("UPLOAD_FAILED")
        assertThat(row.details).doesNotContain("Call_Secret")
        assertThat(row.details).doesNotContain("content://")
        assertThat(row.details).doesNotContain("user@example.com")
        assertThat(row.details).doesNotContain("ya29.a0SecretTokenValue")
        assertThat(row.details).doesNotContain("5551234567")
    }

    @Test
    fun `auto-pruning removes events older than 7 days and caps rows at 2000`() = runTest {
        val base = 1_700_000_000_000L
        fakeNowMillis = base - TimeUnit.DAYS.toMillis(8)
        repository.log(
            stage = PipelineStage.TRIGGER,
            result = PipelineResult.OK,
            reasonCode = PipelineReasonCode.TRIGGER_FIRED,
            details = "stale_event"
        )

        fakeNowMillis = base
        repository.log(
            stage = PipelineStage.SCAN,
            result = PipelineResult.OK,
            reasonCode = PipelineReasonCode.SCAN_STARTED,
            details = "fresh_event"
        )

        val afterAgePrune = db.pipelineEventDao().getRecentEventsSync(50)
        assertThat(afterAgePrune.map { it.details }).containsExactly("fresh_event")

        // Insert 2,040 fresh events directly within 7 days + 1 via repository -> pruned to 2,000 newest
        val batchStart = base + 1_000L
        for (i in 1..2040) {
            fakeNowMillis = batchStart + i
            db.pipelineEventDao().insert(
                com.callvault.app.data.local.entity.PipelineEventEntity(
                    recordingId = i.toLong(),
                    timestamp = fakeNowMillis,
                    stage = PipelineStage.SCAN.name,
                    result = PipelineResult.OK.name,
                    reasonCode = PipelineReasonCode.SCAN_FINISHED.name,
                    details = "seq=$i"
                )
            )
        }
        fakeNowMillis = batchStart + 2041
        repository.log(
            stage = PipelineStage.SCAN,
            result = PipelineResult.OK,
            reasonCode = PipelineReasonCode.SCAN_FINISHED,
            details = "seq=2041"
        )

        assertThat(db.pipelineEventDao().getCount()).isEqualTo(PipelineEventLogger.MAX_EVENTS)
        val latest = db.pipelineEventDao().getRecentEventsSync(5)
        assertThat(latest.first().details).isEqualTo("seq=2041")
    }

    @Test
    fun `reason resolver maps Waiting for Wi-Fi, sign-in, retry countdown, blocked, skipped old, and stabilizing`() {
        val now = 1_700_000_000_000L
        val baseSettings = AppSettings(
            googleAccountEmail = "user@gmail.com",
            selectedFolderUri = "content://tree/calls",
            backupEnabled = true,
            wifiOnly = true,
            backupExistingRecordings = false,
            backupFirstEnabledTimestamp = now - 50_000L,
            retryScheduleMinutes = listOf(2, 10, 60, 360, 1440, 4320)
        )

        val wifiWaiting = RecordingDiagnosticReasonResolver.resolve(
            recordingId = 1L,
            detectedTimestamp = now - 10_000L,
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.WAITING,
            hasUploadRow = true,
            retryCount = 0,
            nextRetryAt = null,
            errorMessage = null,
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            folderAccessState = AccessState.OK,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.METERED,
            nowMillis = now
        )
        assertThat(wifiWaiting.reason).isEqualTo("Waiting for Wi-Fi")

        val signInWaiting = RecordingDiagnosticReasonResolver.resolve(
            recordingId = 2L,
            detectedTimestamp = now - 10_000L,
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.WAITING,
            hasUploadRow = true,
            retryCount = 0,
            nextRetryAt = null,
            errorMessage = null,
            settings = baseSettings,
            authState = AuthState.EXPIRED,
            folderAccessState = AccessState.OK,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            nowMillis = now
        )
        assertThat(signInWaiting.reason).isEqualTo("Waiting for sign-in")
        assertThat(signInWaiting.nextAction).isEqualTo(DiagnosticNextAction.RECONNECT_DRIVE)

        val retryCountdown = RecordingDiagnosticReasonResolver.resolve(
            recordingId = 3L,
            detectedTimestamp = now - 10_000L,
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.RETRY_PENDING,
            hasUploadRow = true,
            retryCount = 2,
            nextRetryAt = now + 10 * 60_000L,
            errorMessage = "Network timeout",
            settings = baseSettings.copy(wifiOnly = false),
            authState = AuthState.CONNECTED,
            folderAccessState = AccessState.OK,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            nowMillis = now
        )
        assertThat(retryCountdown.reason).isEqualTo("Retry 2 of 6 in 10 min")

        val blockedBehind = RecordingDiagnosticReasonResolver.resolve(
            recordingId = 4L,
            detectedTimestamp = now - 5_000L,
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.WAITING,
            hasUploadRow = true,
            retryCount = 0,
            nextRetryAt = null,
            errorMessage = null,
            settings = baseSettings.copy(wifiOnly = false),
            authState = AuthState.CONNECTED,
            folderAccessState = AccessState.OK,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            activeUploadingRecordingId = 10L,
            nowMillis = now
        )
        assertThat(blockedBehind.reason).isEqualTo("Blocked behind another recording")

        val skippedOld = RecordingDiagnosticReasonResolver.resolve(
            recordingId = 5L,
            detectedTimestamp = now - 100_000L,
            fileStatus = FileStatus.IGNORED,
            uploadStatus = UploadStatus.DETECTED,
            hasUploadRow = false,
            retryCount = 0,
            nextRetryAt = null,
            errorMessage = null,
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            folderAccessState = AccessState.OK,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            nowMillis = now
        )
        assertThat(skippedOld.reason).isEqualTo("Skipped: recorded before backup was turned on")
        assertThat(skippedOld.nextAction).isEqualTo(DiagnosticNextAction.BACK_UP_SKIPPED)

        val stillRecording = RecordingDiagnosticReasonResolver.resolve(
            recordingId = 6L,
            detectedTimestamp = now - 2_000L,
            fileStatus = FileStatus.STABILIZING,
            uploadStatus = UploadStatus.DETECTED,
            hasUploadRow = false,
            retryCount = 0,
            nextRetryAt = null,
            errorMessage = null,
            settings = baseSettings,
            authState = AuthState.CONNECTED,
            folderAccessState = AccessState.OK,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            latestEventReasonCode = PipelineReasonCode.FILE_STILL_GROWING.name,
            nowMillis = now
        )
        assertThat(stillRecording.reason).isEqualTo("File still being recorded")

        val manualRetryQueued = RecordingDiagnosticReasonResolver.resolve(
            recordingId = 7L,
            detectedTimestamp = now - 2_000L,
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.RETRY_PENDING,
            hasUploadRow = true,
            retryCount = 0,
            nextRetryAt = null,
            errorMessage = null,
            settings = baseSettings.copy(wifiOnly = false),
            authState = AuthState.CONNECTED,
            folderAccessState = AccessState.OK,
            mediaPermissionGranted = true,
            networkState = PipelineNetworkState.CONNECTED,
            nowMillis = now
        )
        assertThat(manualRetryQueued.reason).isEqualTo("Manual retry queued")

        val oldestId = PipelineDiagnosticsRepository.computeOldestEligibleCandidateId(
            candidates = listOf(
                PendingQueueCandidate(20L, UploadStatus.RETRY_PENDING, nextRetryAt = now - 5_000L, retryCount = 1, uploadEnqueuedAt = now, readyAt = now, detectedTimestamp = now - 50_000L),
                PendingQueueCandidate(10L, UploadStatus.WAITING, nextRetryAt = null, retryCount = 0, uploadEnqueuedAt = now, readyAt = now, detectedTimestamp = now - 10_000L),
                PendingQueueCandidate(5L, UploadStatus.WAITING, nextRetryAt = null, retryCount = 0, uploadEnqueuedAt = now, readyAt = now, detectedTimestamp = now - 10_000L)
            ),
            nowMillis = now
        )
        assertThat(oldestId).isEqualTo(5L)
    }

    @Test
    fun `force-stop assessment detects cancelled workers, exit reasons, and long stall gaps`() {
        val now = 1_700_000_000_000L
        val settings = AppSettings(
            googleAccountEmail = "user@gmail.com",
            selectedFolderUri = "content://tree/calls",
            backupEnabled = true
        )

        val fromExitReason = PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now + 5_000L,
            systemForceStopTimestamp = now - 60_000L,
            triggerWorkStates = listOf(WorkInfo.State.ENQUEUED),
            reconciliationWorkStates = listOf(WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = now - 10 * 60_000L
        )
        assertThat(fromExitReason.status).isEqualTo(ForceStopStatus.DETECTED_FORCE_STOP)
        assertThat(fromExitReason.isRecent).isTrue()

        val cancelledWorkers = PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now + 5_000L,
            systemForceStopTimestamp = null,
            triggerWorkStates = listOf(WorkInfo.State.CANCELLED),
            reconciliationWorkStates = listOf(WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = now - 10 * 60_000L
        )
        assertThat(cancelledWorkers.status).isEqualTo(ForceStopStatus.WORKERS_CANCELLED)
        assertThat(cancelledWorkers.isRecent).isTrue()

        val healthy = PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now + 5_000L,
            systemForceStopTimestamp = null,
            triggerWorkStates = listOf(WorkInfo.State.ENQUEUED),
            reconciliationWorkStates = listOf(WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = now - 15 * 60_000L
        )
        assertThat(healthy.status).isEqualTo(ForceStopStatus.NONE)
        assertThat(healthy.isRecent).isFalse()

        // No WorkManager pending run history for > 2 hours while recordings are pending -> suspected force-stopped/restricted
        val twoHoursTenMin = 130 * 60_000L
        val missingRunHistoryOver2h = PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now,
            systemForceStopTimestamp = null,
            triggerWorkStates = listOf(WorkInfo.State.ENQUEUED),
            reconciliationWorkStates = listOf(WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = now - twoHoursTenMin,
            pendingCount = 2,
            oldestPendingDetectedAt = now - twoHoursTenMin,
            lastWorkerRunTimestamp = now - twoHoursTenMin,
            isAppBackgroundRestricted = false
        )
        assertThat(missingRunHistoryOver2h.status).isEqualTo(ForceStopStatus.SUSPECTED_STALLED)
        assertThat(missingRunHistoryOver2h.isRecent).isTrue()
        assertThat(missingRunHistoryOver2h.summary).contains("over 2 hours")

        // Recent worker run (< 2 hours ago) while recordings pending > 2h -> healthy
        val recentRunPresent = PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now,
            systemForceStopTimestamp = null,
            triggerWorkStates = listOf(WorkInfo.State.ENQUEUED),
            reconciliationWorkStates = listOf(WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = now - 45 * 60_000L,
            pendingCount = 2,
            oldestPendingDetectedAt = now - twoHoursTenMin,
            lastWorkerRunTimestamp = now - 45 * 60_000L,
            isAppBackgroundRestricted = false
        )
        assertThat(recentRunPresent.status).isEqualTo(ForceStopStatus.NONE)

        // System App Background Restricted -> flagged
        val appRestricted = PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now,
            systemForceStopTimestamp = null,
            triggerWorkStates = listOf(WorkInfo.State.ENQUEUED),
            reconciliationWorkStates = listOf(WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = now - 5 * 60_000L,
            isAppBackgroundRestricted = true
        )
        assertThat(appRestricted.status).isEqualTo(ForceStopStatus.WORKERS_CANCELLED)
        assertThat(appRestricted.isRecent).isTrue()

        // Exit timestamp followed by worker run OR surviving WorkManager jobs -> auto-clears to NONE
        val recoveredAfterWorkerRun = PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now + 120_000L,
            systemForceStopTimestamp = now - 60_000L,
            triggerWorkStates = listOf(WorkInfo.State.ENQUEUED),
            reconciliationWorkStates = listOf(WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = now + 60_000L,
            lastWorkerRunTimestamp = now + 60_000L
        )
        assertThat(recoveredAfterWorkerRun.status).isEqualTo(ForceStopStatus.NONE)
        assertThat(recoveredAfterWorkerRun.isRecent).isFalse()

        val survivedJobsAtStartup = PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now + 5_000L,
            systemForceStopTimestamp = now - 60_000L,
            triggerWorkStates = listOf(WorkInfo.State.ENQUEUED),
            reconciliationWorkStates = listOf(WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = now - 10 * 60_000L,
            startupWorkersPreserved = true
        )
        assertThat(survivedJobsAtStartup.status).isEqualTo(ForceStopStatus.NONE)
        assertThat(survivedJobsAtStartup.isRecent).isFalse()

        // Idle gap > 90m with 0 pending recordings and ENQUEUED workers -> NOT falsely flagged
        val idleWithZeroPending = PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now + 5_000L,
            systemForceStopTimestamp = null,
            triggerWorkStates = listOf(WorkInfo.State.ENQUEUED),
            reconciliationWorkStates = listOf(WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = now - twoHoursTenMin,
            pendingCount = 0
        )
        assertThat(idleWithZeroPending.status).isEqualTo(ForceStopStatus.NONE)
        assertThat(idleWithZeroPending.isRecent).isFalse()

        // Benign task-removal descriptions are excluded
        assertThat(PipelineDiagnosticsRepository.isBenignUserExitDescription("remove task")).isTrue()
        assertThat(PipelineDiagnosticsRepository.isBenignUserExitDescription("user request")).isFalse()
    }

    @Test
    fun `background power assessment separates OnePlus OEM allowed mode from OS restriction`() {
        val now = 1_700_000_000_000L

        val oemWithRecentWorker = BackgroundPowerAssessment.assess(
            isBatteryOptimizationExempt = false,
            isAppBackgroundRestricted = false,
            appStandbyBucket = android.app.usage.UsageStatsManager.STANDBY_BUCKET_ACTIVE,
            isAggressiveOem = true,
            oemGuidanceConfirmed = false,
            lastWorkerRunTimestamp = now - 60_000L,
            nowMillis = now
        )
        assertThat(oemWithRecentWorker.status).isEqualTo(BackgroundPowerStatus.OEM_ALLOWED)
        assertThat(oemWithRecentWorker.isHealthyForBackground).isTrue()

        val oemConfirmed = BackgroundPowerAssessment.assess(
            isBatteryOptimizationExempt = false,
            isAppBackgroundRestricted = false,
            isAggressiveOem = true,
            oemGuidanceConfirmed = true,
            lastWorkerRunTimestamp = 0L,
            nowMillis = now
        )
        assertThat(oemConfirmed.status).isEqualTo(BackgroundPowerStatus.OEM_ALLOWED)
        assertThat(oemConfirmed.isHealthyForBackground).isTrue()

        // Real OS restriction overrides OEM confirmation
        val osRestricted = BackgroundPowerAssessment.assess(
            isBatteryOptimizationExempt = false,
            isAppBackgroundRestricted = true,
            isAggressiveOem = true,
            oemGuidanceConfirmed = true,
            lastWorkerRunTimestamp = now - 60_000L,
            nowMillis = now
        )
        assertThat(osRestricted.status).isEqualTo(BackgroundPowerStatus.RESTRICTED_BY_OS)
        assertThat(osRestricted.isHardRestricted).isTrue()
        assertThat(osRestricted.isHealthyForBackground).isFalse()
    }

    @Test
    fun `diagnostics snapshot and report include health summary, oldest pending age, and max 100 events without PII`() = runTest {
        val recId = db.recordingDao().insert(
            RecordingEntity(
                recordingId = 99L,
                originalFilename = "Call_Confidential_JaneDoe_+15559998888.m4a",
                localFileReference = "content://media/external/audio/media/99",
                fileSize = 2_048_000L,
                fileFormat = "m4a",
                detectedTimestamp = fakeNowMillis - 600_000L,
                fileStatus = FileStatus.READY,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "ms_99"
            )
        )
        db.uploadDao().insert(
            UploadEntity(
                uploadId = "upload-99",
                recordingId = recId,
                uploadStatus = UploadStatus.WAITING
            )
        )

        repository.log(
            stage = PipelineStage.TRIGGER,
            result = PipelineResult.OK,
            reasonCode = PipelineReasonCode.TRIGGER_FIRED,
            details = "source=ContentUriTriggerWorker"
        )
        for (i in 1..115) {
            fakeNowMillis += 1_000L
            repository.log(
                stage = PipelineStage.SCAN,
                result = PipelineResult.OK,
                reasonCode = PipelineReasonCode.SCAN_FINISHED,
                recordingId = recId,
                details = "iter=$i"
            )
        }

        val snapshot = repository.observeDiagnosticsSnapshot(50).first()
        assertThat(snapshot.healthSummary.pendingCount).isEqualTo(1)
        assertThat(snapshot.healthSummary.oldestPendingAgeMillis).isAtLeast(600_000L)
        assertThat(snapshot.healthSummary.wifiOnly).isTrue()
        assertThat(snapshot.healthSummary.lastTriggerTimeMillis).isGreaterThan(0L)
        assertThat(snapshot.recentEvents).hasSize(100)
        assertThat(snapshot.recordings.first().diagnostic.reason).isEqualTo("Waiting for Wi-Fi")

        assertThat(snapshot.reportText).contains("=== HEALTH SUMMARY ===")
        assertThat(snapshot.reportText).contains("Upload network mode: Wi-Fi only")
        assertThat(snapshot.reportText).contains("=== LAST 100 PIPELINE EVENTS ===")
        assertThat(snapshot.reportText).doesNotContain("Call_Confidential_JaneDoe")
        assertThat(snapshot.reportText).doesNotContain("private.user@gmail.com")
        assertThat(snapshot.reportText).doesNotContain("content://")
    }

    @Test
    fun `error classification extracts category and HTTP status safely`() {
        val s503 = PipelineEventLogger.formatErrorDetails(DriveError.ServerError(503, "unavailable"), 2, false)
        assertThat(s503).isEqualTo("category=SERVER_ERROR http=503 attempt=2 final=false")

        val net = PipelineEventLogger.formatErrorDetails(DriveError.NetworkError(IOException("reset")), 1, true)
        assertThat(net).isEqualTo("category=NETWORK_IOException attempt=1 final=true")
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) {}
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) {}
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: com.callvault.app.domain.model.ThemePreference) {}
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
        private val state = MutableStateFlow(AuthState.CONNECTED)
        override val authState: StateFlow<AuthState> = state.asStateFlow()
        override suspend fun signInWithGoogle(activity: android.app.Activity) = com.callvault.app.domain.auth.SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: android.app.Activity, accountEmail: String) =
            com.callvault.app.domain.auth.AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context) = SilentTokenResult.Token("fake")
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { this.state.value = state }
        override suspend fun disconnect(context: Context) {}
        override val diagnostics = MutableStateFlow(com.callvault.app.domain.auth.AuthDiagnostics(lastFailureCategory = null))
    }
}
