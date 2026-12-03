package com.callvault.app.ui.screens.report

import android.app.Application
import android.content.Context
import androidx.paging.PagingData
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.DiscoveredRecording
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.domain.source.RecordingSource
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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
class CompatibilityReportViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `report uses settings lastScanTimestamp and reflects accessTestResult without mutating accessState`() = runBlocking {
        val scanTs = 1_700_000_000_000L
        val backupTs = 1_650_000_000_000L
        val settingsRepo = FakeSettingsRepository(
            AppSettings(
                selectedFolderUri = "Recordings/Call",
                lastScanTimestamp = scanTs
            )
        )
        val countersFlow = MutableStateFlow(
            DashboardCounters(
                totalRecordings = 4,
                uploadedCount = 3,
                pendingCount = 1,
                lastSuccessfulBackupTimestamp = backupTs
            )
        )
        val uploadRepo = FakeUploadRepository(countersFlow)
        val profileManager = DeviceProfileManager(context)
        val notifHelper = object : NotificationHelper(context, settingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
        }
        var sampleCount = 2
        val fakeSource = object : RecordingSource {
            override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = emptyList()
            override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
            override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> {
                return (1..sampleCount).map { idx ->
                    DiscoveredRecording(
                        sourceKey = "key-$idx",
                        originalFilename = "rec-$idx.m4a",
                        contentUri = "content://media/external/audio/media/$idx",
                        fileSize = 1024L,
                        fileFormat = "m4a",
                        detectedTimestamp = scanTs,
                        sourceType = SourceType.MEDIASTORE
                    )
                }
            }
        }
        val folderAccessManager = FolderAccessManager(
            mediaStoreSource = MediaStoreRecordingSource(context, profileManager),
            safSource = SafRecordingSource(context),
            settingsRepository = settingsRepo,
            notificationHelper = notifHelper
        ).apply {
            customActiveSource = fakeSource
            updateAccessState(AccessState.PERMISSION_REVOKED)
        }

        val viewModel = CompatibilityReportViewModel(
            context = context,
            settingsRepository = settingsRepo,
            folderAccessManager = folderAccessManager,
            uploadRepository = uploadRepo,
            deviceProfileManager = profileManager,
            backgroundActivityRepository = FakeBackgroundActivityRepository()
        )

        val collectJob = launch(testDispatcher) {
            viewModel.uiState.collect {}
        }

        try {
            val initialReport = awaitCondition(
                timeoutMs = 2_000L,
                valueProvider = { viewModel.uiState.value.reportData },
                predicate = { it != null && it.totalAudioFilesSeen == 2 }
            )
            assertThat(initialReport).isNotNull()
            assertThat(initialReport!!.lastScanTimestamp).isEqualTo(scanTs)
            assertThat(initialReport.folderReadable).isTrue()
            assertThat(initialReport.totalAudioFilesSeen).isEqualTo(2)
            assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.PERMISSION_REVOKED)

            sampleCount = 4
            viewModel.refreshReport()
            val refreshedReport = awaitCondition(
                timeoutMs = 2_000L,
                valueProvider = { viewModel.uiState.value.reportData },
                predicate = { it?.totalAudioFilesSeen == 4 }
            )
            assertThat(refreshedReport?.totalAudioFilesSeen).isEqualTo(4)
            assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.PERMISSION_REVOKED)

            settingsRepo.setLastScanTimestamp(0L)
            val clearedScanReport = awaitCondition(
                timeoutMs = 2_000L,
                valueProvider = { viewModel.uiState.value.reportData },
                predicate = { it?.lastScanTimestamp == null }
            )
            assertThat(clearedScanReport?.lastScanTimestamp).isNull()
        } finally {
            collectJob.cancel()
        }
    }

    private suspend fun <T> awaitCondition(
        timeoutMs: Long,
        valueProvider: () -> T,
        predicate: (T) -> Boolean
    ): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val value = valueProvider()
            if (predicate(value)) return value
            delay(20L)
        }
        return valueProvider()
    }

    private class FakeSettingsRepository(initial: AppSettings) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) {}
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
        override suspend fun setLastScanTimestamp(timestamp: Long) {
            _flow.value = _flow.value.copy(lastScanTimestamp = timestamp)
        }
        override suspend fun setGoogleWebClientId(id: String?) {}
    }

    private class FakeUploadRepository(
        countersFlow: MutableStateFlow<DashboardCounters>
    ) : UploadRepository {
        override val dashboardCounters: Flow<DashboardCounters> = countersFlow.asStateFlow()
        override val lastBackupTimestamp: Flow<Long?> = flowOf(null)
        override val skippedCount: Flow<Int> = flowOf(0)
        override suspend fun saveUpload(upload: UploadEntity) {}
        override suspend fun updateUpload(upload: UploadEntity) {}
        override fun getPagedHistory(
            filterStatus: UploadStatus?,
            startDate: Long?,
            endDate: Long?
        ): Flow<PagingData<HistoryItemModel>> = flowOf(PagingData.empty())
        override fun getPagedSkippedHistory(
            startDate: Long?,
            endDate: Long?
        ): Flow<PagingData<HistoryItemModel>> = flowOf(PagingData.empty())
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailedUploads(): Int = 0
        override suspend fun ignoreUpload(uploadId: String) {}
        override suspend fun ignoreRecording(recordingId: Long) {}
        override suspend fun unignoreUpload(uploadId: String) {}
        override suspend fun backUpSkippedRecording(recordingId: Long) {}
        override suspend fun seedFakeData() {}
        override suspend fun clearAll() {}
    }

    private class FakeBackgroundActivityRepository : BackgroundActivityRepository {
        override fun observeLast7Days(): Flow<BackgroundActivitySummary> = flowOf(BackgroundActivitySummary())
        override suspend fun recordWorkerRun(type: WorkerRunType) {}
    }
}
