package com.callvault.app.worker

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReconciliationWorkerTest {

    private lateinit var context: Context
    private lateinit var authStateFlow: MutableStateFlow<AuthState>
    private lateinit var authManager: GoogleAuthManager
    private lateinit var notificationHelper: NotificationHelper
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var recordingScanner: RecordingScanner
    private lateinit var uploadDao: UploadDao
    private lateinit var uploadWatchdog: com.callvault.app.domain.usecase.UploadWatchdog
    private lateinit var pendingTooLongDetector: com.callvault.app.domain.usecase.PendingTooLongDetector
    private lateinit var recordedRunTypes: MutableList<WorkerRunType>
    private lateinit var entryPoint: WorkerEntryPoint

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        authStateFlow = MutableStateFlow(AuthState.EXPIRED)
        authManager = mockk(relaxed = true) {
            every { authState } returns authStateFlow
            coEvery { awaitInitialized() } coAnswers { authStateFlow.value }
            every { setAuthState(any()) } answers {
                authStateFlow.value = firstArg()
            }
        }
        notificationHelper = mockk(relaxed = true)
        settingsRepository = mockk(relaxed = true) {
            every { settings } returns flowOf(
                AppSettings(
                    googleAccountEmail = "user@example.com",
                    backupEnabled = true,
                    selectedFolderUri = "content://folder"
                )
            )
        }
        recordingScanner = mockk(relaxed = true) {
            coEvery { scanNow() } returns 0
        }
        uploadDao = mockk(relaxed = true) {
            coEvery { getPendingUploadsCount() } returns 2
            coEvery { getDuePendingUploadsCount(any()) } returns 2
        }
        val stabilityChecker = mockk<StabilityChecker>(relaxed = true)
        recordedRunTypes = mutableListOf()
        val backgroundActivityRepo = object : BackgroundActivityRepository {
            override fun observeLast7Days(): Flow<BackgroundActivitySummary> = flowOf(BackgroundActivitySummary())
            override suspend fun recordWorkerRun(type: WorkerRunType) {
                recordedRunTypes.add(type)
            }
        }
        val mockRetryScheduler = mockk<RetryScheduler>(relaxed = true)
        uploadWatchdog = mockk(relaxed = true) {
            coEvery { checkAndKickIfStalled() } returns false
        }
        pendingTooLongDetector = mockk(relaxed = true) {
            coEvery { checkAndRecover() } returns com.callvault.app.domain.usecase.PendingTooLongDetector.DetectionOutcome()
        }
        entryPoint = object : WorkerEntryPoint {
            override fun recordingScanner(): RecordingScanner = recordingScanner
            override fun stabilityChecker(): StabilityChecker = stabilityChecker
            override fun notificationHelper(): NotificationHelper = notificationHelper
            override fun settingsRepository(): SettingsRepository = settingsRepository
            override fun googleAuthManager(): GoogleAuthManager = authManager
            override fun uploadDao(): UploadDao = uploadDao
            override fun backgroundActivityRepository(): BackgroundActivityRepository = backgroundActivityRepo
            override fun retryScheduler(): RetryScheduler = mockRetryScheduler
            override fun pipelineEventLogger(): com.callvault.app.domain.diagnostics.PipelineEventLogger =
                com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
            override fun uploadWatchdog(): com.callvault.app.domain.usecase.UploadWatchdog = uploadWatchdog
            override fun pendingTooLongDetector(): com.callvault.app.domain.usecase.PendingTooLongDetector = pendingTooLongDetector
        }
    }

    @Test
    fun `auto-recovery when EXPIRED succeeds sets CONNECTED, cancels notification, and re-enqueues queue`() = runTest {
        coEvery { authManager.getSilentAccessToken(any()) } returns SilentTokenResult.Token("recovered_tok")
        val enqueuedPolicies = mutableListOf<ExistingWorkPolicy>()

        val worker = TestListenableWorkerBuilder<ReconciliationWorker>(context).build().apply {
            entryPointOverride = entryPoint
            uploadEnqueueOverride = { _, _, policy -> enqueuedPolicies.add(policy) }
        }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(authStateFlow.value).isEqualTo(AuthState.CONNECTED)
        verify(exactly = 1) { notificationHelper.cancelAuthRequired() }
        assertThat(enqueuedPolicies).containsExactly(ExistingWorkPolicy.APPEND_OR_REPLACE)
    }

    @Test
    fun `auto-recovery when EXPIRED hits transient NetworkError leaves state EXPIRED and does not re-enqueue`() = runTest {
        coEvery { authManager.getSilentAccessToken(any()) } returns SilentTokenResult.NetworkError("Offline")
        val enqueuedPolicies = mutableListOf<ExistingWorkPolicy>()

        val worker = TestListenableWorkerBuilder<ReconciliationWorker>(context).build().apply {
            entryPointOverride = entryPoint
            uploadEnqueueOverride = { _, _, policy -> enqueuedPolicies.add(policy) }
        }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(authStateFlow.value).isEqualTo(AuthState.EXPIRED)
        verify(exactly = 0) { notificationHelper.cancelAuthRequired() }
        assertThat(enqueuedPolicies).isEmpty()
        assertThat(recordedRunTypes).containsExactly(WorkerRunType.RECONCILIATION)
    }

    @Test
    fun `skips silent auth auto-recovery when AuthState is CONNECTED or DISCONNECTED`() = runTest {
        authStateFlow.value = AuthState.CONNECTED
        val connectedWorker = TestListenableWorkerBuilder<ReconciliationWorker>(context).build().apply {
            entryPointOverride = entryPoint
            uploadEnqueueOverride = { _, _, _ -> }
        }
        val connectedResult = connectedWorker.doWork()
        assertThat(connectedResult).isEqualTo(ListenableWorker.Result.success())

        authStateFlow.value = AuthState.DISCONNECTED
        val disconnectedWorker = TestListenableWorkerBuilder<ReconciliationWorker>(context).build().apply {
            entryPointOverride = entryPoint
            uploadEnqueueOverride = { _, _, _ -> }
        }
        val disconnectedResult = disconnectedWorker.doWork()
        assertThat(disconnectedResult).isEqualTo(ListenableWorker.Result.success())

        coVerify(exactly = 0) { authManager.getSilentAccessToken(any()) }
        assertThat(recordedRunTypes).containsExactly(
            WorkerRunType.RECONCILIATION,
            WorkerRunType.RECONCILIATION
        )
    }

    @Test
    fun `doWork runs full sweep safety net and delegates stall recovery to UploadWatchdog`() = runTest {
        authStateFlow.value = AuthState.CONNECTED
        coEvery { uploadWatchdog.checkAndKickIfStalled() } returns true
        val enqueuedPolicies = mutableListOf<ExistingWorkPolicy>()

        val worker = TestListenableWorkerBuilder<ReconciliationWorker>(context).build().apply {
            entryPointOverride = entryPoint
            uploadEnqueueOverride = { _, _, policy -> enqueuedPolicies.add(policy) }
        }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        coVerify(exactly = 1) { recordingScanner.scanNow() }
        coVerify(exactly = 1) { recordingScanner.runFullSweepSafetyNet() }
        coVerify(exactly = 1) { pendingTooLongDetector.checkAndRecover() }
        coVerify(exactly = 1) { uploadWatchdog.checkAndKickIfStalled() }
        assertThat(enqueuedPolicies).isEmpty() // watchdog already kicked expedited REPLACE
    }

    @Test
    fun `doWork uses PendingTooLongDetector expedited kick without double-kicking UploadWatchdog`() = runTest {
        authStateFlow.value = AuthState.CONNECTED
        coEvery { pendingTooLongDetector.checkAndRecover() } returns
            com.callvault.app.domain.usecase.PendingTooLongDetector.DetectionOutcome(
                pendingTooLongDetected = true,
                forcedExpeditedUpload = true,
                showedNotification = false,
                consecutiveStallCount = 1
            )
        val enqueuedPolicies = mutableListOf<ExistingWorkPolicy>()

        val worker = TestListenableWorkerBuilder<ReconciliationWorker>(context).build().apply {
            entryPointOverride = entryPoint
            uploadEnqueueOverride = { _, _, policy -> enqueuedPolicies.add(policy) }
        }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        coVerify(exactly = 1) { pendingTooLongDetector.checkAndRecover() }
        coVerify(exactly = 0) { uploadWatchdog.checkAndKickIfStalled() }
        assertThat(enqueuedPolicies).isEmpty()
    }

    @Test
    fun `doWork with KEY_BACKFILL_EXISTING runs backfillExistingRecordings and schedules UploadWorker KEEP`() = runTest {
        authStateFlow.value = AuthState.CONNECTED
        every { settingsRepository.settings } returns flowOf(
            AppSettings(
                googleAccountEmail = "user@example.com",
                backupEnabled = true,
                selectedFolderUri = "content://folder",
                backupExistingRecordings = true,
                existingBackfillPending = true
            )
        )
        coEvery { recordingScanner.backfillExistingRecordings(any()) } returns RecordingScanner.BackfillSummary(
            queuedCount = 12,
            completed = true
        )
        coEvery { uploadDao.getDuePendingUploadsCount(any()) } returns 0
        val enqueuedPolicies = mutableListOf<ExistingWorkPolicy>()

        val worker = TestListenableWorkerBuilder<ReconciliationWorker>(context)
            .setInputData(workDataOf(WorkScheduler.KEY_BACKFILL_EXISTING to true))
            .build().apply {
                entryPointOverride = entryPoint
                uploadEnqueueOverride = { _, _, policy -> enqueuedPolicies.add(policy) }
            }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        coVerify(exactly = 1) { recordingScanner.backfillExistingRecordings(any()) }
        coVerify(exactly = 0) { recordingScanner.scanNow() }
        assertThat(enqueuedPolicies).containsExactly(ExistingWorkPolicy.KEEP)
    }

    @Test
    fun `periodic doWork resumes backfill when existingBackfillPending is true and reschedules continuation if stopped`() = runTest {
        authStateFlow.value = AuthState.CONNECTED
        every { settingsRepository.settings } returns flowOf(
            AppSettings(
                googleAccountEmail = "user@example.com",
                backupEnabled = true,
                selectedFolderUri = "content://folder",
                backupExistingRecordings = true,
                existingBackfillPending = true
            )
        )
        var continuationScheduled = 0
        val enqueuedPolicies = mutableListOf<ExistingWorkPolicy>()

        lateinit var worker: ReconciliationWorker
        coEvery { recordingScanner.backfillExistingRecordings(any()) } coAnswers {
            @Suppress("RestrictedApi")
            worker.stop(0)
            RecordingScanner.BackfillSummary(queuedCount = 3, completed = false)
        }
        worker = TestListenableWorkerBuilder<ReconciliationWorker>(context).build().apply {
            entryPointOverride = entryPoint
            uploadEnqueueOverride = { _, _, policy -> enqueuedPolicies.add(policy) }
            backfillContinuationOverride = { continuationScheduled++ }
        }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(continuationScheduled).isEqualTo(1)
        assertThat(enqueuedPolicies).containsExactly(ExistingWorkPolicy.KEEP)
    }

    @Test
    fun `doWork skips backfill if backupExistingRecordings was toggled OFF before start`() = runTest {
        authStateFlow.value = AuthState.CONNECTED
        every { settingsRepository.settings } returns flowOf(
            AppSettings(
                googleAccountEmail = "user@example.com",
                backupEnabled = true,
                selectedFolderUri = "content://folder",
                backupExistingRecordings = false,
                existingBackfillPending = false
            )
        )

        val worker = TestListenableWorkerBuilder<ReconciliationWorker>(context)
            .setInputData(workDataOf(WorkScheduler.KEY_BACKFILL_EXISTING to true))
            .build().apply {
                entryPointOverride = entryPoint
                uploadEnqueueOverride = { _, _, _ -> }
            }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        coVerify(exactly = 0) { recordingScanner.backfillExistingRecordings(any()) }
    }

    @Test
    fun `doWork resets orphaned UPLOADING rows and awaits initialized auth before recovery`() = runTest {
        authStateFlow.value = AuthState.EXPIRED
        coEvery { authManager.awaitInitialized() } returns AuthState.EXPIRED
        coEvery { authManager.getSilentAccessToken(any()) } returns SilentTokenResult.Token("recovered_after_init")
        val enqueuedPolicies = mutableListOf<ExistingWorkPolicy>()

        val worker = TestListenableWorkerBuilder<ReconciliationWorker>(context).build().apply {
            entryPointOverride = entryPoint
            uploadEnqueueOverride = { _, _, policy -> enqueuedPolicies.add(policy) }
        }

        val result = worker.doWork()

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        coVerify(atLeast = 1) { authManager.awaitInitialized() }
        coVerify(exactly = 1) { uploadWatchdog.resetOrphanedUploadingIfIdle() }
        assertThat(authStateFlow.value).isEqualTo(AuthState.CONNECTED)
        assertThat(enqueuedPolicies).containsExactly(ExistingWorkPolicy.APPEND_OR_REPLACE)
    }
}
