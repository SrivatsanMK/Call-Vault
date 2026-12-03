package com.callvault.app.ui.screens.dashboard

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.callvault.app.R
import com.callvault.app.data.repository.PipelineDiagnosticsRepository
import com.callvault.app.data.repository.PipelineDiagnosticsSnapshot
import com.callvault.app.domain.auth.AuthErrorReason
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.diagnostics.BackgroundPowerAssessment
import com.callvault.app.domain.diagnostics.BackgroundPowerStatus
import com.callvault.app.domain.diagnostics.PipelineNetworkState
import com.callvault.app.domain.usecase.EnableBackupUseCase
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.ActiveUploadProgress
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.profile.DeviceProfile
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.profile.DeviceQuirk
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.util.RedactingLogger
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject

enum class VaultAttentionIssue(
    @StringRes val titleRes: Int,
    @StringRes val messageRes: Int,
    @StringRes val actionLabelRes: Int,
    val priority: Int,
    val formatMessageWithAppName: Boolean = false
) {
    AUTH_EXPIRED(
        titleRes = R.string.attention_auth_expired_title,
        messageRes = R.string.attention_auth_expired_msg,
        actionLabelRes = R.string.attention_auth_expired_action,
        priority = 1
    ),
    FOLDER_PERMISSION_LOST(
        titleRes = R.string.attention_folder_lost_title,
        messageRes = R.string.attention_folder_lost_msg,
        actionLabelRes = R.string.attention_folder_lost_action,
        priority = 2
    ),
    DRIVE_FULL(
        titleRes = R.string.attention_drive_full_title,
        messageRes = R.string.attention_drive_full_msg,
        actionLabelRes = R.string.attention_drive_full_action,
        priority = 3
    ),
    BATTERY_RESTRICTION(
        titleRes = R.string.attention_battery_title,
        messageRes = R.string.attention_battery_msg,
        actionLabelRes = R.string.attention_battery_action,
        priority = 4,
        formatMessageWithAppName = true
    ),
    WORKER_STOPPED(
        titleRes = R.string.attention_worker_stopped_title,
        messageRes = R.string.attention_worker_stopped_msg,
        actionLabelRes = R.string.attention_worker_stopped_action,
        priority = 5,
        formatMessageWithAppName = true
    ),
    NOTIFICATIONS_OFF(
        titleRes = R.string.attention_notifications_title,
        messageRes = R.string.attention_notifications_msg,
        actionLabelRes = R.string.attention_notifications_action,
        priority = 6
    )
}

data class OemBatteryConfirmationUi(
    val deviceName: String,
    val steps: String
)

data class SetupChecklistState(
    val isDriveConnected: Boolean = false,
    val isFolderSelected: Boolean = false,
    val isMediaPermissionGranted: Boolean = false,
    val areNotificationsAllowed: Boolean = false,
    val isBackgroundActivityAllowed: Boolean = false
) {
    val canEnableBackup: Boolean
        get() = isDriveConnected && isFolderSelected

    val isComplete: Boolean
        get() = isDriveConnected &&
            isFolderSelected &&
            isMediaPermissionGranted &&
            areNotificationsAllowed &&
            isBackgroundActivityAllowed

    val totalStepsCount: Int
        get() = 5

    val completedStepsCount: Int
        get() = listOf(
            isDriveConnected,
            isFolderSelected,
            isMediaPermissionGranted,
            areNotificationsAllowed,
            isBackgroundActivityAllowed
        ).count { it }
}

data class DashboardUiState(
    val counters: DashboardCounters = DashboardCounters(),
    val activeUpload: ActiveUploadProgress? = null,
    val recentBackups: List<HistoryItemModel> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val folderAccessState: AccessState = AccessState.OK,
    val networkState: PipelineNetworkState = PipelineNetworkState.CONNECTED,
    val attentionIssue: VaultAttentionIssue? = null,
    val attentionBanner: DashboardBannerModel? = null,
    val isSyncing: Boolean = false,
    val isRetryingFailed: Boolean = false,
    val authState: AuthState = AuthState.DISCONNECTED,
    val setupChecklist: SetupChecklistState = SetupChecklistState(),
    val showFirstRunChecklist: Boolean = false,
    val isCelebrating: Boolean = false,
    val currentTimeMillis: Long = System.currentTimeMillis(),
    val pendingConsentIntent: PendingIntent? = null,
    val isReauthorizing: Boolean = false,
    val isOemBackgroundConfirmed: Boolean = false,
    val oemBatteryDialog: OemBatteryConfirmationUi? = null
) {
    val lastBackupRelativeTime: String
        get() {
            val ts = counters.lastSuccessfulBackupTimestamp ?: return "Never"
            val diffMs = currentTimeMillis - ts
            if (diffMs < 0) return "Just now"

            val minutes = TimeUnit.MILLISECONDS.toMinutes(diffMs)
            val hours = TimeUnit.MILLISECONDS.toHours(diffMs)
            val days = TimeUnit.MILLISECONDS.toDays(diffMs)

            return when {
                minutes < 1 -> "Just now"
                minutes == 1L -> "1 min ago"
                minutes < 60 -> "$minutes min ago"
                hours == 1L -> "1 hour ago"
                hours < 24 -> "$hours hours ago"
                days == 1L -> "Yesterday"
                else -> "$days days ago"
            }
        }
}

private data class DashboardUploadSnapshot(
    val counters: DashboardCounters,
    val activeUpload: ActiveUploadProgress?,
    val recentBackups: List<HistoryItemModel>
)

private data class DashboardAuxiliaryState(
    val attention: VaultAttentionIssue?,
    val isSyncing: Boolean,
    val isRetryingFailed: Boolean,
    val authState: AuthState,
    val currentTime: Long,
    val pendingConsentIntent: PendingIntent?,
    val isReauthorizing: Boolean,
    val dismissedReasonKey: String?
)

@HiltViewModel
class DashboardViewModel private constructor(
    @field:SuppressLint("StaticFieldLeak")
    private val context: Context,
    private val uploadRepository: UploadRepository,
    private val settingsRepository: SettingsRepository,
    private val folderAccessManager: FolderAccessManager,
    private val recordingScanner: RecordingScanner,
    private val googleAuthManager: GoogleAuthManager,
    private val enableBackupUseCase: EnableBackupUseCase,
    private val pipelineDiagnosticsRepository: PipelineDiagnosticsRepository?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Boolean
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        uploadRepository: UploadRepository,
        settingsRepository: SettingsRepository,
        folderAccessManager: FolderAccessManager,
        recordingScanner: RecordingScanner,
        googleAuthManager: GoogleAuthManager,
        enableBackupUseCase: EnableBackupUseCase,
        pipelineDiagnosticsRepository: PipelineDiagnosticsRepository
    ) : this(
        context = context,
        uploadRepository = uploadRepository,
        settingsRepository = settingsRepository,
        folderAccessManager = folderAccessManager,
        recordingScanner = recordingScanner,
        googleAuthManager = googleAuthManager,
        enableBackupUseCase = enableBackupUseCase,
        pipelineDiagnosticsRepository = pipelineDiagnosticsRepository,
        internalMarker = true
    )

    constructor(
        context: Context,
        uploadRepository: UploadRepository,
        settingsRepository: SettingsRepository,
        folderAccessManager: FolderAccessManager,
        recordingScanner: RecordingScanner,
        googleAuthManager: GoogleAuthManager,
        enableBackupUseCase: EnableBackupUseCase
    ) : this(
        context = context,
        uploadRepository = uploadRepository,
        settingsRepository = settingsRepository,
        folderAccessManager = folderAccessManager,
        recordingScanner = recordingScanner,
        googleAuthManager = googleAuthManager,
        enableBackupUseCase = enableBackupUseCase,
        pipelineDiagnosticsRepository = null,
        internalMarker = true
    )

    private val isSyncingFlow = MutableStateFlow(false)
    private val isRetryingFailedFlow = MutableStateFlow(false)
    private var isChecklistEnableInFlight = false
    private val attentionIssueFlow = MutableStateFlow<VaultAttentionIssue?>(null)
    private val dismissedReasonKeyFlow = MutableStateFlow<String?>(null)
    private val isCelebratingFlow = MutableStateFlow(false)
    private val showOemBatteryDialogFlow = MutableStateFlow(false)
    private val systemCheckTriggerFlow = MutableStateFlow(0)
    private var awaitingBatteryExemptionReturn = false
    private var latestForceStopExitTimestamp: Long? = null
    private val pendingConsentIntentFlow = MutableStateFlow<PendingIntent?>(null)
    private val isReauthorizingFlow = MutableStateFlow(false)
    private val _userMessage = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val userMessage: SharedFlow<String> = _userMessage.asSharedFlow()

    @VisibleForTesting
    internal var uploadQueueEnqueuer: suspend () -> Unit = {
        WorkScheduler.scheduleUploadWork(context, settingsRepository, isExpedited = true)
    }

    @VisibleForTesting
    internal var mediaPermissionChecker: () -> Boolean = {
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
    internal var notificationPermissionChecker: () -> Boolean = {
        try {
            val sysEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                sysEnabled && ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                sysEnabled
            }
        } catch (_: Exception) {
            false
        }
    }

    @VisibleForTesting
    internal var batteryExemptionChecker: () -> Boolean = {
        try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
        } catch (_: Exception) {
            false
        }
    }

    @VisibleForTesting
    internal var appBackgroundRestrictedChecker: () -> Boolean = {
        PipelineDiagnosticsRepository.isAppBackgroundRestricted(context)
    }

    @VisibleForTesting
    internal var appStandbyBucketProvider: () -> Int? = {
        BackgroundPowerAssessment.readAppStandbyBucket(context)
    }

    @VisibleForTesting
    internal var deviceProfileProvider: () -> DeviceProfile = {
        DeviceProfileManager(context).getProfileForCurrentDevice()
    }

    @VisibleForTesting
    internal var networkStateProvider: () -> com.callvault.app.domain.diagnostics.PipelineNetworkState = {
        PipelineDiagnosticsRepository.readNetworkState(context)
    }

    @VisibleForTesting
    internal var expeditedScanScheduler: () -> Unit = {
        WorkScheduler.scheduleExpeditedScan(context)
    }

    // Ticker flow emitting current timestamp every 30 seconds to keep relative time fresh
    private val tickerFlow = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(30_000L)
        }
    }

    private val authReauthFlow = combine(
        pendingConsentIntentFlow,
        isReauthorizingFlow
    ) { pendingIntent, isReauthorizing -> pendingIntent to isReauthorizing }

    private val syncFlagsFlow = combine(
        isSyncingFlow,
        isRetryingFailedFlow
    ) { syncing, retryingFailed -> syncing to retryingFailed }

    private val auxiliaryFlow = combine(
        attentionIssueFlow,
        syncFlagsFlow,
        googleAuthManager.authState,
        combine(
            combine(tickerFlow, systemCheckTriggerFlow) { time, _ -> time },
            authReauthFlow
        ) { time, reauth -> time to reauth },
        dismissedReasonKeyFlow
    ) { attention, (syncing, retryingFailed), authState, (time, reauth), dismissedReasonKey ->
        DashboardAuxiliaryState(
            attention = attention,
            isSyncing = syncing,
            isRetryingFailed = retryingFailed,
            authState = authState,
            currentTime = time,
            pendingConsentIntent = reauth.first,
            isReauthorizing = reauth.second,
            dismissedReasonKey = dismissedReasonKey
        )
    }

    private val uploadSnapshotFlow = combine(
        uploadRepository.dashboardCounters,
        uploadRepository.activeUploadProgress,
        uploadRepository.recentCompletedBackups
    ) { counters, activeUpload, recentBackups ->
        DashboardUploadSnapshot(
            counters = counters,
            activeUpload = activeUpload,
            recentBackups = recentBackups
        )
    }

    private val diagnosticsSnapshotFlow: kotlinx.coroutines.flow.Flow<PipelineDiagnosticsSnapshot> =
        pipelineDiagnosticsRepository?.observeDiagnosticsSnapshot(50)
            ?: flowOf(PipelineDiagnosticsSnapshot())

    val uiState: StateFlow<DashboardUiState> = combine(
        combine(
            uploadSnapshotFlow,
            settingsRepository.settings,
            folderAccessManager.accessState
        ) { uploadSnap, settings, accessState ->
            Triple(uploadSnap, settings, accessState)
        },
        diagnosticsSnapshotFlow,
        auxiliaryFlow,
        combine(isCelebratingFlow, showOemBatteryDialogFlow) { celebrating, showOem -> celebrating to showOem }
    ) { (uploadSnap, settings, accessState), diagnostics, aux, (isCelebrating, showOemDialog) ->
        val counters = uploadSnap.counters
        val isBatteryExempt = batteryExemptionChecker()
        val isAppBgRestricted = appBackgroundRestrictedChecker() || diagnostics.healthSummary.isAppBackgroundRestricted
        val standbyBucket = appStandbyBucketProvider()
        val profile = deviceProfileProvider()
        val powerAssessment = BackgroundPowerAssessment.assessFromDevice(
            isBatteryOptimizationExempt = isBatteryExempt,
            isAppBackgroundRestricted = isAppBgRestricted,
            appStandbyBucket = standbyBucket,
            deviceProfile = profile,
            settings = settings,
            lastWorkerRunTimestamp = diagnostics.healthSummary.lastWorkerRunTimestamp ?: 0L,
            nowMillis = aux.currentTime
        )
        latestForceStopExitTimestamp = diagnostics.healthSummary.forceStopAssessment.exitTimestamp
        val areNotifsEnabled = notificationPermissionChecker()
        val isMediaGranted = mediaPermissionChecker()
        val networkState = networkStateProvider()

        val checklist = SetupChecklistState(
            isDriveConnected = settings.isDriveConnected,
            isFolderSelected = settings.isFolderSelected && accessState == AccessState.OK,
            isMediaPermissionGranted = isMediaGranted,
            areNotificationsAllowed = areNotifsEnabled,
            isBackgroundActivityAllowed = powerAssessment.isHealthyForBackground
        )

        val shouldShowChecklist = !settings.isFirstRunSetupCompleted && !checklist.isComplete

        val resolution = DashboardAttentionResolver.resolve(
            settings = settings,
            authState = aux.authState,
            accessState = accessState,
            isBatteryExempt = isBatteryExempt,
            isAppBackgroundRestricted = powerAssessment.isHardRestricted,
            areNotificationsAllowed = areNotifsEnabled,
            mediaPermissionGranted = isMediaGranted,
            networkState = networkState,
            healthSummary = diagnostics.healthSummary,
            diagnosticItems = diagnostics.recordings,
            simulatedIssue = aux.attention,
            dismissedReasonKey = aux.dismissedReasonKey,
            powerAssessment = powerAssessment
        )

        val oemDialog = if (showOemDialog) {
            OemBatteryConfirmationUi(
                deviceName = profile.displayName,
                steps = profile.batteryGuide.steps
            )
        } else {
            null
        }

        DashboardUiState(
            counters = counters,
            activeUpload = uploadSnap.activeUpload,
            recentBackups = uploadSnap.recentBackups,
            settings = settings,
            folderAccessState = accessState,
            networkState = networkState,
            attentionIssue = if (shouldShowChecklist) null else resolution.attentionIssue,
            attentionBanner = if (shouldShowChecklist) null else resolution.banner,
            isSyncing = aux.isSyncing,
            isRetryingFailed = aux.isRetryingFailed,
            authState = aux.authState,
            setupChecklist = checklist,
            showFirstRunChecklist = shouldShowChecklist,
            isCelebrating = isCelebrating,
            currentTimeMillis = aux.currentTime,
            pendingConsentIntent = aux.pendingConsentIntent,
            isReauthorizing = aux.isReauthorizing,
            isOemBackgroundConfirmed = powerAssessment.status == BackgroundPowerStatus.OEM_ALLOWED,
            oemBatteryDialog = oemDialog
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DashboardUiState()
    )

    private val connectivityManager: ConnectivityManager? = try {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    } catch (_: Exception) {
        null
    }

    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            systemCheckTriggerFlow.value++
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            systemCheckTriggerFlow.value++
        }

        override fun onLost(network: Network) {
            systemCheckTriggerFlow.value++
        }
    }

    init {
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        } catch (_: Exception) {
            networkCallbackRegistered = false
        }
        // App-open: Trigger immediate initial scan and verify folder access state
        folderAccessManager.verifyCurrentAccess()
        triggerManualSync()
    }

    override fun onCleared() {
        super.onCleared()
        if (networkCallbackRegistered) {
            try {
                connectivityManager?.unregisterNetworkCallback(networkCallback)
            } catch (_: Exception) {
                // Ignore if already unregistered
            }
            networkCallbackRegistered = false
        }
    }

    fun refreshSystemState() {
        dismissedReasonKeyFlow.value = null
        systemCheckTriggerFlow.value++
        folderAccessManager.verifyCurrentAccess()
        if (awaitingBatteryExemptionReturn) {
            awaitingBatteryExemptionReturn = false
            val isExempt = batteryExemptionChecker()
            val isRestricted = appBackgroundRestrictedChecker()
            val isAggressiveOem = deviceProfileProvider().quirks.contains(DeviceQuirk.AGGRESSIVE_BATTERY_FREEZER)
            if (!isExempt && !isRestricted && isAggressiveOem) {
                showOemBatteryDialogFlow.value = true
            }
        }
    }

    fun onBatteryExemptionLaunched() {
        awaitingBatteryExemptionReturn = true
    }

    fun confirmOemBatteryEnabled() {
        showOemBatteryDialogFlow.value = false
        viewModelScope.launch {
            settingsRepository.setOemBatteryGuidanceConfirmed(true)
            settingsRepository.setBatteryOptimizationBannerDismissed(true)
        }
    }

    fun dismissOemBatteryDialog() {
        showOemBatteryDialogFlow.value = false
    }

    /**
     * Bug-2 + Bug-3 fix: checklist completion enables backup ONLY when both Drive and
     * an accessible folder are configured via the shared EnableBackupUseCase.
     */
    fun completeChecklistAndEnableBackup() {
        if (isChecklistEnableInFlight || isCelebratingFlow.value) return
        isChecklistEnableInFlight = true
        viewModelScope.launch {
            try {
                val s = settingsRepository.settings.first()
                if (s.backupEnabled && s.isFirstRunSetupCompleted) {
                    return@launch
                }
                val folderAccessible = folderAccessManager.accessState.value == AccessState.OK
                if (!s.isDriveConnected || !s.isFolderSelected || !folderAccessible) {
                    RedactingLogger.w("Dashboard", "Enable backup called but Drive or accessible folder not ready")
                    return@launch
                }
                isCelebratingFlow.value = true
                settingsRepository.setFirstRunSetupCompleted(true)
                val success = enableBackupUseCase()
                if (success) {
                    WorkScheduler.scheduleAllWork(context, settingsRepository)
                }
                delay(2500)
                isCelebratingFlow.value = false
                triggerManualSync()
            } finally {
                isCelebratingFlow.value = false
                isChecklistEnableInFlight = false
            }
        }
    }

    fun enableInAppNotifications() {
        viewModelScope.launch {
            settingsRepository.setNotificationsEnabled(true)
        }
    }

    /**
     * Bug-2 + Bug-3 fix: backup toggle on the dashboard uses the shared EnableBackupUseCase.
     */
    fun setAutomaticBackup(enabled: Boolean) {
        viewModelScope.launch {
            RedactingLogger.i("Dashboard", "Toggled automatic backup to $enabled")
            if (enabled) {
                if (folderAccessManager.accessState.value != AccessState.OK) {
                    RedactingLogger.w("Dashboard", "Cannot enable backup: folder not accessible")
                    return@launch
                }
                val success = enableBackupUseCase()
                if (success) {
                    WorkScheduler.scheduleAllWork(context, settingsRepository)
                    val updated = settingsRepository.settings.first()
                    if (updated.backupExistingRecordings && updated.existingBackfillPending) {
                        WorkScheduler.scheduleExistingBackfillScan(context)
                    }
                    triggerManualSync()
                }
            } else {
                settingsRepository.setBackupEnabled(false)
                WorkScheduler.cancelUploadWork(context)
                WorkScheduler.cancelReconciliationWorker(context)
                WorkScheduler.cancelExistingBackfillScan(context)
                RetryScheduler.cancelWakeup(context)
            }
        }
    }

    fun triggerManualSync(scheduleExpeditedWorker: Boolean = false) {
        if (scheduleExpeditedWorker) {
            expeditedScanScheduler()
        }
        viewModelScope.launch {
            RedactingLogger.i("Dashboard", "Immediate storage scan triggered by user/app-open")
            isSyncingFlow.value = true
            try {
                recordingScanner.scanNow()
                val dueCount = recordingScanner.ensureReadyUploadsBackfilledAndCountDue()
                if (dueCount > 0 &&
                    settingsRepository.settings.first().backupEnabled &&
                    googleAuthManager.awaitInitialized() == AuthState.CONNECTED
                ) {
                    uploadQueueEnqueuer()
                }
            } catch (e: Exception) {
                RedactingLogger.e("Dashboard", "Error during scan", e)
            } finally {
                isSyncingFlow.value = false
            }
        }
    }

    fun retryAllFailedUploads() {
        if (isRetryingFailedFlow.value) return
        viewModelScope.launch {
            isRetryingFailedFlow.value = true
            try {
                val count = uploadRepository.retryAllFailedUploads()
                if (count > 0) {
                    uploadQueueEnqueuer()
                    val msg = try {
                        context.resources.getQuantityString(R.plurals.history_msg_queued_failed_count, count, count)
                    } catch (_: Exception) {
                        "Queued $count failed recording(s) for retry"
                    }
                    _userMessage.tryEmit(msg)
                } else {
                    val msg = try {
                        context.getString(R.string.history_msg_no_failed)
                    } catch (_: Exception) {
                        "No failed recordings to retry"
                    }
                    _userMessage.tryEmit(msg)
                }
            } finally {
                isRetryingFailedFlow.value = false
            }
        }
    }

    fun disconnectGoogleAccount(context: Context) {
        viewModelScope.launch {
            googleAuthManager.disconnect(context)
            WorkScheduler.cancelReconciliationWorker(context)
        }
    }

    fun seedFakeData() {
        viewModelScope.launch {
            uploadRepository.seedFakeData()
        }
    }

    fun onAuthExpiredSignInClick(
        activity: Activity?,
        onNavigateToConnectDrive: () -> Unit
    ) {
        if (isReauthorizingFlow.value) return
        viewModelScope.launch {
            isReauthorizingFlow.value = true
            try {
                val email = settingsRepository.settings.first().googleAccountEmail
                if (email.isNullOrBlank()) {
                    onNavigateToConnectDrive()
                    return@launch
                }
                when (val silentResult = googleAuthManager.getSilentAccessToken(context)) {
                    is SilentTokenResult.Token -> {
                        googleAuthManager.setAuthState(AuthState.CONNECTED)
                        uploadQueueEnqueuer()
                    }
                    is SilentTokenResult.NetworkError -> {
                        val msg = try {
                            context.getString(R.string.connect_drive_error_no_internet)
                        } catch (_: Exception) {
                            "No internet. Try again."
                        }
                        _userMessage.tryEmit(msg)
                    }
                    is SilentTokenResult.NeedsConsent -> {
                        if (activity == null) {
                            onNavigateToConnectDrive()
                            return@launch
                        }
                        when (val authResult = googleAuthManager.requestDriveAuthorization(activity, email)) {
                            is AuthorizationResult.Authorized -> {
                                googleAuthManager.setAuthState(AuthState.CONNECTED)
                                uploadQueueEnqueuer()
                            }
                            is AuthorizationResult.RequiresConsent -> {
                                pendingConsentIntentFlow.value = authResult.pendingIntent
                            }
                            is AuthorizationResult.Cancelled -> Unit
                            is AuthorizationResult.Error -> {
                                if (authResult.reason == AuthErrorReason.NETWORK_ERROR) {
                                    _userMessage.tryEmit(authResult.message)
                                } else {
                                    onNavigateToConnectDrive()
                                }
                            }
                        }
                    }
                }
            } finally {
                isReauthorizingFlow.value = false
            }
        }
    }

    fun onConsentResult(
        success: Boolean,
        activity: Activity?,
        onNavigateToConnectDrive: () -> Unit
    ) {
        pendingConsentIntentFlow.value = null
        if (!success || activity == null) return
        viewModelScope.launch {
            isReauthorizingFlow.value = true
            try {
                val email = settingsRepository.settings.first().googleAccountEmail
                if (email.isNullOrBlank()) {
                    onNavigateToConnectDrive()
                    return@launch
                }
                when (val authResult = googleAuthManager.requestDriveAuthorization(activity, email)) {
                    is AuthorizationResult.Authorized -> {
                        googleAuthManager.setAuthState(AuthState.CONNECTED)
                        uploadQueueEnqueuer()
                    }
                    is AuthorizationResult.RequiresConsent -> {
                        pendingConsentIntentFlow.value = authResult.pendingIntent
                    }
                    is AuthorizationResult.Cancelled -> Unit
                    is AuthorizationResult.Error -> {
                        if (authResult.reason == AuthErrorReason.NETWORK_ERROR) {
                            _userMessage.tryEmit(authResult.message)
                        } else {
                            onNavigateToConnectDrive()
                        }
                    }
                }
            } finally {
                isReauthorizingFlow.value = false
            }
        }
    }

    fun clearAttentionIssue(reasonKey: String? = null) {
        val currentBanner = uiState.value.attentionBanner
        attentionIssueFlow.value = null
        dismissedReasonKeyFlow.value = reasonKey ?: currentBanner?.reasonKey
        viewModelScope.launch {
            when (currentBanner?.issue) {
                VaultAttentionIssue.BATTERY_RESTRICTION -> {
                    if (currentBanner.action == DashboardBannerAction.REQUEST_BATTERY_EXEMPTION) {
                        settingsRepository.setBatteryOptimizationBannerDismissed(true)
                    }
                }
                VaultAttentionIssue.WORKER_STOPPED -> {
                    latestForceStopExitTimestamp?.takeIf { it > 0L }?.let { exitTs ->
                        settingsRepository.setAcknowledgedForceStopTimestamp(exitTs)
                    }
                }
                else -> Unit
            }
        }
    }

    fun simulateAttentionIssue(issue: VaultAttentionIssue) {
        dismissedReasonKeyFlow.value = null
        attentionIssueFlow.value = issue
    }
}
