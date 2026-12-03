package com.callvault.app

import android.app.Application
import android.content.Context
import android.os.StrictMode
import androidx.hilt.work.HiltWorkerFactory
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.scanner.MediaStoreAudioObserver
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.util.NotificationHelper
import com.callvault.app.util.ProcessStartTracker
import com.callvault.app.util.RedactingLogger
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class CallVaultApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var notificationHelper: NotificationHelper

    @Inject
    lateinit var uploadDao: UploadDao

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var googleAuthManager: GoogleAuthManager

    @Inject
    lateinit var driveRepository: DriveRepository

    @Inject
    lateinit var recordingScanner: RecordingScanner

    @Inject
    lateinit var mediaStoreAudioObserver: MediaStoreAudioObserver

    @Inject
    lateinit var retryScheduler: RetryScheduler

    @Inject
    lateinit var uploadProcessor: UploadProcessor

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val foregroundObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            mediaStoreAudioObserver.syncRegistrationState()
            appScope.launch {
                try {
                    val settings = settingsRepository.settings.first()
                    // SAF folders have no OS change notifications; always rescan on foreground.
                    // Also catches MediaStore files saved while frozen or after a missed trigger.
                    if (settings.backupEnabled && !settings.selectedFolderUri.isNullOrBlank()) {
                        recordingScanner.scanNow()
                        if (uploadProcessor.activeUploadIdsSnapshot().isEmpty()) {
                            WorkScheduler.resetStuckUploads(uploadDao, maxAgeMinutes = 3L)
                        }
                        val dueCount = recordingScanner.ensureReadyUploadsBackfilledAndCountDue()
                        if (dueCount > 0 && googleAuthManager.awaitInitialized() == AuthState.CONNECTED) {
                            WorkScheduler.scheduleUploadWork(
                                this@CallVaultApp,
                                settingsRepository,
                                isExpedited = true
                            )
                        }
                    }
                } catch (e: Exception) {
                    RedactingLogger.w("CallVaultApp", "Foreground scan skipped due to error", e)
                }
            }
        }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        ProcessStartTracker.recordProcessStart()
        super.onCreate()

        // 0. StrictMode in Debug: catch main-thread disk I/O, network, and resource/cursor leaks
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedSqlLiteObjects()
                    .detectLeakedClosableObjects()
                    .detectActivityLeaks()
                    .penaltyLog()
                    .build()
            )
            RedactingLogger.i("CallVaultApp", "StrictMode enabled in debug: monitoring main-thread I/O and resource leaks")
        }

        RedactingLogger.i("CallVaultApp", "Application initialized with strict privacy & security rules")

        // 1. Create system notification channels
        notificationHelper.createNotificationChannels()

        // 2. Process-death safety, retry wakeup scheduling, startup worker preservation check,
        //    WorkManager pipeline scheduling & legacy Drive folder rename migration on startup
        appScope.launch {
            val startupSettings = runCatching { settingsRepository.settings.first() }.getOrNull()
            if (startupSettings != null) {
                val preserved = WorkScheduler.arePipelineWorkersPreserved(this@CallVaultApp, startupSettings)
                ProcessStartTracker.recordStartupWorkPreserved(preserved)
            }
            // No uploads can be running in-memory on process creation: reset any crashed/killed UPLOADING rows
            // immediately before scheduling workers so they rejoin the queue without waiting 15 minutes.
            WorkScheduler.resetStuckUploads(uploadDao, maxAgeMinutes = 0L)
            val currentAuthState = googleAuthManager.awaitInitialized()
            WorkScheduler.scheduleAllWork(this@CallVaultApp, settingsRepository)

            retryScheduler.scheduleNextWakeup(
                allowWaitingWakeup = currentAuthState != AuthState.EXPIRED
            )
            migrateLegacyDriveFolderOnStartup(
                context = this@CallVaultApp,
                settingsRepository = settingsRepository,
                googleAuthManager = googleAuthManager,
                driveRepository = driveRepository
            )
        }

        // 3. Register live debounced MediaStore.Audio observer (never keeps process alive)
        mediaStoreAudioObserver.startObservingSettings()
        ProcessLifecycleOwner.get().lifecycle.addObserver(foregroundObserver)

        // Keep periodic reconciliation aligned with backup/Drive/folder/source-type changes
        appScope.launch {
            settingsRepository.settings
                .map { s ->
                    Triple(s.backupEnabled, s.isDriveConnected, s.selectedFolderUri)
                }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    WorkScheduler.scheduleReconciliationWorker(this@CallVaultApp, settingsRepository)
                }
        }
    }

    override fun onTerminate() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(foregroundObserver)
        mediaStoreAudioObserver.stopAll()
        appScope.cancel()
        super.onTerminate()
    }
}

internal suspend fun migrateLegacyDriveFolderOnStartup(
    context: Context,
    settingsRepository: SettingsRepository,
    googleAuthManager: GoogleAuthManager,
    driveRepository: DriveRepository
) {
    try {
        val settings = settingsRepository.settings.first()
        if (!settings.isDriveConnected) return

        val tokenResult = googleAuthManager.getSilentAccessToken(context)
        val token = when (tokenResult) {
            is SilentTokenResult.Token -> tokenResult.token
            else -> return
        }

        var result = driveRepository.ensureBackupFolder(token)
        if (result.isFailure && result.exceptionOrNull() is DriveError.AuthExpired) {
            googleAuthManager.invalidateCachedToken()
            val refreshed = googleAuthManager.getSilentAccessToken(context)
            if (refreshed is SilentTokenResult.Token) {
                result = driveRepository.ensureBackupFolder(refreshed.token)
            }
        }
        if (result.isFailure) {
            RedactingLogger.w("CallVaultApp", "Startup Drive folder check did not complete")
        }
    } catch (e: Exception) {
        RedactingLogger.w("CallVaultApp", "Startup Drive folder migration failed", e)
    }
}
