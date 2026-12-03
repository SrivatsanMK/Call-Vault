package com.callvault.app.domain.source

import android.content.Context
import android.content.ContextWrapper
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

class FolderAccessManagerTest {

    private lateinit var dummyContext: Context
    private lateinit var fakeSettingsRepo: FakeSettingsRepo
    private lateinit var fakeMediaStoreSource: FakeMediaStoreSource
    private lateinit var fakeSafSource: FakeSafSource
    private lateinit var testNotificationHelper: TestNotificationHelper
    private lateinit var folderAccessManager: FolderAccessManager

    @Before
    fun setUp() {
        dummyContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
        }
        val deviceProfileManager = DeviceProfileManager(dummyContext)
        fakeMediaStoreSource = FakeMediaStoreSource(dummyContext, deviceProfileManager)
        fakeSafSource = FakeSafSource(dummyContext)
        fakeSettingsRepo = FakeSettingsRepo()
        testNotificationHelper = TestNotificationHelper(dummyContext, fakeSettingsRepo)

        folderAccessManager = FolderAccessManager(
            fakeMediaStoreSource,
            fakeSafSource,
            fakeSettingsRepo,
            testNotificationHelper
        )
    }

    @Test
    fun `when user chooses SAF folder and MediaStore returns 0 files, SAF is activated automatically as fallback`() = runTest {
        fakeSettingsRepo.updateSettings {
            it.copy(
                selectedFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall",
                selectedFolderDisplayName = "Call"
            )
        }
        fakeMediaStoreSource.accessStateToReturn = AccessState.OK
        fakeMediaStoreSource.filesToReturn = emptyList() // 0 files in MediaStore!

        val activeSource = folderAccessManager.getActiveSource()

        assertThat(activeSource).isSameInstanceAs(fakeSafSource)
        assertThat(folderAccessManager.isSafActiveFallback.value).isTrue()
    }

    @Test
    fun `when user chooses SAF folder and MediaStore has files, MediaStore is active and isSafActiveFallback is false`() = runTest {
        fakeSettingsRepo.updateSettings {
            it.copy(
                selectedFolderUri = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall",
                selectedFolderDisplayName = "Call"
            )
        }
        fakeMediaStoreSource.accessStateToReturn = AccessState.OK
        fakeMediaStoreSource.filesToReturn = listOf(
            DiscoveredRecording(
                sourceKey = "ms_1",
                originalFilename = "call.m4a",
                contentUri = "content://audio/1",
                fileSize = 1000L,
                fileFormat = "m4a",
                detectedTimestamp = 1000L,
                sourceType = SourceType.MEDIASTORE
            )
        )

        val activeSource = folderAccessManager.getActiveSource()

        assertThat(activeSource).isSameInstanceAs(fakeMediaStoreSource)
        assertThat(folderAccessManager.isSafActiveFallback.value).isFalse()
    }

    @Test
    fun `when user chooses MediaStore folder directly, MediaStore is active`() = runTest {
        fakeSettingsRepo.updateSettings {
            it.copy(
                selectedFolderUri = "Recordings/Call",
                selectedFolderDisplayName = "Call"
            )
        }

        val activeSource = folderAccessManager.getActiveSource()

        assertThat(activeSource).isSameInstanceAs(fakeMediaStoreSource)
        assertThat(folderAccessManager.isSafActiveFallback.value).isFalse()
    }

    @Test
    fun `updateAccessState notifies once per episode when backupEnabled is true and resets on OK`() {
        testNotificationHelper.folderPermissionNotifCount = 0
        folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = true)

        // Notification triggered on first failure
        folderAccessManager.updateAccessState(AccessState.PERMISSION_REVOKED, backupEnabled = true)
        assertThat(testNotificationHelper.folderPermissionNotifCount).isEqualTo(1)
        assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.PERMISSION_REVOKED)

        // Same episode -> no second notification
        folderAccessManager.updateAccessState(AccessState.PERMISSION_REVOKED, backupEnabled = true)
        assertThat(testNotificationHelper.folderPermissionNotifCount).isEqualTo(1)

        // Restored to OK -> episode resets
        folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = true)
        assertThat(testNotificationHelper.folderPermissionNotifCount).isEqualTo(1)
        assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.OK)

        // New episode of FOLDER_MISSING -> notification fires again
        folderAccessManager.updateAccessState(AccessState.FOLDER_MISSING, backupEnabled = true)
        assertThat(testNotificationHelper.folderPermissionNotifCount).isEqualTo(2)
        assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.FOLDER_MISSING)
    }

    @Test
    fun `updateAccessState does not notify when backupEnabled is false`() {
        testNotificationHelper.folderPermissionNotifCount = 0
        folderAccessManager.updateAccessState(AccessState.OK, backupEnabled = true)

        folderAccessManager.updateAccessState(AccessState.PERMISSION_REVOKED, backupEnabled = false)
        assertThat(testNotificationHelper.folderPermissionNotifCount).isEqualTo(0)
        assertThat(folderAccessManager.accessState.value).isEqualTo(AccessState.PERMISSION_REVOKED)
    }

    private class FakeMediaStoreSource(context: Context, profileManager: DeviceProfileManager) :
        MediaStoreRecordingSource(context, profileManager) {
        var accessStateToReturn: AccessState = AccessState.OK
        var filesToReturn: List<DiscoveredRecording> = emptyList()

        override fun isAccessible(): AccessState = accessStateToReturn
        override fun isAccessible(config: FolderConfig): AccessState = accessStateToReturn
        override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = filesToReturn
        override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = filesToReturn.take(limit)
    }

    private class FakeSafSource(context: Context) : SafRecordingSource(context) {
        var accessStateToReturn: AccessState = AccessState.OK
        var filesToReturn: List<DiscoveredRecording> = emptyList()

        override fun isAccessible(): AccessState = accessStateToReturn
        override fun isAccessible(config: FolderConfig): AccessState = accessStateToReturn
        override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = filesToReturn
        override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = filesToReturn.take(limit)
    }

    private class TestNotificationHelper(context: Context, settingsRepo: SettingsRepository) :
        NotificationHelper(context, settingsRepo) {
        var folderPermissionNotifCount = 0

        override fun createNotificationChannels() {}
        override fun showFolderPermissionRequired() {
            folderPermissionNotifCount++
        }
    }

    private class FakeSettingsRepo : SettingsRepository {
        private val _flow = MutableStateFlow(
            AppSettings(
                googleAccountEmail = "user@example.com",
                backupEnabled = false,
                selectedFolderUri = "Recordings/Call",
                selectedFolderDisplayName = "Call",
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
            updateSettings { it.copy(lastScanTimestamp = timestamp) }
        }
        override suspend fun setGoogleWebClientId(id: String?) {
            updateSettings { it.copy(googleWebClientId = id) }
        }
    }
}
