package com.callvault.app.ui.screens.troubleshooting

import android.Manifest
import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.callvault.app.BuildConfig
import com.callvault.app.R
import com.callvault.app.data.repository.PipelineDiagnosticsRepository
import com.callvault.app.data.repository.PipelineDiagnosticsSnapshot
import com.callvault.app.data.source.MediaStoreRecordingSource
import com.callvault.app.data.source.SafRecordingSource
import com.callvault.app.domain.auth.AuthDiagnostics
import com.callvault.app.domain.auth.AuthFailureCategory
import com.callvault.app.domain.auth.ClientIdSource
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProvider
import com.callvault.app.domain.auth.GoogleClientIdValidator
import com.callvault.app.domain.auth.SilentTokenResult
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.callvault.app.domain.diagnostics.BackgroundPowerAssessment
import com.callvault.app.domain.diagnostics.BackgroundPowerStatus
import com.callvault.app.domain.diagnostics.ForceStopAssessment
import com.callvault.app.domain.diagnostics.ForceStopStatus
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.profile.DeviceProfile
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.profile.DeviceQuirk
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.usecase.DriveUploadManager
import com.callvault.app.util.ContentTriggerTracker
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

enum class CheckStatus {
    GREEN,
    AMBER,
    RED
}

enum class FixActionType {
    REQUEST_MEDIA_PERMISSION,
    PICK_SAF_FOLDER,
    REQUEST_NOTIFICATION_PERMISSION,
    OPEN_BATTERY_SETTINGS,
    OPEN_APP_SETTINGS,
    OPEN_ACCOUNT_SETTINGS,
    RECONNECT_DRIVE,
    VIEW_COMPATIBILITY_REPORT,
    CONFIRM_OEM_BATTERY,
    MARK_FORCE_STOP_RESOLVED
}

data class CompatibilityCheckItem(
    val id: String,
    val title: String,
    val value: String,
    val status: CheckStatus,
    val description: String,
    val fixActionLabel: String? = null,
    val fixType: FixActionType? = null,
    val secondaryFixActionLabel: String? = null,
    val secondaryFixType: FixActionType? = null
)

data class GoogleSignInDiagnosticsUi(
    val authState: AuthState = AuthState.DISCONNECTED,
    val lastSuccessfulTokenText: String = "Never",
    val lastFailureCategoryText: String = "None",
    val isTesting: Boolean = false,
    val testResultMessage: String? = null,
    val testResultSuccess: Boolean? = null
)

private data class SignInTestState(
    val isTesting: Boolean = false,
    val resultMessage: String? = null,
    val isSuccess: Boolean? = null
)

data class BackgroundHealthAlertUi(
    val title: String,
    val summary: String,
    val deviceStepsTitle: String,
    val deviceSteps: String,
    val forceStopExplanation: String,
    val showBatteryFix: Boolean,
    val showAppInfoFix: Boolean,
    val showConfirmOemFix: Boolean = false,
    val resolveForceStopExitTimestamp: Long? = null
)

data class TroubleshootingUiState(
    val checks: List<CompatibilityCheckItem> = emptyList(),
    val isChecking: Boolean = false,
    val allChecksPassed: Boolean = false,
    val lastContentTriggerText: String = "",
    val signInStatus: GoogleSignInDiagnosticsUi = GoogleSignInDiagnosticsUi(),
    val backgroundActivity: BackgroundActivitySummary = BackgroundActivitySummary(),
    val backgroundHealthAlert: BackgroundHealthAlertUi? = null
)

sealed interface DebugUploadState {
    data object Idle : DebugUploadState
    data object Uploading : DebugUploadState
    data class Success(val message: String) : DebugUploadState
    data class Error(val message: String) : DebugUploadState
}

@HiltViewModel
class TroubleshootingViewModel private constructor(
    @field:SuppressLint("StaticFieldLeak")
    private val context: Context,
    private val folderAccessManager: FolderAccessManager,
    private val mediaStoreSource: MediaStoreRecordingSource,
    private val safSource: SafRecordingSource,
    private val settingsRepository: SettingsRepository,
    private val googleAuthManager: GoogleAuthManager,
    private val deviceProfileManager: DeviceProfileManager,
    private val driveUploadManager: DriveUploadManager,
    private val googleClientConfigProvider: GoogleClientConfigProvider,
    private val backgroundActivityRepository: BackgroundActivityRepository,
    private val pipelineDiagnosticsRepository: PipelineDiagnosticsRepository?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Boolean
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        folderAccessManager: FolderAccessManager,
        mediaStoreSource: MediaStoreRecordingSource,
        safSource: SafRecordingSource,
        settingsRepository: SettingsRepository,
        googleAuthManager: GoogleAuthManager,
        deviceProfileManager: DeviceProfileManager,
        driveUploadManager: DriveUploadManager,
        googleClientConfigProvider: GoogleClientConfigProvider,
        backgroundActivityRepository: BackgroundActivityRepository,
        pipelineDiagnosticsRepository: PipelineDiagnosticsRepository
    ) : this(
        context = context,
        folderAccessManager = folderAccessManager,
        mediaStoreSource = mediaStoreSource,
        safSource = safSource,
        settingsRepository = settingsRepository,
        googleAuthManager = googleAuthManager,
        deviceProfileManager = deviceProfileManager,
        driveUploadManager = driveUploadManager,
        googleClientConfigProvider = googleClientConfigProvider,
        backgroundActivityRepository = backgroundActivityRepository,
        pipelineDiagnosticsRepository = pipelineDiagnosticsRepository,
        internalMarker = true
    )

    constructor(
        context: Context,
        folderAccessManager: FolderAccessManager,
        mediaStoreSource: MediaStoreRecordingSource,
        safSource: SafRecordingSource,
        settingsRepository: SettingsRepository,
        googleAuthManager: GoogleAuthManager,
        deviceProfileManager: DeviceProfileManager,
        driveUploadManager: DriveUploadManager,
        googleClientConfigProvider: GoogleClientConfigProvider,
        backgroundActivityRepository: BackgroundActivityRepository
    ) : this(
        context = context,
        folderAccessManager = folderAccessManager,
        mediaStoreSource = mediaStoreSource,
        safSource = safSource,
        settingsRepository = settingsRepository,
        googleAuthManager = googleAuthManager,
        deviceProfileManager = deviceProfileManager,
        driveUploadManager = driveUploadManager,
        googleClientConfigProvider = googleClientConfigProvider,
        backgroundActivityRepository = backgroundActivityRepository,
        pipelineDiagnosticsRepository = null,
        internalMarker = true
    )

    @VisibleForTesting
    internal var deviceAccountChecker: () -> Boolean? = {
        try {
            val am = AccountManager.get(context)
            am?.getAccountsByType("com.google")?.isNotEmpty()
        } catch (_: Exception) {
            null
        }
    }

    @VisibleForTesting
    internal var playServicesChecker: () -> Boolean = {
        try {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        } catch (_: Exception) {
            true
        }
    }

    @VisibleForTesting
    internal var uploadQueueEnqueuer: suspend () -> Unit = {
        WorkScheduler.scheduleUploadWork(context, settingsRepository, isExpedited = true)
    }

    @VisibleForTesting
    internal var batteryExemptionChecker: () -> Boolean = {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    }

    @VisibleForTesting
    internal var backgroundRestrictedChecker: () -> Boolean = {
        PipelineDiagnosticsRepository.isAppBackgroundRestricted(context)
    }

    @VisibleForTesting
    internal var appStandbyBucketProvider: () -> Int? = {
        BackgroundPowerAssessment.readAppStandbyBucket(context)
    }

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var deviceProfileProvider: () -> DeviceProfile = {
        deviceProfileManager.getProfileForCurrentDevice()
    }

    private val isCheckingFlow = MutableStateFlow(false)
    private val systemRefreshTickFlow = MutableStateFlow(0)
    private val signInTestStateFlow = MutableStateFlow(SignInTestState())
    private val _debugUploadState = MutableStateFlow<DebugUploadState>(DebugUploadState.Idle)
    val debugUploadState: StateFlow<DebugUploadState> = _debugUploadState.asStateFlow()

    private val authAndConfigFlow = combine(
        googleAuthManager.authState,
        googleAuthManager.diagnostics,
        googleClientConfigProvider.webClientIdFlow,
        googleClientConfigProvider.sourceFlow,
        signInTestStateFlow
    ) { authState, diagnostics, webClientId, clientIdSource, signInTestState ->
        AuthAndConfigSnapshot(
            authState = authState,
            diagnostics = diagnostics,
            webClientId = webClientId,
            clientIdSource = clientIdSource,
            signInTestState = signInTestState
        )
    }

    private data class AuthAndConfigSnapshot(
        val authState: AuthState,
        val diagnostics: AuthDiagnostics,
        val webClientId: String?,
        val clientIdSource: ClientIdSource,
        val signInTestState: SignInTestState
    )

    private val diagnosticsSnapshotFlow =
        pipelineDiagnosticsRepository?.observeDiagnosticsSnapshot(50)
            ?: flowOf(PipelineDiagnosticsSnapshot())

    val uiState: StateFlow<TroubleshootingUiState> = combine(
        combine(
            settingsRepository.settings,
            folderAccessManager.accessState,
            folderAccessManager.isSafActiveFallback
        ) { settings, accessState, isSafActive ->
            Triple(settings, accessState, isSafActive)
        },
        authAndConfigFlow,
        combine(
            combine(isCheckingFlow, systemRefreshTickFlow) { checking, _ -> checking },
            backgroundActivityRepository.observeLast7Days(),
            diagnosticsSnapshotFlow
        ) { checking, activity, snapshot ->
            Triple(checking, activity, snapshot)
        }
    ) { (settings, accessState, isSafActive), authSnapshot, (checking, activity, diagnosticsSnapshot) ->
        val batteryExempt = batteryExemptionChecker()
        val appRestricted = backgroundRestrictedChecker() || diagnosticsSnapshot.healthSummary.isAppBackgroundRestricted
        val standbyBucket = appStandbyBucketProvider()
        val nowMillis = currentTimeMillisProvider()
        val lastWorkerRun = listOfNotNull(
            activity.lastWorkerRunTimestamp.takeIf { it > 0L },
            diagnosticsSnapshot.healthSummary.lastWorkerRunTimestamp?.takeIf { it > 0L }
        ).maxOrNull() ?: 0L
        val profile = deviceProfileProvider()
        val powerAssessment = BackgroundPowerAssessment.assessFromDevice(
            isBatteryOptimizationExempt = batteryExempt,
            isAppBackgroundRestricted = appRestricted,
            appStandbyBucket = standbyBucket,
            deviceProfile = profile,
            settings = settings,
            lastWorkerRunTimestamp = lastWorkerRun,
            nowMillis = nowMillis
        )
        val forceStopAssessment = resolveEffectiveForceStopAssessment(
            settings = settings,
            activity = activity,
            diagnosticsSnapshot = diagnosticsSnapshot,
            isAppBackgroundRestricted = powerAssessment.isHardRestricted
        )
        val checkList = runDeviceChecks(
            accessState = accessState,
            settings = settings,
            authState = authSnapshot.authState,
            isSafActive = isSafActive,
            webClientId = authSnapshot.webClientId,
            clientIdSource = authSnapshot.clientIdSource,
            powerAssessment = powerAssessment,
            deviceProfile = profile,
            forceStopAssessment = forceStopAssessment
        )
        val allGreen = checkList.all { it.status == CheckStatus.GREEN }
        val signInUi = buildGoogleSignInDiagnosticsUi(
            authState = authSnapshot.authState,
            diagnostics = authSnapshot.diagnostics,
            testState = authSnapshot.signInTestState
        )
        val alertUi = buildBackgroundHealthAlert(
            powerAssessment = powerAssessment,
            profile = profile,
            forceStopAssessment = forceStopAssessment
        )
        TroubleshootingUiState(
            checks = checkList,
            isChecking = checking,
            allChecksPassed = allGreen,
            lastContentTriggerText = if (BuildConfig.DEBUG) {
                ContentTriggerTracker.formatDebugStatus(settings.lastContentTriggerTimestamp)
            } else {
                ""
            },
            signInStatus = signInUi,
            backgroundActivity = activity,
            backgroundHealthAlert = alertUi
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TroubleshootingUiState(
            checks = runDeviceChecks(AccessState.OK, AppSettings(), AuthState.DISCONNECTED, isSafActive = false, webClientId = null),
            lastContentTriggerText = if (BuildConfig.DEBUG) ContentTriggerTracker.formatDebugStatus(0L) else ""
        )
    )

    fun testSignInNow() {
        if (signInTestStateFlow.value.isTesting) return
        viewModelScope.launch {
            signInTestStateFlow.value = SignInTestState(isTesting = true)
            val wasExpired = googleAuthManager.authState.value == AuthState.EXPIRED
            googleAuthManager.invalidateCachedToken()
            when (val result = googleAuthManager.getSilentAccessToken(context)) {
                is SilentTokenResult.Token -> {
                    if (wasExpired || googleAuthManager.authState.value == AuthState.EXPIRED) {
                        googleAuthManager.setAuthState(AuthState.CONNECTED)
                        uploadQueueEnqueuer()
                    }
                    signInTestStateFlow.value = SignInTestState(
                        isTesting = false,
                        resultMessage = str(
                            R.string.troubleshooting_test_signin_success,
                            "Sign-in succeeded: access token verified."
                        ),
                        isSuccess = true
                    )
                }
                is SilentTokenResult.NetworkError -> {
                    signInTestStateFlow.value = SignInTestState(
                        isTesting = false,
                        resultMessage = str(
                            R.string.troubleshooting_test_signin_transient,
                            "Transient failure (${result.message}). Auth state unchanged.",
                            result.message
                        ),
                        isSuccess = false
                    )
                }
                is SilentTokenResult.NeedsConsent -> {
                    signInTestStateFlow.value = SignInTestState(
                        isTesting = false,
                        resultMessage = str(
                            R.string.troubleshooting_test_signin_consent,
                            "Consent/sign-in required. Use Reconnect Drive to authorize."
                        ),
                        isSuccess = false
                    )
                }
            }
        }
    }

    private fun buildGoogleSignInDiagnosticsUi(
        authState: AuthState,
        diagnostics: AuthDiagnostics,
        testState: SignInTestState
    ): GoogleSignInDiagnosticsUi {
        val tokenTimeText = diagnostics.lastSuccessfulTokenTimestamp
            ?.takeIf { it > 0L }
            ?.let { ts ->
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ts))
            }
            ?: str(R.string.troubleshooting_value_never, "Never")

        val failureCategoryText = diagnostics.lastFailureCategory?.label
            ?: str(R.string.troubleshooting_value_none, "None")

        return GoogleSignInDiagnosticsUi(
            authState = authState,
            lastSuccessfulTokenText = tokenTimeText,
            lastFailureCategoryText = failureCategoryText,
            isTesting = testState.isTesting,
            testResultMessage = testState.resultMessage,
            testResultSuccess = testState.isSuccess
        )
    }

    fun recheck() {
        viewModelScope.launch {
            isCheckingFlow.value = true
            systemRefreshTickFlow.value++
            folderAccessManager.verifyCurrentAccess()
            delay(500)
            isCheckingFlow.value = false
        }
    }

    fun refreshPowerState() {
        systemRefreshTickFlow.value++
    }

    fun confirmOemBatteryEnabled() {
        viewModelScope.launch {
            settingsRepository.setOemBatteryGuidanceConfirmed(true)
            settingsRepository.setBatteryOptimizationBannerDismissed(true)
        }
    }

    fun markForceStopResolved(exitTimestamp: Long? = null) {
        viewModelScope.launch {
            val resolvedTs = exitTimestamp ?: currentTimeMillisProvider()
            settingsRepository.setAcknowledgedForceStopTimestamp(resolvedTs)
        }
    }

    fun triggerDebugTestUpload() {
        if (!BuildConfig.DEBUG) return
        if (_debugUploadState.value is DebugUploadState.Uploading) return

        viewModelScope.launch {
            _debugUploadState.value = DebugUploadState.Uploading
            val result = driveUploadManager.uploadTestFile()
            if (result.isSuccess) {
                val uploaded = result.getOrThrow()
                val sizeQty = if (uploaded.size == 1L) 1 else 2
                _debugUploadState.value = DebugUploadState.Success(
                    plural(
                        R.plurals.troubleshooting_debug_upload_success,
                        sizeQty,
                        "Uploaded ${uploaded.size} bytes to ${DriveRepository.DRIVE_FOLDER_NAME}",
                        uploaded.size,
                        DriveRepository.DRIVE_FOLDER_NAME
                    )
                )
            } else {
                val err = result.exceptionOrNull()
                _debugUploadState.value = DebugUploadState.Error(
                    err?.localizedMessage ?: str(
                        R.string.troubleshooting_test_upload_failed,
                        "Test upload failed. Verify Google Drive is connected."
                    )
                )
            }
        }
    }

    private fun runDeviceChecks(
        accessState: AccessState,
        settings: AppSettings,
        authState: AuthState,
        isSafActive: Boolean,
        webClientId: String?,
        clientIdSource: ClientIdSource = ClientIdSource.NONE,
        powerAssessment: BackgroundPowerAssessment = BackgroundPowerAssessment.assess(
            isBatteryOptimizationExempt = batteryExemptionChecker(),
            isAppBackgroundRestricted = backgroundRestrictedChecker()
        ),
        deviceProfile: DeviceProfile = deviceProfileManager.getProfileForCurrentDevice(),
        forceStopAssessment: ForceStopAssessment = ForceStopAssessment()
    ): List<CompatibilityCheckItem> {
        val list = mutableListOf<CompatibilityCheckItem>()
        val appName = str(R.string.app_name, "Call Vault")

        // 1. Android version & Device Model
        val manufacturer = Build.MANUFACTURER?.replaceFirstChar { it.uppercase() } ?: "Android"
        val model = Build.MODEL ?: "Device"
        val deviceDesc = "$manufacturer $model"
        val release = Build.VERSION.RELEASE ?: str(R.string.report_unknown, "Unknown")
        val osDesc = str(
            R.string.troubleshooting_check_device_os,
            "Android $release (API ${Build.VERSION.SDK_INT})",
            release,
            Build.VERSION.SDK_INT
        )
        list.add(
            CompatibilityCheckItem(
                id = "device_info",
                title = str(R.string.troubleshooting_check_device_title, "Device & Operating System"),
                value = "$deviceDesc • $osDesc",
                status = CheckStatus.GREEN,
                description = str(
                    R.string.troubleshooting_check_device_desc,
                    "$appName supports this device.",
                    appName
                )
            )
        )

        // 2. MediaStore Audio Access
        val mediaPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        val mediaPermGranted = ContextCompat.checkSelfPermission(context, mediaPerm) == PackageManager.PERMISSION_GRANTED
        if (mediaPermGranted) {
            list.add(
                CompatibilityCheckItem(
                    id = "mediastore_check",
                    title = str(R.string.troubleshooting_check_mediastore_title, "MediaStore Audio Discovery"),
                    value = str(R.string.troubleshooting_check_mediastore_ok, "Read Access Active"),
                    status = CheckStatus.GREEN,
                    description = str(
                        R.string.troubleshooting_check_mediastore_ok_desc,
                        "Able to scan device audio index for call recordings."
                    )
                )
            )
        } else {
            list.add(
                CompatibilityCheckItem(
                    id = "mediastore_check",
                    title = str(R.string.troubleshooting_check_mediastore_title, "MediaStore Audio Discovery"),
                    value = str(R.string.troubleshooting_check_mediastore_denied, "Permission Not Granted"),
                    status = CheckStatus.AMBER,
                    description = str(
                        R.string.troubleshooting_check_mediastore_denied_desc,
                        "Required to auto-detect recording directories and index audio."
                    ),
                    fixActionLabel = str(R.string.troubleshooting_fix_grant_permission, "Grant Permission"),
                    fixType = FixActionType.REQUEST_MEDIA_PERMISSION
                )
            )
        }

        // 3. SAF Folder Access Health
        val folderTitle = str(R.string.troubleshooting_check_folder_title, "Recordings Folder Access")
        val folderUri = settings.selectedFolderUri
        if (folderUri.isNullOrBlank()) {
            list.add(
                CompatibilityCheckItem(
                    id = "saf_check",
                    title = folderTitle,
                    value = str(R.string.troubleshooting_check_folder_none, "No Folder Selected"),
                    status = CheckStatus.AMBER,
                    description = str(
                        R.string.troubleshooting_check_folder_none_desc,
                        "Select your call recorder directory to start backing up."
                    ),
                    fixActionLabel = str(R.string.troubleshooting_fix_select_folder, "Select Folder"),
                    fixType = FixActionType.PICK_SAF_FOLDER
                )
            )
        } else {
            when (accessState) {
                AccessState.OK -> {
                    list.add(
                        CompatibilityCheckItem(
                            id = "saf_check",
                            title = folderTitle,
                            value = str(R.string.troubleshooting_check_folder_ok, "Valid & Persisted"),
                            status = CheckStatus.GREEN,
                            description = str(
                                R.string.troubleshooting_check_folder_ok_desc,
                                "Persisted URI permission is active and directory is readable."
                            )
                        )
                    )
                }
                AccessState.PERMISSION_REVOKED -> {
                    list.add(
                        CompatibilityCheckItem(
                            id = "saf_check",
                            title = folderTitle,
                            value = str(R.string.troubleshooting_check_folder_revoked, "Permission Revoked"),
                            status = CheckStatus.RED,
                            description = str(
                                R.string.troubleshooting_check_folder_revoked_desc,
                                "Android OS revoked persistable URI permission. Re-select the folder."
                            ),
                            fixActionLabel = str(R.string.troubleshooting_fix_regrant_access, "Re-Grant Access"),
                            fixType = FixActionType.PICK_SAF_FOLDER
                        )
                    )
                }
                AccessState.FOLDER_MISSING -> {
                    list.add(
                        CompatibilityCheckItem(
                            id = "saf_check",
                            title = folderTitle,
                            value = str(R.string.troubleshooting_check_folder_missing, "Folder Missing"),
                            status = CheckStatus.RED,
                            description = str(
                                R.string.troubleshooting_check_folder_missing_desc,
                                "Configured directory was deleted or unmounted."
                            ),
                            fixActionLabel = str(R.string.troubleshooting_fix_choose_new_folder, "Choose New Folder"),
                            fixType = FixActionType.PICK_SAF_FOLDER
                        )
                    )
                }
                AccessState.NO_PERMISSION -> {
                    list.add(
                        CompatibilityCheckItem(
                            id = "saf_check",
                            title = folderTitle,
                            value = str(R.string.troubleshooting_check_folder_denied, "Access Denied"),
                            status = CheckStatus.RED,
                            description = str(
                                R.string.troubleshooting_check_folder_denied_desc,
                                "Storage access is blocked by system permissions."
                            ),
                            fixActionLabel = str(R.string.troubleshooting_fix_open_settings, "Fix in Settings"),
                            fixType = FixActionType.OPEN_APP_SETTINGS
                        )
                    )
                }
            }
        }

        // 3b. File-Only Call Recorder Check (MediaStore vs SAF auto-fallback) — developer diagnostics only
        if (BuildConfig.DEBUG && isSafActive) {
            list.add(
                CompatibilityCheckItem(
                    id = "saf_active_fallback_check",
                    title = str(R.string.troubleshooting_check_saf_mode_title, "File-Only Call Recorder Mode"),
                    value = str(R.string.troubleshooting_check_saf_mode_value, "SAF Active"),
                    status = CheckStatus.GREEN,
                    description = str(
                        R.string.troubleshooting_check_saf_mode_desc,
                        "MediaStore returned zero files for the selected folder. Storage Access Framework (SAF) is active automatically to read call recordings directly from storage."
                    )
                )
            )
        }

        // 4. Google Sign-In readiness (Client ID + Android account + Drive connection)
        list.add(buildGoogleSignInCheckItem(settings, authState, webClientId, clientIdSource))

        // 4b. Google Drive Connection Status
        val driveTitle = str(R.string.troubleshooting_check_drive_title, "Google Drive Connection")
        when {
            authState == AuthState.CONNECTED && !settings.googleAccountEmail.isNullOrBlank() -> {
                list.add(
                    CompatibilityCheckItem(
                        id = "drive_auth_check",
                        title = driveTitle,
                        value = str(R.string.troubleshooting_check_drive_connected, "Connected"),
                        status = CheckStatus.GREEN,
                        description = str(
                            R.string.troubleshooting_check_drive_connected_desc,
                            "Connected to ${settings.googleAccountEmail} with drive.file scope.",
                            settings.googleAccountEmail
                        )
                    )
                )
            }
            authState == AuthState.EXPIRED -> {
                list.add(
                    CompatibilityCheckItem(
                        id = "drive_auth_check",
                        title = driveTitle,
                        value = str(R.string.troubleshooting_check_drive_expired, "Authorization Expired"),
                        status = CheckStatus.RED,
                        description = str(
                            R.string.troubleshooting_check_drive_expired_desc,
                            "Google Drive token expired or permissions revoked. Reconnect to resume backups."
                        ),
                        fixActionLabel = str(R.string.troubleshooting_fix_reconnect_drive, "Reconnect Drive"),
                        fixType = FixActionType.RECONNECT_DRIVE
                    )
                )
            }
            else -> {
                list.add(
                    CompatibilityCheckItem(
                        id = "drive_auth_check",
                        title = driveTitle,
                        value = str(R.string.troubleshooting_check_drive_disconnected, "Not Connected"),
                        status = CheckStatus.AMBER,
                        description = str(
                            R.string.troubleshooting_check_drive_disconnected_desc,
                            "No Google account linked. Backups cannot be uploaded to Google Drive."
                        ),
                        fixActionLabel = str(R.string.troubleshooting_fix_connect_drive, "Connect Drive"),
                        fixType = FixActionType.RECONNECT_DRIVE
                    )
                )
            }
        }

        // 5. Battery Optimization Check
        val batteryTitle = str(R.string.troubleshooting_check_battery_title, "Battery Optimization")
        val forceStopNoteText = str(
            R.string.troubleshooting_force_stop_note,
            "Swiping $appName away from Recent Apps is fine, but tapping \"Force stop\" in Android App Info disables all background work until you open the app again.",
            appName
        )
        when (powerAssessment.status) {
            BackgroundPowerStatus.UNRESTRICTED -> {
                list.add(
                    CompatibilityCheckItem(
                        id = "battery_check",
                        title = batteryTitle,
                        value = str(R.string.troubleshooting_check_battery_ok, "Unrestricted"),
                        status = CheckStatus.GREEN,
                        description = str(R.string.troubleshooting_check_battery_desc, "Background sync is unrestricted.", appName)
                    )
                )
            }
            BackgroundPowerStatus.OEM_ALLOWED -> {
                list.add(
                    CompatibilityCheckItem(
                        id = "battery_check",
                        title = batteryTitle,
                        value = str(R.string.troubleshooting_check_battery_oem_allowed, "OEM Allowed"),
                        status = CheckStatus.GREEN,
                        description = str(
                            R.string.troubleshooting_check_battery_oem_allowed_desc,
                            "Background activity is allowed on ${deviceProfile.displayName} and workers are running normally (Android Doze flag is managed separately by your phone).",
                            deviceProfile.displayName
                        )
                    )
                )
            }
            BackgroundPowerStatus.RESTRICTED_BY_OS -> {
                list.add(
                    CompatibilityCheckItem(
                        id = "battery_check",
                        title = batteryTitle,
                        value = str(R.string.troubleshooting_check_battery_restricted_os, "Restricted by OS"),
                        status = CheckStatus.RED,
                        description = str(
                            R.string.troubleshooting_check_battery_restricted_os_desc,
                            "Android is blocking background work for $appName. Open App Settings → Battery and enable background activity.",
                            appName
                        ) + "\n\n" + forceStopNoteText,
                        fixActionLabel = str(R.string.troubleshooting_action_app_info, "App Settings"),
                        fixType = FixActionType.OPEN_APP_SETTINGS,
                        secondaryFixActionLabel = str(R.string.troubleshooting_fix_set_unrestricted, "Set Unrestricted"),
                        secondaryFixType = FixActionType.OPEN_BATTERY_SETTINGS
                    )
                )
            }
            BackgroundPowerStatus.OPTIMIZED_UNEXEMPTED -> {
                list.add(
                    CompatibilityCheckItem(
                        id = "battery_check",
                        title = batteryTitle,
                        value = str(R.string.troubleshooting_check_battery_optimized, "Optimized"),
                        status = CheckStatus.AMBER,
                        description = str(
                            R.string.troubleshooting_check_battery_restricted_desc,
                            "Aggressive background killers (OnePlus, Samsung, Xiaomi) may delay sync."
                        ) + "\n\n" + forceStopNoteText,
                        fixActionLabel = str(R.string.troubleshooting_fix_set_unrestricted, "Set Unrestricted"),
                        fixType = FixActionType.OPEN_BATTERY_SETTINGS,
                        secondaryFixActionLabel = if (powerAssessment.isAggressiveOem) {
                            str(R.string.troubleshooting_fix_confirm_oem, "Confirm OEM Enabled")
                        } else {
                            null
                        },
                        secondaryFixType = if (powerAssessment.isAggressiveOem) {
                            FixActionType.CONFIRM_OEM_BATTERY
                        } else {
                            null
                        }
                    )
                )
            }
        }

        // 5b. Force-Stop & Background Worker Health Check
        val workerHealthTitle = str(R.string.troubleshooting_check_force_stop_title, "Background Worker Health")
        if (forceStopAssessment.isRecent || forceStopAssessment.status != ForceStopStatus.NONE) {
            val canResolveExit = forceStopAssessment.status == ForceStopStatus.DETECTED_FORCE_STOP
            list.add(
                CompatibilityCheckItem(
                    id = "force_stop_check",
                    title = workerHealthTitle,
                    value = str(R.string.troubleshooting_check_force_stop_issue, "Restricted or Force-Stopped"),
                    status = CheckStatus.RED,
                    description = "${forceStopAssessment.summary}\n$forceStopNoteText",
                    fixActionLabel = str(R.string.troubleshooting_action_app_info, "App Settings"),
                    fixType = FixActionType.OPEN_APP_SETTINGS,
                    secondaryFixActionLabel = if (canResolveExit) {
                        str(R.string.troubleshooting_action_mark_resolved, "Mark Resolved")
                    } else {
                        str(R.string.troubleshooting_fix_set_unrestricted, "Set Unrestricted")
                    },
                    secondaryFixType = if (canResolveExit) {
                        FixActionType.MARK_FORCE_STOP_RESOLVED
                    } else {
                        FixActionType.OPEN_BATTERY_SETTINGS
                    }
                )
            )
        } else {
            list.add(
                CompatibilityCheckItem(
                    id = "force_stop_check",
                    title = workerHealthTitle,
                    value = str(R.string.troubleshooting_check_force_stop_ok, "Running Normally"),
                    status = CheckStatus.GREEN,
                    description = forceStopNoteText
                )
            )
        }

        // 6. Notification Permission Status
        val notifTitle = str(R.string.troubleshooting_check_notif_title, "Backup Notifications")
        val notificationsEnabled = try {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: Exception) {
            true
        }
        if (notificationsEnabled) {
            list.add(
                CompatibilityCheckItem(
                    id = "notification_check",
                    title = notifTitle,
                    value = str(R.string.troubleshooting_check_notif_allowed, "Allowed"),
                    status = CheckStatus.GREEN,
                    description = str(R.string.troubleshooting_check_notif_desc, "Notifications enabled.", appName)
                )
            )
        } else {
            list.add(
                CompatibilityCheckItem(
                    id = "notification_check",
                    title = notifTitle,
                    value = str(R.string.troubleshooting_check_notif_disabled, "Disabled"),
                    status = CheckStatus.AMBER,
                    description = str(
                        R.string.troubleshooting_check_notif_disabled_desc,
                        "Status and error notifications are currently blocked."
                    ),
                    fixActionLabel = str(R.string.troubleshooting_fix_enable_notif, "Enable Notifications"),
                    fixType = FixActionType.REQUEST_NOTIFICATION_PERMISSION
                )
            )
        }

        // 7. Protected Dialer Storage Check
        val dialerTitle = str(R.string.troubleshooting_check_dialer_title, "Dialer Recording Storage")
        val oemProfile = deviceProfile
        val hasProtectedQuirk = oemProfile.quirks.contains(DeviceQuirk.PROTECTED_APP_DIALER)
        if (hasProtectedQuirk) {
            list.add(
                CompatibilityCheckItem(
                    id = "protected_dialer_check",
                    title = dialerTitle,
                    value = str(R.string.troubleshooting_check_dialer_protected, "Protected Storage Possible"),
                    status = CheckStatus.AMBER,
                    description = str(
                        R.string.troubleshooting_check_dialer_protected_desc,
                        "Stock dialer on ${oemProfile.displayName} may store audio in an isolated app-internal sandbox. Check dialer settings to save to public storage, or share files manually.",
                        oemProfile.displayName
                    ),
                    fixActionLabel = str(R.string.troubleshooting_fix_view_report, "View Compatibility Report"),
                    fixType = FixActionType.VIEW_COMPATIBILITY_REPORT
                )
            )
        } else {
            list.add(
                CompatibilityCheckItem(
                    id = "protected_dialer_check",
                    title = dialerTitle,
                    value = str(R.string.troubleshooting_check_dialer_standard, "Standard Shared Storage"),
                    status = CheckStatus.GREEN,
                    description = str(
                        R.string.troubleshooting_check_dialer_standard_desc,
                        "Recordings are stored in accessible shared folders (e.g. MediaStore or SAF directory)."
                    )
                )
            )
        }

        return list
    }

    private fun buildGoogleSignInCheckItem(
        settings: AppSettings,
        authState: AuthState,
        webClientId: String?,
        clientIdSource: ClientIdSource = ClientIdSource.NONE
    ): CompatibilityCheckItem {
        val hasValidClientId = !webClientId.isNullOrBlank() && GoogleClientIdValidator.isValid(webClientId)
        val isDriveConnected = authState == AuthState.CONNECTED && !settings.googleAccountEmail.isNullOrBlank()
        val playServicesAvailable = if (isDriveConnected) true else playServicesChecker()
        val deviceAccountPresent = if (isDriveConnected) true else deviceAccountChecker()

        val clientIdLabel = when {
            !hasValidClientId -> str(R.string.troubleshooting_signin_missing, "Missing")
            clientIdSource == ClientIdSource.BUILD_DEFAULT ->
                str(R.string.troubleshooting_signin_builtin_valid, "Built-in")
            else -> str(R.string.troubleshooting_signin_valid, "Valid")
        }
        val accountLabel = when (deviceAccountPresent) {
            true -> str(R.string.troubleshooting_signin_account_found, "Found")
            false -> str(R.string.troubleshooting_signin_account_none, "None visible")
            null -> str(R.string.troubleshooting_signin_account_unknown, "Unknown")
        }
        val driveLabel = when {
            isDriveConnected -> str(R.string.troubleshooting_signin_drive_connected, "Connected")
            authState == AuthState.EXPIRED -> str(R.string.troubleshooting_signin_drive_expired, "Expired")
            else -> str(R.string.troubleshooting_signin_drive_disconnected, "Not connected")
        }
        val summary = str(
            R.string.troubleshooting_signin_summary,
            "Client ID: $clientIdLabel • Android account: $accountLabel • Drive: $driveLabel",
            clientIdLabel,
            accountLabel,
            driveLabel
        )
        val signInTitle = str(R.string.troubleshooting_signin_title, "Google sign-in")

        return when {
            !hasValidClientId -> CompatibilityCheckItem(
                id = "google_sign_in_check",
                title = signInTitle,
                value = str(R.string.troubleshooting_signin_client_missing, "Client ID Missing"),
                status = CheckStatus.RED,
                description = str(
                    R.string.troubleshooting_signin_client_missing_desc,
                    "$summary. Configure your Google Web Client ID before signing in.",
                    summary
                ),
                fixActionLabel = str(R.string.troubleshooting_fix_setup_client_id, "Set Up Client ID"),
                fixType = FixActionType.RECONNECT_DRIVE,
                secondaryFixActionLabel = if (deviceAccountPresent == false) {
                    str(R.string.troubleshooting_fix_account_settings, "Account Settings")
                } else null,
                secondaryFixType = if (deviceAccountPresent == false) FixActionType.OPEN_ACCOUNT_SETTINGS else null
            )
            !playServicesAvailable -> CompatibilityCheckItem(
                id = "google_sign_in_check",
                title = signInTitle,
                value = str(R.string.troubleshooting_signin_play_services_missing, "Play Services Required"),
                status = CheckStatus.RED,
                description = str(
                    R.string.troubleshooting_signin_play_services_missing_desc,
                    "$summary. Google Play Services is unavailable or disabled on this device.",
                    summary
                )
            )
            isDriveConnected -> CompatibilityCheckItem(
                id = "google_sign_in_check",
                title = signInTitle,
                value = str(R.string.troubleshooting_signin_ready, "Ready"),
                status = CheckStatus.GREEN,
                description = summary
            )
            deviceAccountPresent == false -> CompatibilityCheckItem(
                id = "google_sign_in_check",
                title = signInTitle,
                value = str(R.string.troubleshooting_signin_account_needed, "Account Needed"),
                status = CheckStatus.AMBER,
                description = str(
                    R.string.troubleshooting_signin_account_needed_desc,
                    "$summary. Ensure a Google account is signed in on this phone, then connect Google Drive.",
                    summary
                ),
                fixActionLabel = str(R.string.troubleshooting_fix_account_settings, "Account Settings"),
                fixType = FixActionType.OPEN_ACCOUNT_SETTINGS,
                secondaryFixActionLabel = str(R.string.troubleshooting_fix_connect_drive, "Connect Drive"),
                secondaryFixType = FixActionType.RECONNECT_DRIVE
            )
            else -> CompatibilityCheckItem(
                id = "google_sign_in_check",
                title = signInTitle,
                value = if (authState == AuthState.EXPIRED) {
                    str(R.string.troubleshooting_signin_reauth_needed, "Re-auth Needed")
                } else {
                    str(R.string.troubleshooting_check_drive_disconnected, "Not Connected")
                },
                status = if (authState == AuthState.EXPIRED) CheckStatus.RED else CheckStatus.AMBER,
                description = summary,
                fixActionLabel = if (authState == AuthState.EXPIRED) {
                    str(R.string.troubleshooting_fix_reconnect_drive, "Reconnect Drive")
                } else {
                    str(R.string.troubleshooting_fix_connect_drive, "Connect Drive")
                },
                fixType = FixActionType.RECONNECT_DRIVE
            )
        }
    }

    private fun resolveEffectiveForceStopAssessment(
        settings: AppSettings,
        activity: BackgroundActivitySummary,
        diagnosticsSnapshot: PipelineDiagnosticsSnapshot,
        isAppBackgroundRestricted: Boolean
    ): ForceStopAssessment {
        val fromDiagnostics = diagnosticsSnapshot.healthSummary.forceStopAssessment
        if (fromDiagnostics.isRecent || fromDiagnostics.status != ForceStopStatus.NONE) {
            return fromDiagnostics
        }
        val summary = diagnosticsSnapshot.healthSummary
        val now = System.currentTimeMillis()
        val lastRun = listOfNotNull(
            activity.lastWorkerRunTimestamp.takeIf { it > 0L },
            summary.lastWorkerRunTimestamp?.takeIf { it > 0L }
        ).maxOrNull()
        return PipelineDiagnosticsRepository.assessForceStop(
            settings = settings,
            processStartAt = now,
            nowMillis = now,
            systemForceStopTimestamp = null,
            triggerWorkStates = listOf(androidx.work.WorkInfo.State.ENQUEUED),
            reconciliationWorkStates = listOf(androidx.work.WorkInfo.State.ENQUEUED),
            lastBackgroundEventTimestamp = lastRun,
            pendingCount = summary.pendingCount,
            oldestPendingDetectedAt = summary.oldestPendingDetectedAt,
            lastWorkerRunTimestamp = lastRun,
            isAppBackgroundRestricted = isAppBackgroundRestricted
        )
    }

    private fun buildBackgroundHealthAlert(
        powerAssessment: BackgroundPowerAssessment,
        profile: DeviceProfile,
        forceStopAssessment: ForceStopAssessment
    ): BackgroundHealthAlertUi? {
        if (powerAssessment.isHealthyForBackground &&
            !forceStopAssessment.isRecent &&
            forceStopAssessment.status == ForceStopStatus.NONE
        ) {
            return null
        }
        val appName = str(R.string.app_name, "Call Vault")
        val summary = when {
            forceStopAssessment.isRecent -> forceStopAssessment.summary
            powerAssessment.isHardRestricted -> "Background activity is restricted in phone Battery settings."
            else -> str(
                R.string.banner_battery_delay_msg,
                "Background limits on this phone may delay $appName uploads. Allow background activity and auto-launch.",
                appName
            )
        }
        return BackgroundHealthAlertUi(
            title = str(
                R.string.troubleshooting_force_stop_banner_title,
                "Background work may be paused or restricted"
            ),
            summary = summary,
            deviceStepsTitle = profile.displayName,
            deviceSteps = profile.batteryGuide.steps,
            forceStopExplanation = str(
                R.string.troubleshooting_force_stop_note,
                "Swiping $appName away from Recent Apps is fine, but tapping \"Force stop\" in Android App Info disables all background work until you open the app again.",
                appName
            ),
            showBatteryFix = !powerAssessment.isBatteryOptimizationExempt,
            showAppInfoFix = powerAssessment.isHardRestricted || forceStopAssessment.isRecent,
            showConfirmOemFix = !powerAssessment.isHealthyForBackground &&
                !powerAssessment.isHardRestricted &&
                powerAssessment.isAggressiveOem,
            resolveForceStopExitTimestamp = if (forceStopAssessment.status == ForceStopStatus.DETECTED_FORCE_STOP) {
                forceStopAssessment.exitTimestamp ?: currentTimeMillisProvider()
            } else {
                null
            }
        )
    }

    private fun str(@StringRes resId: Int, fallback: String, vararg args: Any): String {
        return try {
            if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun plural(@PluralsRes resId: Int, quantity: Int, fallback: String, vararg args: Any): String {
        return try {
            context.resources.getQuantityString(resId, quantity, *args)
        } catch (_: Exception) {
            fallback
        }
    }
}
