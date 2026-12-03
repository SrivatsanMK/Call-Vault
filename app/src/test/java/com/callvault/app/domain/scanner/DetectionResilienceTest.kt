package com.callvault.app.domain.scanner

import android.app.Activity
import android.app.Application
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.CallVaultDatabase
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.SourceType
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
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * End-to-end resilience tests against real Room DAOs ([CallVaultDatabase], [PendingSeenDao],
 * [RecordingDao], [UploadDao]), real [MediaStoreRecordingSource] SQL filter generation,
 * real [RecordingScanner], and a deterministic fake clock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DetectionResilienceTest {

    private val testDispatcher = StandardTestDispatcher()
    private val baseTime = 1_700_000_000_000L
    private var fakeNow = baseTime

    private lateinit var context: Context
    private lateinit var db: CallVaultDatabase
    private lateinit var settingsRepo: FakeSettingsRepo
    private lateinit var mediaRows: MutableList<MediaRow>
    private lateinit var mediaSource: InMemoryMediaStoreSource
    private lateinit var stabilityChecker: StabilityChecker
    private lateinit var scanner: RecordingScanner

    private val probedUris = mutableListOf<String>()
    private val checksummedUris = mutableListOf<String>()
    private val loggedReasonCodes = mutableListOf<PipelineReasonCode>()

    private data class MediaRow(
        val id: Long,
        val displayName: String,
        val sizeBytes: Long,
        val dateAddedSec: Long,
        val dateModifiedSec: Long,
        val relativePath: String = "Recordings/Call/",
        val isPending: Int = 0
    )

    @Before
    fun setUp() {
        fakeNow = baseTime
        probedUris.clear()
        checksummedUris.clear()
        loggedReasonCodes.clear()
        mediaRows = mutableListOf()

        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, CallVaultDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsRepo = FakeSettingsRepo(
            AppSettings(
                googleAccountEmail = "user@example.com",
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call",
                selectedFolderDisplayName = "Call Recordings",
                driveFolderId = "drive_folder_1",
                backupExistingRecordings = false,
                backupFirstEnabledTimestamp = baseTime - 10L * 24L * 60L * 60L * 1000L
            )
        )

        val notifHelper = object : NotificationHelper(context, settingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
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
                loggedReasonCodes.add(reasonCode)
            }
        }
        val authManager = FakeAuthManager()
        val driveRepo = FakeDriveRepo()
        val processor = UploadProcessor(
            context = context,
            uploadDao = db.uploadDao(),
            recordingDao = db.recordingDao(),
            driveRepository = driveRepo,
            googleAuthManager = authManager,
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper,
            pipelineEventLogger = logger
        ).apply {
            ioDispatcher = testDispatcher
            delayProvider = { ms -> fakeNow += ms }
            currentTimeMillisProvider = { fakeNow }
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }

        stabilityChecker = StabilityChecker(
            context = context,
            recordingDao = db.recordingDao(),
            uploadDao = db.uploadDao(),
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper,
            googleAuthManager = authManager,
            driveRepository = driveRepo,
            uploadProcessor = processor,
            pipelineEventLogger = logger
        ).apply {
            ioDispatcher = testDispatcher
            delayProvider = { ms -> fakeNow += ms }
            currentTimeMillisProvider = { fakeNow }
            onStabilityCheckEnqueued = { _, _ -> }
            onUploadWorkScheduled = { }
            fileProbeOverride = { uri, _ ->
                probedUris.add(uri)
                val id = uri.substringAfterLast("/").toLongOrNull()
                val row = mediaRows.firstOrNull { it.id == id }
                if (row == null) {
                    StabilityChecker.FileSample(exists = false, sizeBytes = 0L, lastModifiedMillis = 0L, isPending = false)
                } else {
                    StabilityChecker.FileSample(
                        exists = true,
                        sizeBytes = row.sizeBytes,
                        lastModifiedMillis = row.dateModifiedSec * 1000L,
                        isPending = row.isPending != 0
                    )
                }
            }
            canOpenReadableOverride = { true }
            durationExtractorOverride = { 15_000L }
            checksumOverride = { uri ->
                checksummedUris.add(uri)
                "sha_${uri.substringAfterLast("/")}"
            }
        }

        mediaSource = InMemoryMediaStoreSource(context, DeviceProfileManager(context), mediaRows)
        val folderAccessManager = FolderAccessManager(
            mediaStoreSource = mediaSource,
            safSource = SafRecordingSource(context),
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper
        ).apply {
            customActiveSource = mediaSource
        }

        scanner = RecordingScanner(
            folderAccessManager = folderAccessManager,
            recordingDao = db.recordingDao(),
            settingsRepository = settingsRepo,
            stabilityChecker = stabilityChecker,
            pipelineEventLogger = logger,
            pendingSeenDao = db.pendingSeenDao(),
            uploadDao = db.uploadDao()
        ).apply {
            ioDispatcher = testDispatcher
            currentTimeMillisProvider = { fakeNow }
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `pending file with old modified time and older media ID is remembered in pending_seen and picked up on publish without early upload`() = runTest(testDispatcher) {
        val tScan1 = baseTime
        val oldTimeSec = (tScan1 - 2L * 60L * 60L * 1000L) / 1000L
        val nowSec = tScan1 / 1000L

        mediaRows.addAll(
            listOf(
                MediaRow(
                    id = 50L,
                    displayName = "pending_call.m4a",
                    sizeBytes = 32_768L,
                    dateAddedSec = oldTimeSec,
                    dateModifiedSec = oldTimeSec,
                    isPending = 1
                ),
                MediaRow(
                    id = 200L,
                    displayName = "published_call.m4a",
                    sizeBytes = 32_768L,
                    dateAddedSec = nowSec,
                    dateModifiedSec = nowSec,
                    isPending = 0
                )
            )
        )

        // Scan 1: pending id=50 tracked in pending_seen & NOT uploaded; id=200 published & uploaded; lastSeenMaxMediaId=200
        scanner.scanNow()

        assertThat(db.pendingSeenDao().getAllMediaIds()).containsExactly(50L)
        assertThat(db.recordingDao().getRecordingBySourceKey("ms_50")).isNull()
        val rec200 = db.recordingDao().getRecordingBySourceKey("ms_200")
        assertThat(rec200?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(db.uploadDao().getUploadByRecordingId(rec200!!.recordingId)?.uploadStatus)
            .isEqualTo(UploadStatus.COMPLETED)
        assertThat(settingsRepo.settings.first().lastSeenMaxMediaId).isEqualTo(200L)

        // Advance time 1 hour and publish id=50 while keeping its OLD DATE_ADDED and OLD DATE_MODIFIED (< since)
        // AND notice id=50 < lastSeenMaxMediaId=200! Only pending_seen _ID IN (50) can surface it in delta scan!
        fakeNow += 60L * 60L * 1000L
        mediaRows[0] = mediaRows[0].copy(isPending = 0)

        scanner.scanNow()

        val rec50 = db.recordingDao().getRecordingBySourceKey("ms_50")
        assertThat(rec50).isNotNull()
        assertThat(rec50?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(db.uploadDao().getUploadByRecordingId(rec50!!.recordingId)?.uploadStatus)
            .isEqualTo(UploadStatus.COMPLETED)
        assertThat(db.pendingSeenDao().getAllMediaIds()).isEmpty()
    }

    @Test
    fun `recording added during active scan whose mtime predates scan completion or trigger is lost is caught cleanly on next delta scan`() = runTest(testDispatcher) {
        val tScan1 = baseTime
        val nowSec = tScan1 / 1000L
        mediaRows.add(
            MediaRow(
                id = 100L,
                displayName = "initial_call.m4a",
                sizeBytes = 24_576L,
                dateAddedSec = nowSec,
                dateModifiedSec = nowSec,
                isPending = 0
            )
        )
        scanner.scanNow()
        assertThat(settingsRepo.settings.first().lastSeenMaxMediaId).isEqualTo(100L)

        // Simulate Scan 2 running while a new recording arrives mid-scan whose DATE_MODIFIED is 3 minutes older
        // than when Scan 2 finally finishes updating lastScanTimestamp, and the trigger during Scan 2 was lost.
        val scanStarted = CompletableDeferred<Unit>()
        val allowScanFinish = CompletableDeferred<Unit>()
        mediaSource.onBeforePublishedQuery = {
            if (!scanStarted.isCompleted) {
                scanStarted.complete(Unit)
                allowScanFinish.await()
            }
        }

        val scanJob = async { scanner.scanNow() }
        scanStarted.await()

        // While scan 2 is running, advance clock 3 minutes and drop a recording whose mtime was 2 minutes before lastScan
        // AND id=150 > lastSeenMaxMediaId=100 (or even with old id=99 within 10m window!)
        fakeNow += 3L * 60L * 1000L
        mediaRows.add(
            MediaRow(
                id = 150L,
                displayName = "missed_trigger_call.m4a",
                sizeBytes = 24_576L,
                dateAddedSec = nowSec + 10L,
                dateModifiedSec = nowSec - 120L, // 2 min before Scan 1, 5 min before Scan 2 finish
                isPending = 0
            )
        )
        allowScanFinish.complete(Unit)
        scanJob.await()

        // Scan 2 stored lastScanTimestamp = baseTime + 3m (plus fast path delay), after missed_trigger_call.m4a's mtime!
        // Next delta scan must STILL find ms_150 via (_ID > lastSeenMaxMediaId OR DATE_ADDED >= since OR DATE_MODIFIED >= since)
        mediaSource.onBeforePublishedQuery = null
        fakeNow += 120_000L // Old 60s window would have missed nowSec - 120L!
        scanner.scanNow()

        val rec150 = db.recordingDao().getRecordingBySourceKey("ms_150")
        assertThat(rec150).isNotNull()
        assertThat(rec150?.fileStatus).isEqualTo(FileStatus.READY)
    }

    @Test
    fun `safety-net full sweep inserts missing 7-day files, skips hashing known items, backfills READY without upload, and avoids duplicates`() = runTest(testDispatcher) {
        val recentSec = (fakeNow - 3L * 24L * 60L * 60L * 1000L) / 1000L
        val tooOldSec = (fakeNow - 20L * 24L * 60L * 60L * 1000L) / 1000L
        settingsRepo.update {
            it.copy(
                backupExistingRecordings = true,
                lastSeenMaxMediaId = 500L, // Deliberately ahead of ms_302 to prove fullSweep ignores _ID watermark
                lastScanTimestamp = fakeNow
            )
        }

        // Seed existing READY recording ms_300 WITH upload row -> known, must NEVER be hashed/probed/duplicated
        val id300 = db.recordingDao().insertIgnore(
            RecordingEntity(
                originalFilename = "known_with_upload.m4a",
                localFileReference = "content://media/external/audio/media/300",
                fileSize = 24_576L,
                fileFormat = "m4a",
                detectedTimestamp = recentSec * 1000L,
                fileStatus = FileStatus.READY,
                checksum = "sha_300",
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "ms_300"
            )
        )
        db.uploadDao().insertIgnore(
            com.callvault.app.data.local.entity.UploadEntity(
                uploadId = "up_300",
                recordingId = id300,
                uploadStatus = UploadStatus.COMPLETED,
                uploadCompletedAt = fakeNow
            )
        )

        // Seed orphaned READY recording ms_301 WITHOUT an upload row -> must be backfilled with WAITING
        val id301 = db.recordingDao().insertIgnore(
            RecordingEntity(
                originalFilename = "ready_missing_upload.m4a",
                localFileReference = "content://media/external/audio/media/301",
                fileSize = 24_576L,
                fileFormat = "m4a",
                detectedTimestamp = recentSec * 1000L,
                fileStatus = FileStatus.READY,
                checksum = "sha_301",
                sourceType = SourceType.MEDIASTORE,
                sourceKey = "ms_301"
            )
        )

        mediaRows.addAll(
            listOf(
                MediaRow(300L, "known_with_upload.m4a", 24_576L, recentSec, recentSec),
                MediaRow(301L, "ready_missing_upload.m4a", 24_576L, recentSec, recentSec),
                MediaRow(302L, "missed_3days_ago.m4a", 24_576L, recentSec, recentSec),
                MediaRow(303L, "too_old_20days.m4a", 24_576L, tooOldSec, tooOldSec)
            )
        )

        val recovered = scanner.runFullSweepSafetyNet()

        // 1 missing file (ms_302) + 1 upload backfill (ms_301) = 2 recovered
        assertThat(recovered).isEqualTo(2)

        // Known ms_300 & ms_301 were NOT probed or hashed during sweep!
        assertThat(probedUris).doesNotContain("content://media/external/audio/media/300")
        assertThat(checksummedUris).doesNotContain("content://media/external/audio/media/300")
        assertThat(checksummedUris).doesNotContain("content://media/external/audio/media/301")

        // Orphaned ms_301 now has WAITING upload row
        val backfilledUpload = db.uploadDao().getUploadByRecordingId(id301)
        assertThat(backfilledUpload).isNotNull()
        assertThat(backfilledUpload?.uploadStatus).isEqualTo(UploadStatus.WAITING)

        // Missing ms_302 was inserted, stabilized, and uploaded
        val rec302 = db.recordingDao().getRecordingBySourceKey("ms_302")
        assertThat(rec302?.fileStatus).isEqualTo(FileStatus.READY)
        assertThat(db.uploadDao().getUploadByRecordingId(rec302!!.recordingId)?.uploadStatus)
            .isEqualTo(UploadStatus.COMPLETED)

        // 20-day-old file stays outside bounded 7-day sweep
        assertThat(db.recordingDao().getRecordingBySourceKey("ms_303")).isNull()

        // Re-running sweep creates ZERO duplicates
        val secondSweep = scanner.runFullSweepSafetyNet()
        assertThat(secondSweep).isEqualTo(0)
        assertThat(db.recordingDao().getAllSourceKeys()).containsExactly("ms_300", "ms_301", "ms_302")
    }

    private class InMemoryMediaStoreSource(
        context: Context,
        deviceProfileManager: DeviceProfileManager,
        private val rows: List<MediaRow>
    ) : MediaStoreRecordingSource(context, deviceProfileManager) {

        var onBeforePublishedQuery: (suspend () -> Unit)? = null

        override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK

        override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<com.callvault.app.domain.source.DiscoveredRecording> {
            onBeforePublishedQuery?.invoke()
            return super.scan(config, sinceTimestamp)
        }

        override fun queryMediaStorePending(
            collection: Uri?,
            projection: Array<String>,
            selection: String,
            selectionArgs: Array<String>,
            sortOrder: String
        ): Cursor? {
            if (collection != MediaStore.Audio.Media.EXTERNAL_CONTENT_URI) {
                return buildCursor(projection, emptyList())
            }
            val pathPattern = selectionArgs.getOrNull(1)?.trim('%').orEmpty()
            val matched = rows.filter { row ->
                row.isPending == 1 && (pathPattern.isEmpty() || row.relativePath.contains(pathPattern, ignoreCase = true))
            }.sortedByDescending { it.id }
            return buildCursor(projection, matched)
        }

        override fun queryMediaStore(
            collection: Uri?,
            projection: Array<String>,
            selection: String,
            selectionArgs: Array<String>,
            sortOrder: String,
            limit: Int?
        ): Cursor? {
            if (collection != MediaStore.Audio.Media.EXTERNAL_CONTENT_URI) {
                return buildCursor(projection, emptyList())
            }

            // Interpret generated SQL from buildPublishedSelection directly
            var argIndex = 0
            val pendingTarget = selectionArgs[argIndex++].toInt()
            val relPathNeedle = if (selection.contains("LIKE ?")) selectionArgs[argIndex++].trim('%') else ""

            val remainingOrPart = selection.substringAfter(" AND (", missingDelimiterValue = "")
            val hasIdGreater = remainingOrPart.contains("${MediaStore.Audio.Media._ID} > ?")
            val minId = if (hasIdGreater) selectionArgs[argIndex++].toLong() else null
            val sinceAdded = if (remainingOrPart.contains("${MediaStore.Audio.Media.DATE_ADDED} >= ?")) {
                selectionArgs[argIndex++].toLong()
            } else null
            val sinceModified = if (remainingOrPart.contains("${MediaStore.Audio.Media.DATE_MODIFIED} >= ?")) {
                selectionArgs[argIndex++].toLong()
            } else null
            val pendingInIds = if (remainingOrPart.contains("${MediaStore.Audio.Media._ID} IN (")) {
                selectionArgs.drop(argIndex).mapNotNull { it.toLongOrNull() }.toSet()
            } else emptySet()

            val filtered = rows.filter { row ->
                val matchesBase = row.isPending == pendingTarget &&
                    (relPathNeedle.isEmpty() || row.relativePath.contains(relPathNeedle, ignoreCase = true))
                if (!matchesBase) return@filter false
                if (remainingOrPart.isEmpty()) return@filter true

                val byId = minId != null && row.id > minId
                val byAdded = sinceAdded != null && row.dateAddedSec >= sinceAdded
                val byMod = sinceModified != null && row.dateModifiedSec >= sinceModified
                val byPendingIn = row.id in pendingInIds
                byId || byAdded || byMod || byPendingIn
            }.sortedByDescending { it.dateModifiedSec }
                .let { if (limit != null) it.take(limit) else it }

            return buildCursor(projection, filtered)
        }

        private fun buildCursor(projection: Array<String>, matched: List<MediaRow>): Cursor {
            var idx = -1
            val handler = InvocationHandler { _, method, args ->
                when (method.name) {
                    "moveToNext" -> {
                        idx++
                        idx < matched.size
                    }
                    "getColumnIndex" -> projection.indexOf(args[0] as String)
                    "getColumnIndexOrThrow" -> {
                        val pos = projection.indexOf(args[0] as String)
                        if (pos < 0) throw IllegalArgumentException("Missing column ${args[0]}")
                        pos
                    }
                    "getLong" -> {
                        val row = matched[idx]
                        when (projection[args[0] as Int]) {
                            MediaStore.Audio.Media._ID, MediaStore.Files.FileColumns._ID -> row.id
                            MediaStore.Audio.Media.SIZE, MediaStore.Files.FileColumns.SIZE -> row.sizeBytes
                            MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Files.FileColumns.DATE_MODIFIED -> row.dateModifiedSec
                            MediaStore.Audio.Media.DATE_ADDED, MediaStore.Files.FileColumns.DATE_ADDED -> row.dateAddedSec
                            else -> 0L
                        }
                    }
                    "getInt" -> {
                        val row = matched[idx]
                        when (projection[args[0] as Int]) {
                            MediaStore.Audio.Media.IS_PENDING, MediaStore.Files.FileColumns.IS_PENDING -> row.isPending
                            else -> 0
                        }
                    }
                    "getString" -> {
                        val row = matched[idx]
                        when (projection[args[0] as Int]) {
                            MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Files.FileColumns.DISPLAY_NAME -> row.displayName
                            MediaStore.Audio.Media.RELATIVE_PATH, MediaStore.Files.FileColumns.RELATIVE_PATH -> row.relativePath
                            else -> ""
                        }
                    }
                    "close" -> Unit
                    else -> null
                }
            }
            return Proxy.newProxyInstance(
                Cursor::class.java.classLoader,
                arrayOf(Cursor::class.java),
                handler
            ) as Cursor
        }
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        fun update(transform: (AppSettings) -> AppSettings) { _flow.value = transform(_flow.value) }
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) { update { it.copy(backupEnabled = enabled) } }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) {}
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setDriveFolderId(folderId: String?) {}
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) { update { it.copy(backupExistingRecordings = includeExisting) } }
        override suspend fun setNotifyNewRecordings(notify: Boolean) {}
        override suspend fun setNotifyDetected(notify: Boolean) {}
        override suspend fun setNotifyStarted(notify: Boolean) {}
        override suspend fun setNotifyCompleted(notify: Boolean) {}
        override suspend fun setNotifyFailed(notify: Boolean) {}
        override suspend fun setFlagSecureEnabled(enabled: Boolean) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {
            update { if (it.backupFirstEnabledTimestamp == 0L) it.copy(backupFirstEnabledTimestamp = timestamp) else it }
        }
        override suspend fun setLastScanTimestamp(timestamp: Long) { update { it.copy(lastScanTimestamp = timestamp) } }
        override suspend fun setLastSeenMaxMediaId(mediaId: Long) { update { it.copy(lastSeenMaxMediaId = mediaId) } }
        override suspend fun setLastUploadRunTimestamp(timestamp: Long) { update { it.copy(lastUploadRunTimestamp = timestamp) } }
        override suspend fun setGoogleWebClientId(id: String?) {}
    }

    private class FakeAuthManager : GoogleAuthManager {
        private val _state = MutableStateFlow(AuthState.CONNECTED)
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
        override suspend fun ensureBackupFolder(accessToken: String) = Result.success("drive_folder_1")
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
        ) = Result.success(DriveUploadResult("drive_$filename", filename, fileSize))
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
        ) = Result.success(DriveUploadResult("drive_$filename", filename, fileSize))
    }
}
