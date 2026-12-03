package com.callvault.app.ui.screens.report

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.callvault.app.R
import com.callvault.app.data.repository.PipelineDiagnosticsRepository
import com.callvault.app.domain.diagnostics.BackgroundPowerAssessment
import com.callvault.app.domain.diagnostics.BackgroundPowerStatus
import com.callvault.app.domain.diagnostics.PipelineDiagnosticReportFormatter
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.profile.DeviceProfile
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.profile.DeviceQuirk
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.domain.source.TestAccessResult
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class CompatibilityReportData(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val device: String,
    val hardware: String,
    val androidVersion: String,
    val sdkInt: Int,
    val securityPatch: String,
    val mediaPermissionGranted: Boolean,
    val notificationsGranted: Boolean,
    val batteryOptimizationExempt: Boolean,
    val folderAccessMechanism: String,
    val folderConfigured: Boolean,
    val folderReadable: Boolean,
    val totalAudioFilesSeen: Int,
    val lastScanTimestamp: Long?,
    val queueCounters: DashboardCounters,
    val activeQuirks: List<DeviceQuirk>,
    val protectedStorageSuspected: Boolean,
    val generatedTimestamp: Long = System.currentTimeMillis(),
    val backgroundActivity: BackgroundActivitySummary = BackgroundActivitySummary(),
    val wifiOnly: Boolean = false,
    val backgroundPowerStatus: BackgroundPowerStatus? = null,
    val isAppBackgroundRestricted: Boolean = false,
    val appStandbyBucket: Int? = null
) {
    val effectivePowerStatus: BackgroundPowerStatus
        get() = backgroundPowerStatus ?: when {
            isAppBackgroundRestricted -> BackgroundPowerStatus.RESTRICTED_BY_OS
            batteryOptimizationExempt -> BackgroundPowerStatus.UNRESTRICTED
            else -> BackgroundPowerStatus.OPTIMIZED_UNEXEMPTED
        }
}

data class CompatibilityReportUiState(
    val reportData: CompatibilityReportData? = null,
    val isLoading: Boolean = false,
    val shareText: String = ""
)

@HiltViewModel
class CompatibilityReportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val folderAccessManager: FolderAccessManager,
    private val uploadRepository: UploadRepository,
    private val deviceProfileManager: DeviceProfileManager,
    private val backgroundActivityRepository: BackgroundActivityRepository
) : ViewModel() {

    private val isRefreshingFlow = MutableStateFlow(false)
    private val accessTestResultFlow = MutableStateFlow<TestAccessResult?>(null)

    init {
        viewModelScope.launch {
            settingsRepository.settings
                .map { it.selectedFolderUri }
                .distinctUntilChanged()
                .collect {
                    runAccessCheck()
                }
        }
    }

    fun refreshReport() {
        viewModelScope.launch {
            runAccessCheck()
        }
    }

    private suspend fun runAccessCheck() {
        isRefreshingFlow.value = true
        try {
            val result = withContext(Dispatchers.IO) {
                folderAccessManager.testCurrentAccess(updateState = false)
            }
            accessTestResultFlow.value = result
        } finally {
            isRefreshingFlow.value = false
        }
    }

    val uiState: StateFlow<CompatibilityReportUiState> = combine(
        settingsRepository.settings,
        uploadRepository.dashboardCounters,
        accessTestResultFlow,
        isRefreshingFlow,
        backgroundActivityRepository.observeLast7Days()
    ) { settings, counters, accessTestResult, refreshing, activity ->
        val mediaPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        val mediaGranted = ContextCompat.checkSelfPermission(context, mediaPerm) == PackageManager.PERMISSION_GRANTED
        val notifGranted = try {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: Exception) {
            true
        }
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryExempt = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
        val appBgRestricted = PipelineDiagnosticsRepository.isAppBackgroundRestricted(context)
        val standbyBucket = BackgroundPowerAssessment.readAppStandbyBucket(context)

        val oemProfile = deviceProfileManager.getProfileForCurrentDevice()
        val powerAssessment = BackgroundPowerAssessment.assessFromDevice(
            isBatteryOptimizationExempt = batteryExempt,
            isAppBackgroundRestricted = appBgRestricted,
            appStandbyBucket = standbyBucket,
            deviceProfile = oemProfile,
            settings = settings,
            lastWorkerRunTimestamp = activity.lastWorkerRunTimestamp
        )
        val uriStr = settings.selectedFolderUri
        val mechanism = when {
            uriStr == null -> "Not Configured"
            uriStr.startsWith("content://") -> "SAF Tree (Storage Access Framework)"
            else -> "MediaStore Relative Path"
        }

        val testResult = accessTestResult
        val totalFound = testResult?.totalFound ?: 0
        val folderReadable = testResult?.isSuccess ?: false

        val hasProtectedQuirk = oemProfile.quirks.contains(DeviceQuirk.PROTECTED_APP_DIALER)
        val protectedSuspected = hasProtectedQuirk || (folderReadable && totalFound == 0 && settings.isFolderSelected)

        val report = CompatibilityReportData(
            manufacturer = Build.MANUFACTURER ?: "Unknown",
            brand = Build.BRAND ?: "Unknown",
            model = Build.MODEL ?: "Unknown",
            device = Build.DEVICE ?: "Unknown",
            hardware = Build.HARDWARE ?: "Unknown",
            androidVersion = Build.VERSION.RELEASE ?: "Unknown",
            sdkInt = Build.VERSION.SDK_INT,
            securityPatch = Build.VERSION.SECURITY_PATCH ?: "N/A",
            mediaPermissionGranted = mediaGranted,
            notificationsGranted = notifGranted,
            batteryOptimizationExempt = batteryExempt,
            folderAccessMechanism = mechanism,
            folderConfigured = !uriStr.isNullOrBlank(),
            folderReadable = folderReadable,
            totalAudioFilesSeen = totalFound,
            lastScanTimestamp = settings.lastScanTimestamp.takeIf { it > 0L },
            queueCounters = counters,
            activeQuirks = oemProfile.quirks,
            protectedStorageSuspected = protectedSuspected,
            backgroundActivity = activity,
            wifiOnly = settings.wifiOnly,
            backgroundPowerStatus = powerAssessment.status,
            isAppBackgroundRestricted = powerAssessment.isHardRestricted,
            appStandbyBucket = standbyBucket
        )

        CompatibilityReportUiState(
            reportData = report,
            isLoading = refreshing && testResult == null,
            shareText = generateMarkdownReport(report, context)
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = CompatibilityReportUiState(isLoading = true)
    )

    fun shareReport(context: Context) {
        val text = uiState.value.shareText
        if (text.isBlank()) return

        val appName = str(context, R.string.app_name, "Call Vault")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(
                Intent.EXTRA_SUBJECT,
                str(
                    context,
                    R.string.report_share_subject,
                    "$appName Compatibility Report (${Build.MANUFACTURER} ${Build.MODEL})",
                    appName,
                    Build.MANUFACTURER,
                    Build.MODEL
                )
            )
            putExtra(Intent.EXTRA_TEXT, text)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val chooser = Intent.createChooser(
            intent,
            str(context, R.string.report_share_chooser_title, "Share Compatibility Report")
        ).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(chooser)
    }

    companion object {
        private fun str(context: Context, resId: Int, fallback: String, vararg args: Any): String {
            return try {
                if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
            } catch (_: Exception) {
                fallback
            }
        }

        fun generateMarkdownReport(data: CompatibilityReportData, context: Context): String {
            val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
            val generatedDate = dateFmt.format(Date(data.generatedTimestamp))
            val appName = str(context, R.string.app_name, "Call Vault")

            return buildString {
                appendLine(str(context, R.string.report_markdown_header, "# $appName Compatibility Report", appName))
                appendLine("Generated: $generatedDate")
                appendLine("Privacy Guarantee: Strict Zero-PII (No filenames, phone numbers, or tokens)")
                appendLine()

                appendLine("## 1. Device Hardware")
                appendLine("- **Manufacturer:** ${data.manufacturer}")
                appendLine("- **Brand:** ${data.brand}")
                appendLine("- **Model:** ${data.model}")
                appendLine("- **Device/Product:** ${data.device}")
                appendLine("- **Hardware/SoC:** ${data.hardware}")
                appendLine()

                appendLine("## 2. Android Platform")
                appendLine("- **Android Release:** Android ${data.androidVersion}")
                appendLine("- **SDK Version:** API ${data.sdkInt}")
                appendLine("- **Security Patch:** ${data.securityPatch}")
                appendLine()

                appendLine("## 3. System Permissions")
                appendLine("- **Audio Media Read Access:** ${if (data.mediaPermissionGranted) "GRANTED" else "DENIED"}")
                appendLine("- **Notifications Permission:** ${if (data.notificationsGranted) "ALLOWED" else "BLOCKED"}")
                val batterySummary = when (data.effectivePowerStatus) {
                    BackgroundPowerStatus.UNRESTRICTED -> "EXEMPT (Unrestricted)"
                    BackgroundPowerStatus.OEM_ALLOWED -> "OEM ALLOWED (Doze Flag Un-exempted)"
                    BackgroundPowerStatus.OPTIMIZED_UNEXEMPTED -> "OPTIMIZED (Not Exempt)"
                    BackgroundPowerStatus.RESTRICTED_BY_OS -> "RESTRICTED BY OS"
                }
                appendLine("- **Battery Optimization:** $batterySummary")
                appendLine("- **OS Background Restricted:** ${if (data.isAppBackgroundRestricted) "YES" else "NO"}")
                appendLine("- **App Standby Bucket:** ${BackgroundPowerAssessment.formatStandbyBucketLabel(data.appStandbyBucket)}")
                appendLine()

                appendLine("## 4. Storage & Recording Folder")
                appendLine("- **Access Mechanism:** ${data.folderAccessMechanism}")
                appendLine("- **Folder Configured:** ${if (data.folderConfigured) "YES" else "NO"}")
                appendLine("- **Directory Readable:** ${if (data.folderReadable) "YES" else "NO"}")
                appendLine("- **Audio Recordings Discovered:** ${data.totalAudioFilesSeen}")
                appendLine("- **Last Folder Scan:** ${PipelineDiagnosticReportFormatter.formatTimestamp(data.lastScanTimestamp)}")
                appendLine()

                val uploadOverValue = if (data.wifiOnly) {
                    str(context, R.string.report_upload_over_wifi_only, "Wi-Fi only")
                } else {
                    str(context, R.string.report_upload_over_mobile_wifi, "Mobile data & Wi-Fi")
                }

                appendLine("## 5. Backup Queue Status")
                appendLine("- **${str(context, R.string.report_label_upload_over, "Upload over")}:** $uploadOverValue")
                appendLine("- **Total Recorded in DB:** ${data.queueCounters.totalRecordings}")
                appendLine("- **Successfully Backed Up:** ${data.queueCounters.uploadedCount}")
                appendLine("- **Pending in Queue:** ${data.queueCounters.pendingCount}")
                appendLine("- **Failed Retries:** ${data.queueCounters.failedCount}")
                appendLine()

                appendLine("## 6. OEM Diagnostics & Quirks")
                if (data.activeQuirks.isEmpty()) {
                    appendLine("- No known high-severity OEM quirks detected for this model.")
                } else {
                    data.activeQuirks.forEach { quirk ->
                        appendLine("- **${quirk.title}:** ${quirk.description}")
                    }
                }
                if (data.protectedStorageSuspected) {
                    appendLine("- **Protected Dialer Alert:** This phone's native dialer may store call audio in an isolated app-internal sandbox not shared with Android MediaStore.")
                }
                appendLine()
                appendLine("## 7. Background Activity (Last 7 Days)")
                appendLine("- **${WorkerRunType.CONTENT_TRIGGER.key}:** ${data.backgroundActivity.totalContentTrigger}")
                appendLine("- **${WorkerRunType.CONTENT_TRIGGER_SKIPPED_UNRELATED.key}:** ${data.backgroundActivity.totalContentTriggerSkippedUnrelated}")
                appendLine("- **${WorkerRunType.RECONCILIATION.key}:** ${data.backgroundActivity.totalReconciliation}")
                appendLine("- **${WorkerRunType.STABILITY_CHECK.key}:** ${data.backgroundActivity.totalStabilityCheck}")
                appendLine("- **${WorkerRunType.UPLOAD.key}:** ${data.backgroundActivity.totalUpload}")
                if (data.backgroundActivity.days.isNotEmpty()) {
                    data.backgroundActivity.days.forEach { day ->
                        appendLine(
                            "- **${day.date}:** contentTrigger=${day.contentTrigger}, " +
                                "contentTriggerSkippedUnrelated=${day.contentTriggerSkippedUnrelated}, " +
                                "reconciliation=${day.reconciliation}, " +
                                "stabilityCheck=${day.stabilityCheck}, " +
                                "upload=${day.upload}"
                        )
                    }
                }
                appendLine()
                appendLine("---")
                appendLine(str(context, R.string.report_markdown_footer, "Generated by $appName Diagnostics.", appName))
            }.let { RedactingLogger.redact(it) }
        }
    }
}
