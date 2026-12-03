package com.callvault.app.util

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.callvault.app.MainActivity
import com.callvault.app.R
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class NotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository
) {

    private val authRequiredNotified = AtomicBoolean(false)

    @Volatile
    private var cachedSettings: AppSettings? = null
    private val settingsObserverScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    companion object {
        const val CHANNEL_BACKUP_STATUS = "callvault_backup_status"
        const val CHANNEL_NEEDS_ATTENTION = "callvault_needs_attention"

        const val NOTIFICATION_ID_FOREGROUND_UPLOAD = 1000
        const val NOTIFICATION_ID_NEW_RECORDING = 1001
        const val NOTIFICATION_ID_ATTENTION = 1002
        const val NOTIFICATION_ID_AUTH_REQUIRED = NOTIFICATION_ID_ATTENTION
        const val NOTIFICATION_ID_UPLOAD_COMPLETED = 1003
        const val NOTIFICATION_ID_UPLOAD_FAILED = 1004
        const val NOTIFICATION_ID_UPLOAD_STARTED = 1005
        const val NOTIFICATION_ID_FOREGROUND_SCAN = 1006
        const val NOTIFICATION_ID_PENDING_TOO_LONG = 1007
        const val NOTIFICATION_ID_FOLDER_PERMISSION = 1008
        const val NOTIFICATION_ID_DRIVE_STORAGE_FULL = 1009

        const val EXTRA_NAVIGATE_TO = "extra_navigate_to"
        const val DEST_DASHBOARD = "dashboard"
        const val DEST_HISTORY = "history"
        const val DEST_HISTORY_FAILED = "history_failed"
        const val DEST_CONNECT_DRIVE = "connect_drive"
        const val DEST_FOLDER_SELECT = "folder_select"
        const val DEST_PIPELINE_DIAGNOSTICS = "pipeline_diagnostics"
    }

    init {
        createNotificationChannels()
        settingsObserverScope.launch {
            runCatching {
                settingsRepository.settings.collect { settings ->
                    cachedSettings = settings
                }
            }
        }
    }

    open fun createNotificationChannels() {
        val appName = context.getString(R.string.app_name)
        val statusChannel = NotificationChannel(
            CHANNEL_BACKUP_STATUS,
            context.getString(R.string.notif_channel_backup_status_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notif_channel_backup_status_desc, appName)
            setShowBadge(false)
        }

        val attentionChannel = NotificationChannel(
            CHANNEL_NEEDS_ATTENTION,
            context.getString(R.string.notif_channel_needs_attention_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.notif_channel_needs_attention_desc, appName)
            setShowBadge(true)
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.createNotificationChannel(statusChannel)
        manager?.createNotificationChannel(attentionChannel)
    }

    private fun areNotificationsPermitted(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return try {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: Throwable) {
            true
        }
    }

    private fun currentSettings(): AppSettings {
        val flow = settingsRepository.settings
        if (flow is StateFlow<AppSettings>) {
            return flow.value
        }
        return cachedSettings ?: AppSettings()
    }

    private fun isNotificationTypeEnabled(typePredicate: (AppSettings) -> Boolean): Boolean {
        if (!areNotificationsPermitted()) return false
        val settings = currentSettings()
        return settings.notificationsEnabled && typePredicate(settings)
    }

    private fun safeGetString(resId: Int, fallback: String, vararg args: Any): String {
        return try {
            if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun safeGetPlural(resId: Int, quantity: Int, fallback: String, vararg args: Any): String {
        return try {
            context.resources.getQuantityString(resId, quantity, *args)
        } catch (_: Exception) {
            fallback
        }
    }

    open fun createUploadForegroundNotification(
        progressPercent: Int = -1,
        title: String? = null,
        message: String? = null
    ): Notification = buildUploadForegroundNotification(
        progressPercent = progressPercent,
        title = title,
        message = message,
        requestCode = NOTIFICATION_ID_FOREGROUND_UPLOAD
    )

    private fun buildUploadForegroundNotification(
        progressPercent: Int,
        title: String?,
        message: String?,
        requestCode: Int
    ): Notification {
        val appName = safeGetString(R.string.app_name, "Call Vault")
        val resolvedTitle = title ?: safeGetString(
            R.string.upload_foreground_notification_title,
            "$appName Backup",
            appName
        )
        val resolvedMessage = message ?: safeGetString(
            R.string.upload_foreground_notification_msg,
            "Backing up recording to Google Drive…"
        )
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_NAVIGATE_TO, DEST_HISTORY)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_BACKUP_STATUS)
            .setSmallIcon(R.drawable.ic_stat_callvault)
            .setContentTitle(resolvedTitle)
            .setContentText(resolvedMessage)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setContentIntent(pendingIntent)

        if (progressPercent in 0..100) {
            builder.setProgress(100, progressPercent, false)
        } else {
            builder.setProgress(0, 0, true)
        }

        return builder.build()
    }

    open fun showNewRecordingDetected(count: Int) {
        if (!isNotificationTypeEnabled { it.notifyDetected }) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_NAVIGATE_TO, DEST_HISTORY)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_NEW_RECORDING,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val safeCount = count.coerceAtLeast(1)
        val fallback = if (safeCount == 1) "1 new recording ready to back up" else "$safeCount new recordings ready to back up"
        val text = safeGetPlural(R.plurals.notif_new_recording_ready, safeCount, fallback, safeCount)

        val notification = NotificationCompat.Builder(context, CHANNEL_BACKUP_STATUS)
            .setSmallIcon(R.drawable.ic_stat_callvault)
            .setContentTitle(safeGetString(R.string.app_name, "Call Vault"))
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        safeNotify(NOTIFICATION_ID_NEW_RECORDING, notification)
    }

    open fun showUploadStarted() {
        if (!isNotificationTypeEnabled { it.notifyStarted }) return

        val notification = buildUploadForegroundNotification(
            progressPercent = -1,
            title = safeGetString(R.string.app_name, "Call Vault"),
            message = safeGetString(R.string.upload_quiet_backing_up_msg, "Backing up…"),
            requestCode = NOTIFICATION_ID_UPLOAD_STARTED
        )
        safeNotify(NOTIFICATION_ID_UPLOAD_STARTED, notification)
    }

    open fun cancelUploadStarted() {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_UPLOAD_STARTED)
        } catch (_: Exception) {
            // Permission revoked or NotificationManager unavailable in unit-test dummy contexts
        }
    }

    open fun cancelUploadForeground() {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_FOREGROUND_UPLOAD)
        } catch (_: Exception) {
            // Permission revoked or NotificationManager unavailable in unit-test dummy contexts
        }
    }

    open fun showUploadCompleted(count: Int) {
        if (!isNotificationTypeEnabled { it.notifyCompleted }) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_NAVIGATE_TO, DEST_HISTORY)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_UPLOAD_COMPLETED,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val safeCount = count.coerceAtLeast(1)
        val fallback = if (safeCount == 1) "1 recording backed up" else "$safeCount recordings backed up"
        val text = safeGetPlural(R.plurals.notif_upload_completed, safeCount, fallback, safeCount)

        val notification = NotificationCompat.Builder(context, CHANNEL_BACKUP_STATUS)
            .setSmallIcon(R.drawable.ic_stat_callvault)
            .setContentTitle(safeGetString(R.string.notif_upload_completed_title, "Backup Completed"))
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        safeNotify(NOTIFICATION_ID_UPLOAD_COMPLETED, notification)
    }

    open fun showUploadFailed(
        message: String = safeGetString(
            R.string.notif_upload_failed_default_msg,
            "Unable to back up recording to Google Drive"
        )
    ) {
        if (!isNotificationTypeEnabled { it.notifyFailed }) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_NAVIGATE_TO, DEST_HISTORY_FAILED)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_UPLOAD_FAILED,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_NEEDS_ATTENTION)
            .setSmallIcon(R.drawable.ic_stat_callvault)
            .setContentTitle(safeGetString(R.string.notif_upload_failed_title, "Backup Failed"))
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        safeNotify(NOTIFICATION_ID_UPLOAD_FAILED, notification)
    }

    open fun showAuthRequired() {
        if (!isNotificationTypeEnabled { true }) return
        if (!authRequiredNotified.compareAndSet(false, true)) return
        showAttentionNotification(
            notificationId = NOTIFICATION_ID_AUTH_REQUIRED,
            title = safeGetString(R.string.notif_auth_required_title, "Authentication Required"),
            message = safeGetString(
                R.string.notif_auth_required_msg,
                "Google Drive authorization expired. Tap to reconnect."
            ),
            destination = DEST_CONNECT_DRIVE
        )
    }

    open fun cancelAuthRequired() {
        authRequiredNotified.set(false)
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_AUTH_REQUIRED)
        } catch (_: Exception) {
            // Permission revoked or NotificationManager unavailable in unit-test dummy contexts
        }
    }

    open fun showFolderPermissionRequired() {
        showAttentionNotification(
            notificationId = NOTIFICATION_ID_FOLDER_PERMISSION,
            title = safeGetString(R.string.notif_folder_permission_title, "Folder Access Needed"),
            message = safeGetString(
                R.string.notif_folder_permission_msg,
                "Recording folder permission was revoked. Tap to grant access."
            ),
            destination = DEST_FOLDER_SELECT
        )
    }

    open fun showDriveStorageFull() {
        showAttentionNotification(
            notificationId = NOTIFICATION_ID_DRIVE_STORAGE_FULL,
            title = safeGetString(R.string.notif_drive_storage_full_title, "Google Drive Storage Full"),
            message = safeGetString(
                R.string.notif_drive_storage_full_msg,
                "Your Google Drive has no available storage space. Free up space to continue."
            ),
            destination = DEST_DASHBOARD
        )
    }

    open fun showAttentionNeeded(title: String, message: String) {
        showAttentionNotification(NOTIFICATION_ID_ATTENTION, title, message, DEST_DASHBOARD)
    }

    open fun showPendingTooLong() {
        if (!isNotificationTypeEnabled { true }) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_NAVIGATE_TO, DEST_PIPELINE_DIAGNOSTICS)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_PENDING_TOO_LONG,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_NEEDS_ATTENTION)
            .setSmallIcon(R.drawable.ic_stat_callvault)
            .setContentTitle(safeGetString(R.string.app_name, "Call Vault"))
            .setContentText(
                safeGetString(
                    R.string.notif_pending_too_long_msg,
                    "Some recordings are waiting to upload. Tap to see why."
                )
            )
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .build()

        safeNotify(NOTIFICATION_ID_PENDING_TOO_LONG, notification)
    }

    open fun cancelPendingTooLong() {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_PENDING_TOO_LONG)
        } catch (_: Exception) {
            // Permission revoked or NotificationManager unavailable in unit-test dummy contexts
        }
    }

    private fun showAttentionNotification(
        notificationId: Int,
        title: String,
        message: String,
        destination: String
    ) {
        if (!isNotificationTypeEnabled { true }) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_NAVIGATE_TO, destination)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_NEEDS_ATTENTION)
            .setSmallIcon(R.drawable.ic_stat_callvault)
            .setContentTitle(title)
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        safeNotify(notificationId, notification)
    }

    private fun safeNotify(id: Int, notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            // Permission may have been revoked concurrently
        }
    }
}
