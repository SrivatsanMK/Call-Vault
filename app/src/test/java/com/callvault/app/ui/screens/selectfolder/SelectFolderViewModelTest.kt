package com.callvault.app.ui.screens.selectfolder

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.CandidateFolder
import com.callvault.app.domain.source.DiscoveredRecording
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.util.NotificationHelper
import com.callvault.app.worker.WorkScheduler
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SelectFolderViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var settingsRepo: FakeSettingsRepo
    private lateinit var fakeMediaStoreSource: FakeMediaStoreSource
    private lateinit var fakeSafSource: FakeSafSource
    private lateinit var folderAccessManager: FolderAccessManager
    private lateinit var deviceProfileManager: DeviceProfileManager
    private lateinit var viewModel: SelectFolderViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        context = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
        }
        WorkScheduler.onReconciliationScheduledForTest = { _, _, _, _, _ -> }
        WorkScheduler.onReconciliationCancelledForTest = {}

        deviceProfileManager = DeviceProfileManager(context)
        fakeMediaStoreSource = FakeMediaStoreSource(context, deviceProfileManager)
        fakeSafSource = FakeSafSource(context)
        settingsRepo = FakeSettingsRepo()
        val notifHelper = object : NotificationHelper(context, settingsRepo) {
            override fun createNotificationChannels() {}
            override fun showFolderPermissionRequired() {}
        }
        folderAccessManager = FolderAccessManager(fakeMediaStoreSource, fakeSafSource, settingsRepo, notifHelper)
        viewModel = SelectFolderViewModel(context, folderAccessManager, settingsRepo, deviceProfileManager)
    }

    @After
    fun tearDown() {
        WorkScheduler.onReconciliationScheduledForTest = null
        WorkScheduler.onReconciliationCancelledForTest = null
        Dispatchers.resetMain()
    }

    @Test
    fun `startAutoDetect automatically selects single verified MediaStore folder`() = runTest {
        val detected = CandidateFolder(
            displayName = "Call",
            relativePath = "Recordings/Call",
            fileCount = 8,
            latestFileTimestamp = 1_700_000_000_000L,
            isRecommended = true
        )
        fakeMediaStoreSource.candidatesToReturn = listOf(detected)

        val collectJob = launch(testDispatcher) { viewModel.uiState.collect {} }
        viewModel.startAutoDetect()

        val state = awaitUiState { it.hasAttemptedAutoDetect && it.selectedUri == "Recordings/Call" }
        assertThat(state.candidateFolders).containsExactly(detected)
        assertThat(state.selectedUri).isEqualTo("Recordings/Call")
        assertThat(state.selectedDisplayName).isEqualTo("Call")
        assertThat(state.hasAttemptedAutoDetect).isTrue()
        assertThat(state.isAutoDetecting).isFalse()
        assertThat(settingsRepo.settings.first().selectedFolderUri).isEqualTo("Recordings/Call")
        collectJob.cancel()
    }

    @Test
    fun `startAutoDetect returns empty and preserves existing selection when no recordings exist`() = runTest {
        settingsRepo.setSelectedFolderUri("Recordings/Existing", "Existing")
        fakeMediaStoreSource.candidatesToReturn = emptyList()

        val collectJob = launch(testDispatcher) { viewModel.uiState.collect {} }
        viewModel.startAutoDetect()

        val state = awaitUiState { it.hasAttemptedAutoDetect && it.selectedUri == "Recordings/Existing" }
        assertThat(state.candidateFolders).isEmpty()
        assertThat(state.hasAttemptedAutoDetect).isTrue()
        assertThat(state.selectedUri).isEqualTo("Recordings/Existing")
        collectJob.cancel()
    }

    @Test
    fun `startAutoDetect selects persisted SAF candidate when MediaStore has zero candidates`() = runTest {
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3AMIUI%2Fsound_recorder%2Fcall_rec"
        val safCandidate = CandidateFolder(
            displayName = "call_rec",
            relativePath = "MIUI/sound_recorder/call_rec",
            fileCount = 4,
            latestFileTimestamp = 1_700_000_100_000L,
            isRecommended = true,
            safTreeUri = safUri
        )
        fakeMediaStoreSource.candidatesToReturn = emptyList()
        fakeSafSource.persistedCandidateToReturn = safCandidate

        val collectJob = launch(testDispatcher) { viewModel.uiState.collect {} }
        viewModel.startAutoDetect()

        val state = awaitUiState { it.hasAttemptedAutoDetect && it.selectedUri == safUri }
        assertThat(state.candidateFolders).containsExactly(safCandidate)
        assertThat(state.selectedUri).isEqualTo(safUri)
        assertThat(state.selectedDisplayName).isEqualTo("call_rec")
        collectJob.cancel()
    }

    @Test
    fun `onSafUriPicked uses fallback name for blank URI segment and refreshAccess clears rationale when granted`() = runTest {
        val collectJob = launch(testDispatcher) { viewModel.uiState.collect {} }

        viewModel.onSafUriPicked(
            android.net.Uri.parse("content://com.android.externalstorage.documents/tree/home%3A")
        )
        assertThat(awaitUiState { it.selectedDisplayName == "Custom Folder" }.selectedDisplayName)
            .isEqualTo("Custom Folder")

        viewModel.onPermissionDenied()
        assertThat(awaitUiState { it.permissionDeniedRationale }.permissionDeniedRationale).isTrue()

        viewModel.audioPermissionChecker = { true }
        viewModel.refreshAccess()
        assertThat(awaitUiState { !it.permissionDeniedRationale }.permissionDeniedRationale).isFalse()

        collectJob.cancel()
    }

    private suspend fun awaitUiState(predicate: (SelectFolderUiState) -> Boolean): SelectFolderUiState {
        val current = viewModel.uiState.value
        if (predicate(current)) return current
        return withContext(Dispatchers.Default) {
            withTimeoutOrNull(2_000L) {
                viewModel.uiState.first(predicate)
            }
        } ?: viewModel.uiState.value
    }

    private class FakeMediaStoreSource(
        context: Context,
        profileManager: DeviceProfileManager
    ) : MediaStoreRecordingSource(context, profileManager) {
        var candidatesToReturn: List<CandidateFolder> = emptyList()
        override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
        override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = emptyList()
        override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = emptyList()
        override suspend fun findCandidateFolders(): List<CandidateFolder> = candidatesToReturn
    }

    private class FakeSafSource(context: Context) : SafRecordingSource(context) {
        var persistedCandidateToReturn: CandidateFolder? = null
        override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
        override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = emptyList()
        override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = emptyList()
        override suspend fun findPersistedCallRecordingFolder(oemCandidates: List<String>): CandidateFolder? =
            persistedCandidateToReturn
    }

    private class FakeSettingsRepo : SettingsRepository {
        private val _flow = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = _flow.asStateFlow()

        private fun update(block: (AppSettings) -> AppSettings) {
            _flow.value = block(_flow.value)
        }

        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) { update { it.copy(backupEnabled = enabled) } }
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {
            update { it.copy(selectedFolderUri = uri, selectedFolderDisplayName = displayName) }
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
