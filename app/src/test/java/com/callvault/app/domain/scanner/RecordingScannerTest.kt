package com.callvault.app.domain.scanner

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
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
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.RedactingLogger
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

class RecordingScannerTest {

    private lateinit var dummyContext: Context
    private lateinit var fakeRecordingDao: FakeRecordingDao
    private lateinit var fakeUploadDao: FakeUploadDao
    private lateinit var fakeSettingsRepo: FakeSettingsRepository
    private lateinit var fakeSource: FakeRecordingSource
    private lateinit var folderAccessManager: FolderAccessManager
    private lateinit var stabilityChecker: StabilityChecker
    private lateinit var scanner: RecordingScanner

    private lateinit var notifHelper: NotificationHelper
    private lateinit var fakeGoogleAuthManager: FakeGoogleAuthManager
    private lateinit var fakeDriveRepo: FakeDriveRepo
    private var folderPermissionNotifCount = 0

    private val enqueuedStabilityChecks = mutableListOf<Long>()
    private val enqueuedStabilityPolicies = mutableListOf<Pair<Long, androidx.work.ExistingWorkPolicy>>()

    @Before
    fun setUp() {
        dummyContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
        }

        fakeRecordingDao = FakeRecordingDao()
        fakeUploadDao = FakeUploadDao()
        fakeSettingsRepo = FakeSettingsRepository()
        fakeSource = FakeRecordingSource()
        fakeGoogleAuthManager = FakeGoogleAuthManager()
        fakeDriveRepo = FakeDriveRepo()
        folderPermissionNotifCount = 0

        val deviceProfileManager = DeviceProfileManager(dummyContext)
        val mediaStoreSource = MediaStoreRecordingSource(dummyContext, deviceProfileManager)
        val safSource = SafRecordingSource(dummyContext)

        notifHelper = object : NotificationHelper(dummyContext, fakeSettingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {
                folderPermissionNotifCount++
            }
            override fun showUploadStarted() {}
            override fun cancelUploadStarted() {}
            override fun showUploadCompleted(count: Int) {}
            override fun showUploadFailed(message: String) {}
            override fun showAuthRequired() {}
        }

        folderAccessManager = FolderAccessManager(mediaStoreSource, safSource, fakeSettingsRepo, notifHelper)
        folderAccessManager.customActiveSource = fakeSource

        val uploadProcessor = UploadProcessor(
            context = dummyContext,
            uploadDao = fakeUploadDao,
            recordingDao = fakeRecordingDao,
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeGoogleAuthManager,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper
        ).apply {
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        stabilityChecker = StabilityChecker(
            context = dummyContext,
            recordingDao = fakeRecordingDao,
            uploadDao = fakeUploadDao,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = fakeGoogleAuthManager,
            driveRepository = fakeDriveRepo,
            uploadProcessor = uploadProcessor
        )
        enqueuedStabilityChecks.clear()
        enqueuedStabilityPolicies.clear()
        stabilityChecker.onStabilityCheckEnqueued = { recId, _ ->
            enqueuedStabilityChecks.add(recId)
        }
        stabilityChecker.onStabilityCheckEnqueuedWithPolicy = { recId, _, policy ->
            enqueuedStabilityPolicies.add(recId to policy)
        }

        scanner = RecordingScanner(folderAccessManager, fakeRecordingDao, fakeSettingsRepo, stabilityChecker)
    }

    @Test
    fun `bug2 - old files are IGNORED on first scan when backupExistingRecordings is false`() = runTest {
        val firstEnabledTs = 1_700_000_000_000L
        val oldFileTs = 1_600_000_000_000L // Recorded well before backup was enabled

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = firstEnabledTs
            )
        }

        fakeSource.filesToReturn = listOf(
            DiscoveredRecording(
                sourceKey = "ms_101",
                originalFilename = "call_yesterday.m4a",
                contentUri = "content://audio/101",
                fileSize = 1024L,
                fileFormat = "m4a",
                detectedTimestamp = oldFileTs,
                sourceType = SourceType.MEDIASTORE
            )
        )

        val newCount = scanner.scanNow()

        // Count of files queued for stabilization should be 0
        assertThat(newCount).isEqualTo(0)
        val inserted = fakeRecordingDao.recordings.values.firstOrNull { it.sourceKey == "ms_101" }
        assertThat(inserted).isNotNull()
        // Must be marked IGNORED
        assertThat(inserted?.fileStatus).isEqualTo(FileStatus.IGNORED)
        // No stability check should be enqueued for ignored file
        assertThat(enqueuedStabilityChecks).isEmpty()
    }

    @Test
    fun `bug2 - new recordings after firstEnabledTimestamp receive STABILIZING status`() = runTest {
        val firstEnabledTs = 1_700_000_000_000L
        val newFileTs = 1_700_001_000_000L // Recorded after backup was enabled

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = firstEnabledTs
            )
        }

        fakeSource.filesToReturn = listOf(
            DiscoveredRecording(
                sourceKey = "ms_102",
                originalFilename = "call_fresh.m4a",
                contentUri = "content://audio/102",
                fileSize = 2048L,
                fileFormat = "m4a",
                detectedTimestamp = newFileTs,
                sourceType = SourceType.MEDIASTORE
            )
        )

        val newCount = scanner.scanNow()

        assertThat(newCount).isEqualTo(1)
        val inserted = fakeRecordingDao.recordings.values.firstOrNull { it.sourceKey == "ms_102" }
        assertThat(inserted).isNotNull()
        assertThat(inserted?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(enqueuedStabilityChecks).contains(inserted?.recordingId)
    }

    @Test
    fun `bug2 - old files are STABILIZING when backupExistingRecordings is true`() = runTest {
        val firstEnabledTs = 1_700_000_000_000L
        val oldFileTs = 1_600_000_000_000L

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = true, // User chose to back up existing recordings
                backupFirstEnabledTimestamp = firstEnabledTs
            )
        }

        fakeSource.filesToReturn = listOf(
            DiscoveredRecording(
                sourceKey = "ms_103",
                originalFilename = "historical_call.m4a",
                contentUri = "content://audio/103",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = oldFileTs,
                sourceType = SourceType.MEDIASTORE
            )
        )

        val newCount = scanner.scanNow()

        assertThat(newCount).isEqualTo(1)
        val inserted = fakeRecordingDao.recordings.values.firstOrNull { it.sourceKey == "ms_103" }
        assertThat(inserted).isNotNull()
        assertThat(inserted?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        assertThat(enqueuedStabilityChecks).contains(inserted?.recordingId)
    }

    @Test
    fun `bug3 - scanNow returns 0 and sets NO_PERMISSION when selectedFolderUri is null or blank`() = runTest {
        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = null
            )
        }

        val resultNull = scanner.scanNow()
        assertThat(resultNull).isEqualTo(0)
        assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.NO_PERMISSION)

        fakeSettingsRepo.updateSettings {
            it.copy(selectedFolderUri = "   ")
        }

        val resultBlank = scanner.scanNow()
        assertThat(resultBlank).isEqualTo(0)
        assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.NO_PERMISSION)
    }

    @Test
    fun `bug4 - known file size changed while STABILIZING updates row and re-runs stability`() = runTest {
        stabilityChecker.currentTimeMillisProvider = { 1_700_000_005_000L }
        scanner.currentTimeMillisProvider = { 1_700_000_005_000L }
        val existing = RecordingEntity(
            recordingId = 55L,
            originalFilename = "growing_call.m4a",
            localFileReference = "content://audio/55",
            fileSize = 1000L,
            fileFormat = "m4a",
            detectedTimestamp = 1_700_000_000_000L,
            fileStatus = FileStatus.STABILIZING,
            sourceType = SourceType.MEDIASTORE,
            sourceKey = "ms_55"
        )
        fakeRecordingDao.recordings[55L] = existing

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupFirstEnabledTimestamp = 1_600_000_000_000L
            )
        }

        // Recorder has appended another 1500 bytes to the active recording
        fakeSource.filesToReturn = listOf(
            DiscoveredRecording(
                sourceKey = "ms_55",
                originalFilename = "growing_call.m4a",
                contentUri = "content://audio/55",
                fileSize = 2500L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_005_000L,
                sourceType = SourceType.MEDIASTORE
            )
        )

        val newCount = scanner.scanNow()

        // Existing row updated, not counted as new candidate
        assertThat(newCount).isEqualTo(0)
        val updated = fakeRecordingDao.recordings[55L]
        assertThat(updated?.fileSize).isEqualTo(2500L)
        assertThat(updated?.detectedTimestamp).isEqualTo(1_700_000_005_000L)
        // Stability check must be re-enqueued with REPLACE policy so stale attempt counters reset
        assertThat(enqueuedStabilityChecks).contains(55L)
        assertThat(enqueuedStabilityPolicies).contains(55L to androidx.work.ExistingWorkPolicy.REPLACE)
    }

    @Test
    fun `bug4 - known file changed after READY or COMPLETED is ignored`() = runTest {
        val readyRecording = RecordingEntity(
            recordingId = 66L,
            originalFilename = "finished_call.m4a",
            localFileReference = "content://audio/66",
            fileSize = 5000L,
            fileFormat = "m4a",
            detectedTimestamp = 1_700_000_000_000L,
            fileStatus = FileStatus.READY,
            sourceType = SourceType.MEDIASTORE,
            sourceKey = "ms_66"
        )
        fakeRecordingDao.recordings[66L] = readyRecording

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupFirstEnabledTimestamp = 1_600_000_000_000L
            )
        }

        fakeSource.filesToReturn = listOf(
            DiscoveredRecording(
                sourceKey = "ms_66",
                originalFilename = "finished_call.m4a",
                contentUri = "content://audio/66",
                fileSize = 6000L,
                fileFormat = "m4a",
                detectedTimestamp = 1_700_000_010_000L,
                sourceType = SourceType.MEDIASTORE
            )
        )

        val newCount = scanner.scanNow()

        assertThat(newCount).isEqualTo(0)
        val existing = fakeRecordingDao.recordings[66L]
        // Must remain unchanged at 5000L
        assertThat(existing?.fileSize).isEqualTo(5000L)
        assertThat(enqueuedStabilityChecks).isEmpty()
    }

    @Test
    fun `scan when access is unavailable does not advance lastScanTimestamp`() = runTest {
        val initialLastScan = 500_000L
        fakeSettingsRepo.setLastScanTimestamp(initialLastScan)
        fakeSource.accessState = AccessState.PERMISSION_REVOKED

        val count = scanner.scanNow()

        assertThat(count).isEqualTo(0)
        // CRITICAL: lastScanTimestamp must NOT have advanced
        val finalLastScan = fakeSettingsRepo.settings.first().lastScanTimestamp
        assertThat(finalLastScan).isEqualTo(initialLastScan)
        assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.PERMISSION_REVOKED)
    }

    @Test
    fun `recordings created during outage are discovered once access is restored`() = runTest {
        val firstEnabledTs = 1_700_000_000_000L
        val outageFileTs = 1_700_000_050_000L

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = firstEnabledTs,
                lastScanTimestamp = 1_700_000_000_000L
            )
        }

        // Phase 1: Outage occurs (access revoked)
        fakeSource.accessState = AccessState.PERMISSION_REVOKED
        fakeSource.filesToReturn = listOf(
            DiscoveredRecording(
                sourceKey = "ms_201",
                originalFilename = "call_during_outage.m4a",
                contentUri = "content://audio/201",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = outageFileTs,
                sourceType = SourceType.MEDIASTORE
            )
        )

        val outageScanCount = scanner.scanNow()
        assertThat(outageScanCount).isEqualTo(0)
        // lastScanTimestamp remains untouched at initial value
        assertThat(fakeSettingsRepo.settings.first().lastScanTimestamp).isEqualTo(1_700_000_000_000L)
        assertThat(fakeRecordingDao.recordings).isEmpty()

        // Phase 2: Access restored
        fakeSource.accessState = AccessState.OK
        val restoredScanCount = scanner.scanNow()

        assertThat(restoredScanCount).isEqualTo(1)
        val inserted = fakeRecordingDao.recordings.values.firstOrNull { it.sourceKey == "ms_201" }
        assertThat(inserted).isNotNull()
        assertThat(inserted?.fileStatus).isEqualTo(FileStatus.STABILIZING)
        // Now lastScanTimestamp has advanced
        assertThat(fakeSettingsRepo.settings.first().lastScanTimestamp).isGreaterThan(1_700_000_000_000L)
    }

    @Test
    fun `folder permission loss notification is fired once per episode and reset when OK`() = runTest {
        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call"
            )
        }

        fakeSource.accessState = AccessState.PERMISSION_REVOKED

        // Scan 1 during outage -> notification shown
        scanner.scanNow()
        assertThat(folderPermissionNotifCount).isEqualTo(1)

        // Scan 2 during same outage episode -> notification NOT shown again
        scanner.scanNow()
        assertThat(folderPermissionNotifCount).isEqualTo(1)

        // Access restored
        fakeSource.accessState = AccessState.OK
        scanner.scanNow()
        assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.OK)
        // Count still 1
        assertThat(folderPermissionNotifCount).isEqualTo(1)

        // Another outage begins -> new episode, notification shown again
        fakeSource.accessState = AccessState.PERMISSION_REVOKED
        scanner.scanNow()
        assertThat(folderPermissionNotifCount).isEqualTo(2)
    }

    @Test
    fun `timing instrumentation records fileModifiedAt and detectedAt and logs Timing without PII`() = runTest {
        val fileModifiedTs = System.currentTimeMillis() - 6_000L
        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = true
            )
        }

        val secretFilename = "Call_Alice_+15551234567.m4a"
        val secretUri = "content://media/external/audio/media/901"
        fakeSource.filesToReturn = listOf(
            DiscoveredRecording(
                sourceKey = "ms_901",
                originalFilename = secretFilename,
                contentUri = secretUri,
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = fileModifiedTs,
                sourceType = SourceType.MEDIASTORE
            )
        )

        val timingLogs = mutableListOf<String>()
        val previousPrinter = RedactingLogger.printer
        RedactingLogger.printer = object : RedactingLogger.LogPrinter {
            override fun print(priority: Int, tag: String, message: String, throwable: Throwable?) {
                if (tag == "Timing") timingLogs.add(message)
            }
        }

        try {
            val insertedCount = scanner.scanNow()
            assertThat(insertedCount).isEqualTo(1)
        } finally {
            RedactingLogger.printer = previousPrinter
        }

        val inserted = fakeRecordingDao.recordings.values.firstOrNull { it.sourceKey == "ms_901" }
        assertThat(inserted).isNotNull()
        assertThat(inserted?.fileModifiedAt).isEqualTo(fileModifiedTs)
        assertThat(inserted?.detectedAt).isNotNull()
        assertThat(inserted!!.detectedAt!!).isAtLeast(fileModifiedTs)

        assertThat(timingLogs).hasSize(1)
        assertThat(timingLogs[0]).matches("""rec=\d+ step=DETECTED \+\d+s""")
        assertThat(timingLogs[0]).doesNotContain(secretFilename)
        assertThat(timingLogs[0]).doesNotContain(secretUri)
    }

    @Test
    fun `fast path processes multiple new files sequentially and preserves duplicate and ignore rules`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val baseTime = 1_700_000_000_000L
        val firstEnabledTs = baseTime

        val fastProcessor = UploadProcessor(
            context = dummyContext,
            uploadDao = fakeUploadDao,
            recordingDao = fakeRecordingDao,
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeGoogleAuthManager,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper
        ).apply {
            ioDispatcher = dispatcher
            delayProvider = { ms -> delay(ms) }
            currentTimeMillisProvider = { baseTime + testScheduler.currentTime }
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        val fastChecker = StabilityChecker(
            context = dummyContext,
            recordingDao = fakeRecordingDao,
            uploadDao = fakeUploadDao,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = fakeGoogleAuthManager,
            driveRepository = fakeDriveRepo,
            uploadProcessor = fastProcessor
        ).apply {
            ioDispatcher = dispatcher
            delayProvider = { ms -> delay(ms) }
            currentTimeMillisProvider = { baseTime + testScheduler.currentTime }
            onUploadWorkScheduled = {}
        }

        val probeEvents = mutableListOf<Pair<String, Long>>()
        fastChecker.fileProbeOverride = { uri, _ ->
            probeEvents.add(uri to testScheduler.currentTime)
            StabilityChecker.FileSample(
                exists = true,
                sizeBytes = 2048L,
                lastModifiedMillis = baseTime + 1_000L,
                isPending = false
            )
        }
        fastChecker.canOpenReadableOverride = { true }
        fastChecker.durationExtractorOverride = { 8_000L }
        var checksumCounter = 0
        fastChecker.checksumOverride = { uri -> "sha_${uri}_${++checksumCounter}" }

        val fastScanner = RecordingScanner(
            folderAccessManager = folderAccessManager,
            recordingDao = fakeRecordingDao,
            settingsRepository = fakeSettingsRepo,
            stabilityChecker = fastChecker
        ).apply {
            ioDispatcher = dispatcher
            currentTimeMillisProvider = { baseTime + testScheduler.currentTime }
        }

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = firstEnabledTs
            )
        }

        fakeSource.filesToReturn = listOf(
            // Older than backup enabled -> must remain IGNORED without fast-path probes
            DiscoveredRecording("ms_old", "old.m4a", "content://audio/old", 2048L, "m4a", firstEnabledTs - 5_000L, SourceType.MEDIASTORE),
            // 3 new stable files + 1 duplicate sourceKey
            DiscoveredRecording("ms_1", "c1.m4a", "content://audio/1", 2048L, "m4a", firstEnabledTs + 1_000L, SourceType.MEDIASTORE),
            DiscoveredRecording("ms_1", "c1.m4a", "content://audio/1", 2048L, "m4a", firstEnabledTs + 1_000L, SourceType.MEDIASTORE),
            DiscoveredRecording("ms_2", "c2.m4a", "content://audio/2", 2048L, "m4a", firstEnabledTs + 1_000L, SourceType.MEDIASTORE),
            DiscoveredRecording("ms_3", "c3.m4a", "content://audio/3", 2048L, "m4a", firstEnabledTs + 1_000L, SourceType.MEDIASTORE)
        )

        val newCount = fastScanner.scanNow()

        assertThat(newCount).isEqualTo(3)
        // Sequential execution: 3 files * 3,000ms each = 9,000ms total
        assertThat(testScheduler.currentTime).isEqualTo(9_000L)
        assertThat(probeEvents).containsExactly(
            "content://audio/1" to 1_500L,
            "content://audio/1" to 3_000L,
            "content://audio/2" to 4_500L,
            "content://audio/2" to 6_000L,
            "content://audio/3" to 7_500L,
            "content://audio/3" to 9_000L
        ).inOrder()

        assertThat(fakeRecordingDao.recordings.values.first { it.sourceKey == "ms_old" }.fileStatus).isEqualTo(FileStatus.IGNORED)
        assertThat(fakeRecordingDao.recordings.values.first { it.sourceKey == "ms_1" }.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(fakeRecordingDao.recordings.values.first { it.sourceKey == "ms_2" }.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(fakeRecordingDao.recordings.values.first { it.sourceKey == "ms_3" }.fileStatus).isEqualTo(FileStatus.READY)
    }

    @Test
    fun `SAF-chosen folder still rescans SAF source and deduplicates files already seen in MediaStore`() = runTest {
        val nowTs = 1_700_000_000_000L
        val fakeMediaStore = object : MediaStoreRecordingSource(dummyContext, DeviceProfileManager(dummyContext)) {
            override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
            override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = listOf(
                DiscoveredRecording("ms_10", "shared.m4a", "content://media/10", 4096L, "m4a", nowTs + 1000L, SourceType.MEDIASTORE)
            )
            override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> =
                listOf(DiscoveredRecording("ms_10", "shared.m4a", "content://media/10", 4096L, "m4a", nowTs + 1000L, SourceType.MEDIASTORE))
        }
        val fakeSaf = object : SafRecordingSource(dummyContext) {
            override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
            override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = listOf(
                // Already visible in MediaStore -> must be skipped by signature dedup
                DiscoveredRecording("saf_dup", "shared.m4a", "content://tree/doc/shared", 4096L, "m4a", nowTs + 1000L, SourceType.SAF),
                // SAF-only file not indexed in MediaStore -> must be discovered and ingested
                DiscoveredRecording("saf_unique", "saf_only.m4a", "content://tree/doc/unique", 8192L, "m4a", nowTs + 2000L, SourceType.SAF)
            )
        }
        val hybridAccessManager = FolderAccessManager(fakeMediaStore, fakeSaf, fakeSettingsRepo, notifHelper)
        val hybridChecker = StabilityChecker(
            context = dummyContext,
            recordingDao = fakeRecordingDao,
            uploadDao = fakeUploadDao,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = fakeGoogleAuthManager,
            driveRepository = fakeDriveRepo,
            uploadProcessor = UploadProcessor(
                context = dummyContext,
                uploadDao = fakeUploadDao,
                recordingDao = fakeRecordingDao,
                driveRepository = fakeDriveRepo,
                googleAuthManager = fakeGoogleAuthManager,
                settingsRepository = fakeSettingsRepo,
                notificationHelper = notifHelper
            )
        )
        hybridChecker.onStabilityCheckEnqueued = { recId, _ -> enqueuedStabilityChecks.add(recId) }
        val hybridScanner = RecordingScanner(hybridAccessManager, fakeRecordingDao, fakeSettingsRepo, hybridChecker)

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall",
                backupFirstEnabledTimestamp = nowTs
            )
        }

        val count = hybridScanner.scanNow()

        assertThat(count).isEqualTo(2)
        val keys = fakeRecordingDao.recordings.values.map { it.sourceKey }
        assertThat(keys).containsExactly("ms_10", "saf_unique")
        assertThat(keys).doesNotContain("saf_dup")
    }

    @Test
    fun `early exits before any query when backup disabled, no folder selected, or access not OK`() = runTest {
        var scanCalls = 0
        var testAccessCalls = 0
        val countingSource = object : RecordingSource {
            var state = AccessState.OK
            override fun isAccessible() = state
            override fun isAccessible(config: FolderConfig) = state
            override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> {
                scanCalls++
                return emptyList()
            }
            override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> {
                testAccessCalls++
                return emptyList()
            }
        }
        folderAccessManager.customActiveSource = countingSource

        // 1. Backup disabled
        fakeSettingsRepo.updateSettings { it.copy(backupEnabled = false, selectedFolderUri = "Recordings/Call") }
        assertThat(scanner.scanNow()).isEqualTo(0)

        // 2. No folder selected
        fakeSettingsRepo.updateSettings { it.copy(backupEnabled = true, selectedFolderUri = null) }
        assertThat(scanner.scanNow()).isEqualTo(0)

        // 3. Access not OK
        fakeSettingsRepo.updateSettings { it.copy(backupEnabled = true, selectedFolderUri = "Recordings/Call") }
        countingSource.state = AccessState.NO_PERMISSION
        assertThat(scanner.scanNow()).isEqualTo(0)

        assertThat(scanCalls).isEqualTo(0)
        assertThat(testAccessCalls).isEqualTo(0)
    }

    @Test
    fun `SAF folder with revoked SAF permission early exits before any MediaStore query`() = runTest {
        var mediaStoreTestAccessCalls = 0
        var mediaStoreScanCalls = 0
        var safScanCalls = 0
        val fakeMediaStore = object : MediaStoreRecordingSource(dummyContext, DeviceProfileManager(dummyContext)) {
            override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
            override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> {
                mediaStoreTestAccessCalls++
                return emptyList()
            }
            override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> {
                mediaStoreScanCalls++
                return emptyList()
            }
        }
        val fakeSaf = object : SafRecordingSource(dummyContext) {
            override fun isAccessible(config: FolderConfig): AccessState = AccessState.PERMISSION_REVOKED
            override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> {
                safScanCalls++
                return emptyList()
            }
        }
        val mgr = FolderAccessManager(fakeMediaStore, fakeSaf, fakeSettingsRepo, notifHelper)
        val safScanner = RecordingScanner(mgr, fakeRecordingDao, fakeSettingsRepo, stabilityChecker)

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall"
            )
        }

        val count = safScanner.scanNow()

        assertThat(count).isEqualTo(0)
        assertThat(mediaStoreTestAccessCalls).isEqualTo(0)
        assertThat(mediaStoreScanCalls).isEqualTo(0)
        assertThat(safScanCalls).isEqualTo(0)
        assertThat(mgr.accessState.value).isEqualTo(AccessState.PERMISSION_REVOKED)
    }

    @Test
    fun `does not compute SHA-256 for IGNORED older items or duplicate sourceKey items`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val firstEnabledTs = 1_700_000_000_000L
        var checksumCalls = 0

        val fastProcessor = UploadProcessor(
            context = dummyContext,
            uploadDao = fakeUploadDao,
            recordingDao = fakeRecordingDao,
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeGoogleAuthManager,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper
        ).apply {
            ioDispatcher = dispatcher
            delayProvider = { ms -> delay(ms) }
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        val checker = StabilityChecker(
            context = dummyContext,
            recordingDao = fakeRecordingDao,
            uploadDao = fakeUploadDao,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = fakeGoogleAuthManager,
            driveRepository = fakeDriveRepo,
            uploadProcessor = fastProcessor
        ).apply {
            ioDispatcher = dispatcher
            delayProvider = { ms -> delay(ms) }
            onUploadWorkScheduled = {}
            fileProbeOverride = { _, _ ->
                StabilityChecker.FileSample(true, 2048L, firstEnabledTs + 1000L, isPending = false)
            }
            canOpenReadableOverride = { true }
            durationExtractorOverride = { 6_000L }
            checksumOverride = {
                checksumCalls++
                "sha_$checksumCalls"
            }
        }
        val testScanner = RecordingScanner(folderAccessManager, fakeRecordingDao, fakeSettingsRepo, checker).apply {
            ioDispatcher = dispatcher
            currentTimeMillisProvider = { firstEnabledTs + 5_000L }
        }

        // Pre-populate an existing READY recording with ms_existing
        fakeRecordingDao.recordings[10L] = RecordingEntity(
            recordingId = 10L,
            originalFilename = "already_done.m4a",
            localFileReference = "content://audio/10",
            fileSize = 2048L,
            fileFormat = "m4a",
            detectedTimestamp = firstEnabledTs + 500L,
            fileStatus = FileStatus.READY,
            checksum = "existing_sha",
            sourceType = SourceType.MEDIASTORE,
            sourceKey = "ms_existing"
        )

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = firstEnabledTs
            )
        }

        fakeSource.filesToReturn = listOf(
            // Older than first-enabled -> IGNORED -> must NOT compute SHA-256
            DiscoveredRecording("ms_old_1", "old1.m4a", "content://audio/old1", 4096L, "m4a", firstEnabledTs - 10_000L, SourceType.MEDIASTORE),
            // Duplicate by sourceKey already in DB -> must NOT compute SHA-256
            DiscoveredRecording("ms_existing", "already_done.m4a", "content://audio/10", 2048L, "m4a", firstEnabledTs + 500L, SourceType.MEDIASTORE),
            // Duplicate sourceKey within same scan batch -> must compute SHA-256 only once
            DiscoveredRecording("ms_new", "fresh.m4a", "content://audio/fresh", 2048L, "m4a", firstEnabledTs + 2_000L, SourceType.MEDIASTORE),
            DiscoveredRecording("ms_new", "fresh.m4a", "content://audio/fresh", 2048L, "m4a", firstEnabledTs + 2_000L, SourceType.MEDIASTORE)
        )

        val count = testScanner.scanNow()

        assertThat(count).isEqualTo(1)
        assertThat(checksumCalls).isEqualTo(1)
        assertThat(fakeRecordingDao.recordings.values.first { it.sourceKey == "ms_old_1" }.fileStatus).isEqualTo(FileStatus.IGNORED)
    }

    @Test
    fun `backfillExistingRecordings restores pre-setup IGNORED rows, skips duplicates and user-ignored rows, and queues unbounded files`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val firstEnabledTs = 1_700_000_000_000L
        val settledTs = firstEnabledTs - 300_000L
        val now = firstEnabledTs + 600_000L
        val batchNotifs = mutableListOf<Int>()

        val trackingNotifHelper = object : NotificationHelper(dummyContext, fakeSettingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
            override fun showNewRecordingDetected(count: Int) {
                batchNotifs.add(count)
            }
        }
        val mgr = FolderAccessManager(
            MediaStoreRecordingSource(dummyContext, DeviceProfileManager(dummyContext)),
            SafRecordingSource(dummyContext),
            fakeSettingsRepo,
            trackingNotifHelper
        ).apply {
            customActiveSource = fakeSource
        }
        val processor = UploadProcessor(
            context = dummyContext,
            uploadDao = fakeUploadDao,
            recordingDao = fakeRecordingDao,
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeGoogleAuthManager,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = trackingNotifHelper
        ).apply {
            ioDispatcher = dispatcher
            delayProvider = { ms -> delay(ms) }
            currentTimeMillisProvider = { now }
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        var shaCounter = 0
        val checker = StabilityChecker(
            context = dummyContext,
            recordingDao = fakeRecordingDao,
            uploadDao = fakeUploadDao,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = trackingNotifHelper,
            googleAuthManager = fakeGoogleAuthManager,
            driveRepository = fakeDriveRepo,
            uploadProcessor = processor
        ).apply {
            ioDispatcher = dispatcher
            delayProvider = { ms -> delay(ms) }
            currentTimeMillisProvider = { now }
            onUploadWorkScheduled = {}
            fileProbeOverride = { _, _ ->
                StabilityChecker.FileSample(true, 4096L, settledTs, isPending = false)
            }
            canOpenReadableOverride = { true }
            durationExtractorOverride = { 10_000L }
            checksumOverride = { "sha_backfill_${++shaCounter}" }
        }
        val backfillScanner = RecordingScanner(mgr, fakeRecordingDao, fakeSettingsRepo, checker).apply {
            ioDispatcher = dispatcher
            currentTimeMillisProvider = { now }
        }

        // Seed Phase 1 rows via insert so nextId stays ahead of manually seeded IDs
        val id1 = fakeRecordingDao.insert(
            RecordingEntity(
                recordingId = 1L,
                originalFilename = "pre_skipped.m4a",
                localFileReference = "content://audio/1",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = settledTs,
                fileStatus = FileStatus.IGNORED,
                checksum = null,
                readyAt = null,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "key_1"
            )
        )
        val id2 = fakeRecordingDao.insert(
            RecordingEntity(
                recordingId = 2L,
                originalFilename = "dup_ignored.m4a",
                localFileReference = "content://audio/2",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = settledTs,
                fileStatus = FileStatus.IGNORED,
                checksum = "dup_sha",
                readyAt = settledTs,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "key_2"
            )
        )
        val id3 = fakeRecordingDao.insert(
            RecordingEntity(
                recordingId = 3L,
                originalFilename = "user_ignored.m4a",
                localFileReference = "content://audio/3",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = settledTs,
                fileStatus = FileStatus.IGNORED,
                checksum = null,
                readyAt = settledTs,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "key_3"
            )
        )
        val id4 = fakeRecordingDao.insert(
            RecordingEntity(
                recordingId = 4L,
                originalFilename = "already_uploaded.m4a",
                localFileReference = "content://audio/4",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = settledTs,
                fileStatus = FileStatus.READY,
                checksum = "uploaded_sha",
                readyAt = settledTs,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "key_4"
            )
        )
        fakeUploadDao.uploads["u_4"] = UploadEntity(
            uploadId = "u_4",
            recordingId = id4,
            uploadStatus = UploadStatus.COMPLETED,
            uploadCompletedAt = settledTs
        )

        // Discover 8 brand-new older files (> MAX_FILES_PER_SCAN = 5)
        fakeSource.filesToReturn = (1..8).map { i ->
            DiscoveredRecording(
                sourceKey = "ms_hist_$i",
                originalFilename = "hist_$i.m4a",
                contentUri = "content://audio/hist/$i",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = settledTs - i * 10_000L,
                sourceType = SourceType.MEDIASTORE
            )
        }

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = true,
                existingBackfillPending = true,
                backupFirstEnabledTimestamp = firstEnabledTs,
                notifyNewRecordings = true
            )
        }

        val summary = backfillScanner.backfillExistingRecordings()

        assertThat(summary.completed).isTrue()
        assertThat(summary.queuedCount).isEqualTo(9)
        assertThat(fakeSource.scannedSinceTimestamps).containsExactly(0L)
        assertThat(fakeRecordingDao.recordings[id1]?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(fakeRecordingDao.recordings[id2]?.fileStatus).isEqualTo(FileStatus.IGNORED)
        assertThat(fakeRecordingDao.recordings[id3]?.fileStatus).isEqualTo(FileStatus.IGNORED)
        assertThat(fakeRecordingDao.recordings[id4]?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(fakeUploadDao.uploads["u_4"]?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(fakeUploadDao.uploads.values.count { it.uploadStatus == UploadStatus.WAITING }).isEqualTo(9)
        assertThat(fakeSettingsRepo.settings.first().existingBackfillPending).isFalse()
        assertThat(batchNotifs).containsExactly(9)
    }

    @Test
    fun `backfillExistingRecordings aborts cleanly when stopped or toggled OFF without clearing pending`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val firstEnabledTs = 1_700_000_000_000L
        val settledTs = firstEnabledTs - 300_000L
        val now = firstEnabledTs + 600_000L

        val mgr = FolderAccessManager(
            MediaStoreRecordingSource(dummyContext, DeviceProfileManager(dummyContext)),
            SafRecordingSource(dummyContext),
            fakeSettingsRepo,
            notifHelper
        ).apply {
            customActiveSource = fakeSource
        }
        val processor = UploadProcessor(
            context = dummyContext,
            uploadDao = fakeUploadDao,
            recordingDao = fakeRecordingDao,
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeGoogleAuthManager,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper
        ).apply {
            ioDispatcher = dispatcher
            currentTimeMillisProvider = { now }
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        var processedChecks = 0
        val checker = StabilityChecker(
            context = dummyContext,
            recordingDao = fakeRecordingDao,
            uploadDao = fakeUploadDao,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = fakeGoogleAuthManager,
            driveRepository = fakeDriveRepo,
            uploadProcessor = processor
        ).apply {
            ioDispatcher = dispatcher
            currentTimeMillisProvider = { now }
            onUploadWorkScheduled = {}
            fileProbeOverride = { _, _ ->
                StabilityChecker.FileSample(true, 4096L, settledTs, isPending = false)
            }
            canOpenReadableOverride = { true }
            durationExtractorOverride = { 10_000L }
            checksumOverride = { "sha_stop_${++processedChecks}" }
        }
        val backfillScanner = RecordingScanner(mgr, fakeRecordingDao, fakeSettingsRepo, checker).apply {
            ioDispatcher = dispatcher
            currentTimeMillisProvider = { now }
        }

        fakeSource.filesToReturn = (1..20).map { i ->
            DiscoveredRecording(
                sourceKey = "ms_stop_$i",
                originalFilename = "stop_$i.m4a",
                contentUri = "content://audio/stop/$i",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = settledTs - i * 1000L,
                sourceType = SourceType.MEDIASTORE
            )
        }
        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = true,
                existingBackfillPending = true,
                backupFirstEnabledTimestamp = firstEnabledTs
            )
        }

        // Stop after 2 checks -> aborts early with pending still true
        var stopChecks = 0
        val stoppedSummary = backfillScanner.backfillExistingRecordings(isStoppedCheck = { ++stopChecks > 2 })
        assertThat(stoppedSummary.completed).isFalse()
        assertThat(stoppedSummary.queuedCount).isEqualTo(2)
        assertThat(fakeSettingsRepo.settings.first().existingBackfillPending).isTrue()

        // Turn toggle OFF dynamically so iteration check idx==16 aborts mid-backlog
        val previousQueued = fakeUploadDao.uploads.size
        checker.checksumOverride = {
            val idx = ++processedChecks
            if (idx == 5) {
                fakeSettingsRepo.updateSettings { it.copy(backupExistingRecordings = false) }
            }
            "sha_toggle_$idx"
        }
        val toggledOffSummary = backfillScanner.backfillExistingRecordings()
        assertThat(toggledOffSummary.completed).isFalse()
        assertThat(fakeUploadDao.uploads.size - previousQueued).isLessThan(18)
    }

    @Test
    fun `scanNow releases scanMutex before fast-path stabilization sleeps and re-enqueues idle STABILIZING recordings`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val firstEnabledTs = 1_700_000_000_000L
        var now = firstEnabledTs + 60_000L

        val firstSleepStarted = CompletableDeferred<Unit>()
        val allowFirstSleepResume = CompletableDeferred<Unit>()
        var blockFirstSleep = true

        val probeProcessor = UploadProcessor(
            context = dummyContext,
            uploadDao = fakeUploadDao,
            recordingDao = fakeRecordingDao,
            driveRepository = fakeDriveRepo,
            googleAuthManager = fakeGoogleAuthManager,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper
        ).apply {
            ioDispatcher = dispatcher
            currentTimeMillisProvider = { now }
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }
        val checker = StabilityChecker(
            context = dummyContext,
            recordingDao = fakeRecordingDao,
            uploadDao = fakeUploadDao,
            settingsRepository = fakeSettingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = fakeGoogleAuthManager,
            driveRepository = fakeDriveRepo,
            uploadProcessor = probeProcessor
        ).apply {
            ioDispatcher = dispatcher
            delayProvider = { _ ->
                if (blockFirstSleep) {
                    blockFirstSleep = false
                    firstSleepStarted.complete(Unit)
                    allowFirstSleepResume.await()
                }
            }
            currentTimeMillisProvider = { now }
            fileProbeOverride = { _, _ ->
                StabilityChecker.FileSample(exists = true, sizeBytes = 4096L, lastModifiedMillis = now, isPending = false)
            }
            canOpenReadableOverride = { true }
            durationExtractorOverride = { 6_000L }
            checksumOverride = { ref -> "sha_$ref" }
            onStabilityCheckEnqueued = { recId, _ -> enqueuedStabilityChecks.add(recId) }
        }
        val testScanner = RecordingScanner(folderAccessManager, fakeRecordingDao, fakeSettingsRepo, checker).apply {
            ioDispatcher = dispatcher
            currentTimeMillisProvider = { now }
        }

        // Pre-insert an idle STABILIZING recording unchanged > 15s (should be re-enqueued by scanNow)
        val idleRecId = fakeRecordingDao.insertIgnore(
            RecordingEntity(
                recordingId = 50L,
                originalFilename = "idle_stab.m4a",
                localFileReference = "content://audio/idle_50",
                fileSize = 4096L,
                fileFormat = "m4a",
                detectedTimestamp = firstEnabledTs + 1_000L,
                fileStatus = FileStatus.STABILIZING,
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "ms_idle_50",
                detectedAt = now - 20_000L,
                lastChangedAt = now - 20_000L
            )
        )
        assertThat(idleRecId).isGreaterThan(0L)

        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = firstEnabledTs
            )
        }
        fakeSource.filesToReturn = listOf(
            DiscoveredRecording("ms_idle_50", "idle_stab.m4a", "content://audio/idle_50", 4096L, "m4a", firstEnabledTs + 1_000L, SourceType.MEDIASTORE),
            DiscoveredRecording("ms_new_lock", "new_lock.m4a", "content://audio/new_lock", 4096L, "m4a", now, SourceType.MEDIASTORE)
        )

        val scan1 = async { testScanner.scanNow() }
        firstSleepStarted.await()

        // While scan1 is sleeping inside fast-path stabilization, scanMutex MUST already be released
        // and lastScanTimestamp already persisted; scan2 must acquire scanMutex without blocking.
        assertThat(fakeSettingsRepo.settings.first().lastScanTimestamp).isEqualTo(now)
        fakeSource.filesToReturn = emptyList()
        val scan2Count = testScanner.scanNow()
        assertThat(scan2Count).isEqualTo(0)

        allowFirstSleepResume.complete(Unit)
        assertThat(scan1.await()).isEqualTo(1)
        assertThat(enqueuedStabilityChecks).contains(idleRecId)
    }

    private class FakeRecordingSource : RecordingSource {
        var filesToReturn: List<DiscoveredRecording> = emptyList()
        var accessState: AccessState = AccessState.OK
        val scannedSinceTimestamps = mutableListOf<Long>()

        override fun isAccessible(): AccessState = accessState
        override fun isAccessible(config: FolderConfig): AccessState = accessState
        override suspend fun scan(): List<DiscoveredRecording> = filesToReturn
        override suspend fun scan(sinceTimestamp: Long): List<DiscoveredRecording> = filesToReturn
        override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> {
            scannedSinceTimestamps.add(sinceTimestamp)
            return filesToReturn
        }
        override suspend fun testAccess(limit: Int): List<DiscoveredRecording> = filesToReturn.take(limit)
        override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = filesToReturn.take(limit)
    }

    private class FakeRecordingDao : RecordingDao {
        val recordings = mutableMapOf<Long, RecordingEntity>()
        private var nextId = 1L
        var sourceKeyQueryCount = 0
        var readyWithoutUploadProvider: () -> List<RecordingEntity> = {
            recordings.values.filter { it.fileStatus == FileStatus.READY }
        }
        override suspend fun getAllSourceKeys(): List<String> {
            sourceKeyQueryCount++
            return recordings.values.map { it.sourceKey }
        }
        override suspend fun getReadyRecordingsWithoutUpload(): List<RecordingEntity> =
            readyWithoutUploadProvider()

        override suspend fun insertIgnore(recording: RecordingEntity): Long {
            if (recordings.values.any { it.sourceKey == recording.sourceKey }) {
                return -1L
            }
            val id = if (recording.recordingId > 0) recording.recordingId else nextId++
            if (nextId <= id) nextId = id + 1
            val saved = recording.copy(recordingId = id)
            recordings[id] = saved
            return id
        }

        override suspend fun insert(recording: RecordingEntity): Long {
            val id = if (recording.recordingId > 0) recording.recordingId else nextId++
            if (nextId <= id) nextId = id + 1
            val saved = recording.copy(recordingId = id)
            recordings[id] = saved
            return id
        }

        override suspend fun insertAll(recordings: List<RecordingEntity>): List<Long> =
            recordings.map { insert(it) }

        override suspend fun update(recording: RecordingEntity) {
            recordings[recording.recordingId] = recording
        }

        override suspend fun updateFileStatus(recordingId: Long, status: FileStatus) {
            recordings[recordingId]?.let {
                recordings[recordingId] = it.copy(fileStatus = status)
            }
        }

        override suspend fun updateStatusAndChecksum(recordingId: Long, status: FileStatus, checksum: String) {
            recordings[recordingId]?.let {
                recordings[recordingId] = it.copy(fileStatus = status, checksum = checksum)
            }
        }

        override suspend fun updateStatusChecksumAndReadyAt(recordingId: Long, status: FileStatus, checksum: String, readyAt: Long) {
            recordings[recordingId]?.let {
                recordings[recordingId] = it.copy(
                    fileStatus = status,
                    checksum = checksum,
                    readyAt = it.readyAt ?: readyAt
                )
            }
        }

        override fun getRecordingById(recordingId: Long): Flow<RecordingEntity?> =
            flowOf(recordings[recordingId])

        override suspend fun getRecordingByIdDirect(recordingId: Long): RecordingEntity? =
            recordings[recordingId]

        override suspend fun getRecordingBySourceKey(sourceKey: String): RecordingEntity? =
            recordings.values.firstOrNull { it.sourceKey == sourceKey }

        override fun getRecordingsByStatus(status: FileStatus): Flow<List<RecordingEntity>> =
            flowOf(recordings.values.filter { it.fileStatus == status })

        override suspend fun getStuckOrStabilizingRecordings(): List<RecordingEntity> =
            recordings.values.filter { it.fileStatus == FileStatus.STABILIZING || it.fileStatus == FileStatus.DETECTED }

        override suspend fun countRecordingsOlderThan(timestamp: Long): Int =
            recordings.values.count { it.detectedTimestamp < timestamp }

        override fun observePreSetupSkippedCount(firstEnabledTs: Long): Flow<Int> = flowOf(
            recordings.values.count {
                it.fileStatus == FileStatus.IGNORED &&
                    it.checksum == null &&
                    it.readyAt == null &&
                    it.detectedTimestamp < firstEnabledTs
            }
        )

        override suspend fun getPreSetupSkippedRecordings(firstEnabledTs: Long): List<RecordingEntity> =
            recordings.values
                .filter {
                    it.fileStatus == FileStatus.IGNORED &&
                        it.checksum == null &&
                        it.readyAt == null &&
                        it.detectedTimestamp < firstEnabledTs
                }
                .sortedByDescending { it.detectedTimestamp }

        override suspend fun getUnstartedPreSetupQueuedRecordings(firstEnabledTs: Long): List<RecordingEntity> =
            emptyList()

        override fun getAllRecordings(): Flow<List<RecordingEntity>> =
            flowOf(recordings.values.toList())

        override suspend fun delete(recording: RecordingEntity) {
            recordings.remove(recording.recordingId)
        }

        override suspend fun deleteAll() {
            recordings.clear()
        }
    }

    private class FakeUploadDao : UploadDao {
        val uploads = mutableMapOf<String, UploadEntity>()

        override suspend fun insertIgnore(upload: UploadEntity): Long {
            if (uploads.values.any { it.recordingId == upload.recordingId }) return -1L
            uploads[upload.uploadId] = upload
            return 1L
        }
        override suspend fun insert(upload: UploadEntity) { uploads[upload.uploadId] = upload }
        override suspend fun insertAll(uploads: List<UploadEntity>) {}
        override suspend fun update(upload: UploadEntity) {}
        override fun getUploadById(uploadId: String): Flow<UploadEntity?> = flowOf(uploads[uploadId])
        override suspend fun getUploadByIdSync(uploadId: String): UploadEntity? = uploads[uploadId]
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
        override suspend fun getNextPendingUpload(now: Long): UploadEntity? = uploads.values.firstOrNull()
        override suspend fun getNextPendingUploadExcluding(now: Long, excludedUploadIds: List<String>): UploadEntity? =
            uploads.values.firstOrNull { it.uploadId !in excludedUploadIds }
        override suspend fun getOldestEligiblePendingUpload(now: Long): UploadEntity? = getNextPendingUpload(now)
        override suspend fun getPendingUploadsCount(): Int = uploads.size
        override suspend fun getDuePendingUploadsCount(now: Long): Int = uploads.size
        override suspend fun getMinNextRetryAt(): Long? = null
        override suspend fun hasDueRetryPending(now: Long): Boolean = false
        override suspend fun getRetryPendingUploads(): List<UploadEntity> = emptyList()
        override suspend fun resetStuckUploads(cutoffTimestamp: Long): Int = 0
        override suspend fun updateStatusAndErrorWithoutIncrementingRetry(uploadId: String, status: UploadStatus, errorMessage: String?) {}
        override suspend fun markFailedWithFinalError(uploadId: String, errorMessage: String) {}
        override suspend fun markFailedWithFailureTimestamp(uploadId: String, errorMessage: String, lastFailureAt: Long) {}
        override suspend fun getUploadByRecordingId(recordingId: Long): UploadEntity? =
            uploads.values.firstOrNull { it.recordingId == recordingId }
        override fun getUploadsByStatus(status: UploadStatus): Flow<List<UploadEntity>> = flowOf(emptyList())
        override suspend fun countCompletedUploadsWithChecksum(checksum: String): Int = 0
        override fun getTotalRecordingsCount(): Flow<Int> = flowOf(uploads.size)
        override fun getUploadedCount(): Flow<Int> = flowOf(0)
        override fun getPendingCount(): Flow<Int> = flowOf(0)
        override fun getFailedCount(): Flow<Int> = flowOf(0)
        override fun getUploadedCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getPendingCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getFailedCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getLastSuccessfulBackupTimestamp(): Flow<Long?> = flowOf(null)
        override fun getLastSuccessfulBackupTimestampSince(minTimestamp: Long): Flow<Long?> = flowOf(null)
        override fun getUploadedTotalBytesSince(minTimestamp: Long): Flow<Long> = flowOf(0L)
        override fun getActiveUploading(): Flow<com.callvault.app.data.local.entity.RecordingWithUpload?> = flowOf(null)
        override fun getRecentCompletedBackups(minTimestamp: Long, limit: Int): Flow<List<com.callvault.app.data.local.entity.RecordingWithUpload>> = flowOf(emptyList())
        override fun getPagedHistory(): androidx.paging.PagingSource<Int, com.callvault.app.data.local.entity.RecordingWithUpload> =
            throw UnsupportedOperationException()
        override fun getPagedHistoryFiltered(status: UploadStatus): androidx.paging.PagingSource<Int, com.callvault.app.data.local.entity.RecordingWithUpload> =
            throw UnsupportedOperationException()
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailed(): Int = 0
        override fun getPagedHistoryWithFilters(status: UploadStatus?, startDate: Long?, endDate: Long?): androidx.paging.PagingSource<Int, com.callvault.app.data.local.entity.RecordingWithUpload> =
            throw UnsupportedOperationException()
        override fun getAllHistory(): Flow<List<com.callvault.app.data.local.entity.RecordingWithUpload>> = flowOf(emptyList())
        override fun getSkippedCount(): Flow<Int> = flowOf(0)
        override fun getPagedSkippedHistory(startDate: Long?, endDate: Long?): androidx.paging.PagingSource<Int, com.callvault.app.data.local.entity.RecordingWithUpload> =
            throw UnsupportedOperationException()
        override suspend fun deleteByRecordingId(recordingId: Long) {
            uploads.entries.removeAll { it.value.recordingId == recordingId }
        }
        override suspend fun deleteAll() { uploads.clear() }
    }

    private class FakeSettingsRepository : SettingsRepository {
        private val _flow = MutableStateFlow(
            AppSettings(
                googleAccountEmail = "user@example.com",
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                selectedFolderDisplayName = "Call Recordings",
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

        fun updateSettings(transform: (AppSettings) -> AppSettings) {
            _flow.value = transform(_flow.value)
        }

        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) { updateSettings { it.copy(backupEnabled = enabled) } }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {
            updateSettings { it.copy(selectedFolderUri = uri, selectedFolderDisplayName = displayName) }
        }
        override suspend fun setWifiOnly(wifiOnly: Boolean) {}
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setDriveFolderId(folderId: String?) {}
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {
            updateSettings { it.copy(backupExistingRecordings = includeExisting) }
        }
        override suspend fun setExistingBackfillPending(pending: Boolean) {
            updateSettings { it.copy(existingBackfillPending = pending) }
        }
        override suspend fun setNotifyNewRecordings(notify: Boolean) {}
        override suspend fun setNotifyDetected(notify: Boolean) {}
        override suspend fun setNotifyStarted(notify: Boolean) {}
        override suspend fun setNotifyCompleted(notify: Boolean) {}
        override suspend fun setNotifyFailed(notify: Boolean) {}
        override suspend fun setFlagSecureEnabled(enabled: Boolean) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {
            updateSettings {
                if (it.backupFirstEnabledTimestamp == 0L) it.copy(backupFirstEnabledTimestamp = timestamp) else it
            }
        }
        override suspend fun setLastScanTimestamp(timestamp: Long) {
            updateSettings { it.copy(lastScanTimestamp = timestamp) }
        }
        override suspend fun setGoogleWebClientId(id: String?) {
            updateSettings { it.copy(googleWebClientId = id) }
        }
    }

    @Test
    fun `runFullSweepSafetyNet deduplicates SAF extras already discovered by MediaStore with matching filename and size`() = runTest {
        val nowTs = 1_700_000_000_000L
        val fakeMediaStore = object : MediaStoreRecordingSource(dummyContext, DeviceProfileManager(dummyContext)) {
            override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
            override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = listOf(
                DiscoveredRecording("ms_50", "shared_call.m4a", "content://media/50", 4096L, "m4a", nowTs + 1000L, SourceType.MEDIASTORE)
            )
            override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = scan(config, 0L).take(limit)
        }
        val fakeSaf = object : SafRecordingSource(dummyContext) {
            override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
            override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = listOf(
                DiscoveredRecording("saf_dup", "shared_call.m4a", "content://tree/doc/shared", 4096L, "m4a", nowTs + 1000L, SourceType.SAF),
                DiscoveredRecording("saf_unique", "saf_unique.m4a", "content://tree/doc/unique", 8192L, "m4a", nowTs + 2000L, SourceType.SAF)
            )
        }
        val hybridAccessManager = FolderAccessManager(fakeMediaStore, fakeSaf, fakeSettingsRepo, notifHelper)
        val hybridScanner = RecordingScanner(hybridAccessManager, fakeRecordingDao, fakeSettingsRepo, stabilityChecker).apply {
            currentTimeMillisProvider = { nowTs + 5_000L }
        }
        fakeSettingsRepo.updateSettings {
            it.copy(
                backupEnabled = true,
                selectedFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall",
                backupFirstEnabledTimestamp = nowTs
            )
        }

        val recovered = hybridScanner.runFullSweepSafetyNet()

        assertThat(recovered).isEqualTo(2)
        assertThat(fakeRecordingDao.recordings.values.map { it.sourceKey })
            .containsExactly("ms_50", "saf_unique")
    }

    private class FakeGoogleAuthManager : GoogleAuthManager {
        private val _state = MutableStateFlow(AuthState.CONNECTED)
        override val authState: StateFlow<AuthState> = _state.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult =
            AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult =
            SilentTokenResult.Token("tok")
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _state.value = state }
        override suspend fun disconnect(context: Context) { _state.value = AuthState.DISCONNECTED }
    }

    private class FakeDriveRepo : DriveRepository {
        override suspend fun ensureBackupFolder(accessToken: String): Result<String> = Result.success("callvault")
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
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("drive_id", filename, fileSize))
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
        ): Result<DriveUploadResult> = Result.success(DriveUploadResult("drive_id", filename, fileSize))
    }
}
