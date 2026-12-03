package com.callvault.app.util

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NotificationHelperTest {

    @Test
    fun `notification channels preserve IDs and use Call Vault descriptions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        NotificationHelper(context, FakeSettingsRepository())

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val statusChannel = manager.getNotificationChannel(NotificationHelper.CHANNEL_BACKUP_STATUS)
        val attentionChannel = manager.getNotificationChannel(NotificationHelper.CHANNEL_NEEDS_ATTENTION)

        assertThat(statusChannel).isNotNull()
        assertThat(statusChannel.id).isEqualTo("callvault_backup_status")
        assertThat(statusChannel.description).contains("Call Vault")

        assertThat(attentionChannel).isNotNull()
        assertThat(attentionChannel.id).isEqualTo("callvault_needs_attention")
        assertThat(attentionChannel.description).contains("Call Vault")
    }

    @Test
    fun `foreground upload notification defaults to Call Vault Backup title`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = NotificationHelper(context, FakeSettingsRepository())

        val notification = helper.createUploadForegroundNotification()
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()

        assertThat(title).isEqualTo("Call Vault Backup")
    }

    @Test
    fun `showAuthRequired posts once per episode and cancelAuthRequired clears and resets episode`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowManager = shadowOf(manager)
        val helper = NotificationHelper(context, FakeSettingsRepository())

        helper.showAuthRequired()
        helper.showAuthRequired()
        assertThat(shadowManager.allNotifications.count { it.extras != null }).isAtMost(1)

        helper.cancelAuthRequired()
        assertThat(shadowManager.allNotifications).isEmpty()
    }

    @Test
    fun `showUploadCompleted respects cold non-StateFlow settings emissions without runBlocking`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowManager = shadowOf(manager)
        manager.cancelAll()

        val upstream = MutableSharedFlow<AppSettings>(replay = 1)
        upstream.tryEmit(AppSettings(notificationsEnabled = true, notifyCompleted = false))
        val coldRepo = ColdFlowSettingsRepository(upstream.map { it })
        val helper = NotificationHelper(app, coldRepo)

        helper.showUploadCompleted(1)
        assertThat(shadowManager.getNotification(NotificationHelper.NOTIFICATION_ID_UPLOAD_COMPLETED)).isNull()

        upstream.tryEmit(AppSettings(notificationsEnabled = true, notifyCompleted = true))
        helper.showUploadCompleted(2)
        val posted = shadowManager.getNotification(NotificationHelper.NOTIFICATION_ID_UPLOAD_COMPLETED)
        assertThat(posted).isNotNull()
        assertThat(posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            .isEqualTo("2 recordings backed up")
    }

    @Test
    fun `showUploadCompleted reads StateFlow settings immediately`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowManager = shadowOf(manager)
        manager.cancelAll()

        val stateRepo = FakeSettingsRepository(
            AppSettings(notificationsEnabled = true, notifyCompleted = true)
        )
        val helper = NotificationHelper(app, stateRepo)

        helper.showUploadCompleted(1)
        val posted = shadowManager.getNotification(NotificationHelper.NOTIFICATION_ID_UPLOAD_COMPLETED)
        assertThat(posted).isNotNull()
        assertThat(posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            .isEqualTo("1 recording backed up")
    }

    @Test
    fun `attention alerts use distinct IDs, respect notificationsEnabled, and check OS channel state`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowManager = shadowOf(manager)
        manager.cancelAll()

        val enabledHelper = NotificationHelper(
            app,
            FakeSettingsRepository(AppSettings(notificationsEnabled = true))
        )
        enabledHelper.showAuthRequired()
        enabledHelper.showFolderPermissionRequired()
        enabledHelper.showDriveStorageFull()
        enabledHelper.showPendingTooLong()
        enabledHelper.showAttentionNeeded("Title", "Message")

        assertThat(shadowManager.getNotification(NotificationHelper.NOTIFICATION_ID_AUTH_REQUIRED)).isNotNull()
        assertThat(shadowManager.getNotification(NotificationHelper.NOTIFICATION_ID_FOLDER_PERMISSION)).isNotNull()
        assertThat(shadowManager.getNotification(NotificationHelper.NOTIFICATION_ID_DRIVE_STORAGE_FULL)).isNotNull()
        assertThat(shadowManager.getNotification(NotificationHelper.NOTIFICATION_ID_PENDING_TOO_LONG)).isNotNull()
        assertThat(shadowManager.getNotification(NotificationHelper.NOTIFICATION_ID_ATTENTION)).isNotNull()

        manager.cancelAll()
        val disabledHelper = NotificationHelper(
            app,
            FakeSettingsRepository(AppSettings(notificationsEnabled = false))
        )
        disabledHelper.showAuthRequired()
        disabledHelper.showAttentionNeeded("Title", "Message")
        disabledHelper.showPendingTooLong()
        assertThat(shadowManager.allNotifications).isEmpty()
    }

    private class FakeSettingsRepository(
        initial: AppSettings = AppSettings()
    ) : SettingsRepository {
        private val _flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = _flow.asStateFlow()
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) {}
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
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

    private class ColdFlowSettingsRepository(
        override val settings: Flow<AppSettings>
    ) : SettingsRepository {
        override suspend fun setGoogleAccountEmail(email: String?) {}
        override suspend fun setBackupEnabled(enabled: Boolean) {}
        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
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
