package com.callvault.app.domain.scanner

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.callvault.app.domain.diagnostics.NoOpPipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.ContentTriggerTracker
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-process [ContentObserver] registered strictly on [MediaStore.Audio.Media.EXTERNAL_CONTENT_URI]
 * while the Application process is alive (foreground or recently active cached state).
 *
 * Debounces rapid MediaStore insertion/update bursts by 1 second and invokes [RecordingScanner.scanNow]
 * directly in-process for near-instant detection without WorkManager IPC/scheduling overhead.
 *
 * PROCESS LIFECYCLE & ANDROID LIMITS:
 * - Never keeps the process alive (no ForegroundService, no sticky Service, no WakeLock).
 * - When backup is disabled or [stopAll] / [unregister] is called, the observer and pending
 *   debounce jobs are released cleanly.
 * - Android 11+ cached-app freezer (`CachedAppOptimizer`) may suspend delivery while cached,
 *   and Deep Doze / OEM battery savers / LMK may kill the backgrounded process; once killed,
 *   detection seamlessly falls back to [com.callvault.app.worker.ContentUriTriggerWorker] and
 *   15-minute [com.callvault.app.worker.ReconciliationWorker].
 */
@Singleton
class MediaStoreAudioObserver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val recordingScanner: RecordingScanner,
    private val settingsRepository: SettingsRepository,
    private val pipelineEventLogger: PipelineEventLogger
) {

    constructor(
        context: Context,
        recordingScanner: RecordingScanner,
        settingsRepository: SettingsRepository
    ) : this(context, recordingScanner, settingsRepository, NoOpPipelineEventLogger)

    companion object {
        private const val TAG = "MediaStoreAudioObserver"
        const val DEBOUNCE_DELAY_MS = 1_000L
    }

    private val lock = Any()

    @VisibleForTesting
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    @VisibleForTesting
    internal var delayProvider: suspend (Long) -> Unit = { ms -> delay(ms) }

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var permissionChecker: () -> Boolean = {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        try {
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
    }

    @VisibleForTesting
    internal var contentResolverRegistrar: ((ContentObserver) -> Unit)? = null

    @VisibleForTesting
    internal var contentResolverUnregistrar: ((ContentObserver) -> Unit)? = null

    @VisibleForTesting
    internal var createObserverOverride: (() -> ContentObserver)? = null

    private var scope: CoroutineScope? = null
    private var settingsJob: Job? = null
    private var debounceJob: Job? = null
    private var registeredObserver: ContentObserver? = null

    val isRegistered: Boolean
        get() = synchronized(lock) { registeredObserver != null }

    /**
     * Observes backup enablement + folder selection while the process stays alive and
     * automatically registers/unregisters the [ContentObserver] off the main thread.
     */
    fun startObservingSettings() {
        val activeScope = synchronized(lock) {
            if (settingsJob?.isActive == true) return
            val newScope = scope ?: CoroutineScope(SupervisorJob() + ioDispatcher).also { scope = it }
            newScope
        }

        settingsJob = activeScope.launch {
            settingsRepository.settings
                .map { it.backupEnabled && !it.selectedFolderUri.isNullOrBlank() }
                .distinctUntilChanged()
                .collect { shouldWatch ->
                    if (shouldWatch) {
                        registerIfPermitted()
                    } else {
                        unregister()
                    }
                }
        }
    }

    /**
     * Re-evaluates registration on app foreground (for example after permission was just granted).
     */
    fun syncRegistrationState() {
        val activeScope = synchronized(lock) {
            scope ?: CoroutineScope(SupervisorJob() + ioDispatcher).also { scope = it }
        }
        activeScope.launch {
            val settings = settingsRepository.settings.first()
            if (settings.backupEnabled && !settings.selectedFolderUri.isNullOrBlank()) {
                registerIfPermitted()
            } else {
                unregister()
            }
        }
    }

    fun registerIfPermitted(): Boolean {
        if (!permissionChecker()) {
            return false
        }
        synchronized(lock) {
            if (registeredObserver != null) return true

            val observer = createObserverOverride?.invoke() ?: run {
                val mainLooper = try {
                    Looper.getMainLooper()
                } catch (_: Throwable) {
                    null
                }
                object : ContentObserver(mainLooper?.let { Handler(it) }) {
                    override fun onChange(selfChange: Boolean) {
                        super.onChange(selfChange)
                        onMediaStoreChanged()
                    }
                }
            }

            return try {
                contentResolverRegistrar?.invoke(observer)
                    ?: context.contentResolver.registerContentObserver(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        true,
                        observer
                    )
                registeredObserver = observer
                RedactingLogger.i(TAG, "Registered live MediaStore.Audio ContentObserver")
                true
            } catch (e: Exception) {
                RedactingLogger.w(TAG, "Could not register MediaStore.Audio ContentObserver", e)
                false
            }
        }
    }

    fun unregister() {
        val toUnregister = synchronized(lock) {
            debounceJob?.cancel()
            debounceJob = null
            registeredObserver?.also { registeredObserver = null }
        } ?: return

        try {
            contentResolverUnregistrar?.invoke(toUnregister)
                ?: context.contentResolver.unregisterContentObserver(toUnregister)
            RedactingLogger.i(TAG, "Unregistered live MediaStore.Audio ContentObserver")
        } catch (e: Exception) {
            RedactingLogger.w(TAG, "Could not unregister MediaStore.Audio ContentObserver", e)
        }
    }

    fun stopAll() {
        synchronized(lock) {
            settingsJob?.cancel()
            settingsJob = null
        }
        unregister()
        synchronized(lock) {
            scope?.cancel()
            scope = null
        }
    }

    /**
     * Debounces rapid bursts of MediaStore.Audio change notifications by [DEBOUNCE_DELAY_MS]
     * before triggering an immediate scan (which handles both MediaStore and configured SAF folders).
     */
    fun onMediaStoreChanged() {
        synchronized(lock) {
            val activeScope = scope ?: CoroutineScope(SupervisorJob() + ioDispatcher).also { scope = it }
            debounceJob?.cancel()
            debounceJob = activeScope.launch {
                delayProvider(DEBOUNCE_DELAY_MS)
                val settings = settingsRepository.settings.first()
                if (!settings.backupEnabled || settings.selectedFolderUri.isNullOrBlank()) {
                    return@launch
                }
                ContentTriggerTracker.recordTriggerFired(
                    settingsRepository = settingsRepository,
                    source = "AppContentObserver",
                    timestampMillis = currentTimeMillisProvider()
                )
                runCatching {
                    pipelineEventLogger.log(
                        stage = PipelineStage.TRIGGER,
                        result = PipelineResult.OK,
                        reasonCode = PipelineReasonCode.TRIGGER_FIRED,
                        details = "source=AppContentObserver"
                    )
                }
                try {
                    recordingScanner.scanNow()
                } catch (e: Exception) {
                    RedactingLogger.e(TAG, "Error scanning from live MediaStore.Audio observer", e)
                }
            }
        }
    }
}
