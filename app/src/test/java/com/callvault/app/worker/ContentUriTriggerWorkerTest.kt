package com.callvault.app.worker

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ContentUriTriggerWorkerTest {

    private lateinit var context: Context
    private lateinit var settingsRepo: FakeSettingsRepo
    private lateinit var recordingScanner: RecordingScanner
    private lateinit var recordedRunTypes: MutableList<WorkerRunType>
    private lateinit var entryPoint: WorkerEntryPoint
    private var rearmCount = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settingsRepo = FakeSettingsRepo(
            AppSettings(
                backupEnabled = true,
                selectedFolderUri = "Recordings/Call"
            )
        )
        recordingScanner = mockk(relaxed = true) {
            coEvery { scanNow() } returns 0
        }
        recordedRunTypes = mutableListOf()
        val bgRepo = object : BackgroundActivityRepository {
            override fun observeLast7Days(): Flow<BackgroundActivitySummary> = flowOf(BackgroundActivitySummary())
            override suspend fun recordWorkerRun(type: WorkerRunType) {
                recordedRunTypes.add(type)
            }
        }
        entryPoint = object : WorkerEntryPoint {
            override fun recordingScanner(): RecordingScanner = recordingScanner
            override fun stabilityChecker(): StabilityChecker = mockk(relaxed = true)
            override fun notificationHelper(): NotificationHelper = mockk(relaxed = true)
            override fun settingsRepository(): SettingsRepository = settingsRepo
            override fun googleAuthManager(): GoogleAuthManager = mockk(relaxed = true)
            override fun uploadDao(): UploadDao = mockk(relaxed = true)
            override fun backgroundActivityRepository(): BackgroundActivityRepository = bgRepo
            override fun retryScheduler(): RetryScheduler = mockk(relaxed = true)
            override fun pipelineEventLogger(): com.callvault.app.domain.diagnostics.PipelineEventLogger =
                com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
            override fun uploadWatchdog(): com.callvault.app.domain.usecase.UploadWatchdog = mockk(relaxed = true)
            override fun pendingTooLongDetector(): com.callvault.app.domain.usecase.PendingTooLongDetector = mockk(relaxed = true)
        }
        rearmCount = 0
        WorkScheduler.onContentTriggerScheduledForTest = { rearmCount++ }
    }

    @After
    fun tearDown() {
        WorkScheduler.onContentTriggerScheduledForTest = null
    }

    @Test
    fun `unrelated triggered URIs skip full scan, increment skipped counter, and re-arm trigger`() = runTest {
        val triggeredUris = listOf(
            Uri.parse("content://media/external/audio/media/501"),
            Uri.parse("content://media/external_primary/audio/media/502")
        )
        val queriedBatches = mutableListOf<List<Long>>()

        val worker = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .setTriggeredContentUris(triggeredUris)
            .build()
            .apply {
                entryPointOverride = entryPoint
                audioQueryOverride = { ids ->
                    queriedBatches.add(ids)
                    ContentUriTriggerWorker.TriggeredMediaQueryResult.Resolved(
                        listOf(
                            ContentUriTriggerWorker.TriggeredAudioItem(501L, "Music/", "song.mp3"),
                            ContentUriTriggerWorker.TriggeredAudioItem(
                                502L,
                                "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/",
                                "PTT-20261126-WA0001.opus"
                            )
                        )
                    )
                }
            }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(queriedBatches).containsExactly(listOf(501L, 502L))
        coVerify(exactly = 0) { recordingScanner.scanNow() }
        assertThat(recordedRunTypes).containsExactly(
            WorkerRunType.CONTENT_TRIGGER,
            WorkerRunType.CONTENT_TRIGGER_SKIPPED_UNRELATED
        ).inOrder()
        assertThat(rearmCount).isEqualTo(1)
    }

    @Test
    fun `matching triggered URI runs scan without incrementing skipped counter`() = runTest {
        val triggeredUris = listOf(
            Uri.parse("content://media/external/audio/media/701"),
            Uri.parse("content://media/external/audio/media/702")
        )

        val worker = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .setTriggeredContentUris(triggeredUris)
            .build()
            .apply {
                entryPointOverride = entryPoint
                audioQueryOverride = {
                    ContentUriTriggerWorker.TriggeredMediaQueryResult.Resolved(
                        listOf(
                            ContentUriTriggerWorker.TriggeredAudioItem(701L, "Music/", "track.mp3"),
                            ContentUriTriggerWorker.TriggeredAudioItem(702L, "Recordings/Call/", "Call_01.m4a")
                        )
                    )
                }
            }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        coVerify(exactly = 1) { recordingScanner.scanNow() }
        assertThat(recordedRunTypes).containsExactly(WorkerRunType.CONTENT_TRIGGER)
        assertThat(rearmCount).isEqualTo(1)
    }

    @Test
    fun `generic base URI falls back to normal scan and re-arms`() = runTest {
        val baseUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            ?: Uri.parse("content://media/external/audio/media")
        var queryCalls = 0

        val worker = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .setTriggeredContentUris(listOf(baseUri))
            .build()
            .apply {
                entryPointOverride = entryPoint
                audioQueryOverride = {
                    queryCalls++
                    ContentUriTriggerWorker.TriggeredMediaQueryResult.Unresolvable
                }
            }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(queryCalls).isEqualTo(0)
        coVerify(exactly = 1) { recordingScanner.scanNow() }
        assertThat(recordedRunTypes).containsExactly(WorkerRunType.CONTENT_TRIGGER)
        assertThat(rearmCount).isEqualTo(1)
    }

    @Test
    fun `unresolvable changed IDs fall back to normal scan`() = runTest {
        val worker = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .setTriggeredContentUris(listOf(Uri.parse("content://media/external/audio/media/888")))
            .build()
            .apply {
                entryPointOverride = entryPoint
                audioQueryOverride = { ContentUriTriggerWorker.TriggeredMediaQueryResult.Unresolvable }
            }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        coVerify(exactly = 1) { recordingScanner.scanNow() }
        assertThat(recordedRunTypes).containsExactly(WorkerRunType.CONTENT_TRIGGER)
        assertThat(rearmCount).isEqualTo(1)
    }

    @Test
    fun `doWork skips scanning when backup is disabled or folder is blank and still re-arms`() = runTest {
        settingsRepo.setBackupEnabled(false)
        val disabledWorker = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .setTriggeredContentUris(listOf(Uri.parse("content://media/external/audio/media/1")))
            .build()
            .apply { entryPointOverride = entryPoint }

        assertThat(disabledWorker.doWork()).isEqualTo(ListenableWorker.Result.success())

        settingsRepo.setBackupEnabled(true)
        settingsRepo.setSelectedFolderUri("   ", null)
        val blankFolderWorker = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .setTriggeredContentUris(listOf(Uri.parse("content://media/external/audio/media/2")))
            .build()
            .apply { entryPointOverride = entryPoint }

        assertThat(blankFolderWorker.doWork()).isEqualTo(ListenableWorker.Result.success())

        coVerify(exactly = 0) { recordingScanner.scanNow() }
        assertThat(rearmCount).isEqualTo(2)
    }

    @Test
    fun `doWork re-arms trigger BEFORE calling scanNow even if scanNow throws`() = runTest {
        val timeline = mutableListOf<String>()
        WorkScheduler.onContentTriggerScheduledForTest = {
            rearmCount++
            timeline.add("rearm")
        }
        coEvery { recordingScanner.scanNow() } coAnswers {
            timeline.add("scan_start")
            throw RuntimeException("simulated scan failure")
        }

        val worker = TestListenableWorkerBuilder<ContentUriTriggerWorker>(context)
            .build()
            .apply { entryPointOverride = entryPoint }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(timeline).containsExactly("rearm", "scan_start").inOrder()
        assertThat(rearmCount).isEqualTo(1)
    }

    private class FakeSettingsRepo(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) { _flow.value = _flow.value.copy(backupEnabled = enabled) }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {
            _flow.value = _flow.value.copy(selectedFolderUri = uri, selectedFolderDisplayName = displayName)
        }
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
        override suspend fun setGoogleWebClientId(id: String?) {}
    }
}
