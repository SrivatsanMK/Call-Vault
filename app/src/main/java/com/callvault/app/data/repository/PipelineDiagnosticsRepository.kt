package com.callvault.app.data.repository

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.callvault.app.BuildConfig
import com.callvault.app.data.local.dao.PendingQueueCandidate
import com.callvault.app.data.local.dao.PipelineEventDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.diagnostics.BackgroundPowerAssessment
import com.callvault.app.domain.diagnostics.ForceStopAssessment
import com.callvault.app.domain.diagnostics.ForceStopStatus
import com.callvault.app.domain.diagnostics.PipelineDiagnosticReportFormatter
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.diagnostics.PipelineHealthSummary
import com.callvault.app.domain.diagnostics.PipelineNetworkState
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.diagnostics.RecordingDiagnosticItem
import com.callvault.app.domain.diagnostics.RecordingDiagnosticReasonResolver
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.util.ProcessStartTracker
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class PipelineDiagnosticsSnapshot(
    val healthSummary: PipelineHealthSummary = PipelineHealthSummary(),
    val recordings: List<RecordingDiagnosticItem> = emptyList(),
    val recentEvents: List<PipelineEventEntity> = emptyList(),
    val reportText: String = ""
)

data class HistoryQueueContext(
    val authState: AuthState = AuthState.CONNECTED,
    val folderAccessState: AccessState = AccessState.OK,
    val mediaPermissionGranted: Boolean = true,
    val activeUploadingRecordingId: Long? = null,
    val oldestEligiblePendingRecordingId: Long? = null,
    val settings: AppSettings = AppSettings()
)

@Singleton
class PipelineDiagnosticsRepository private constructor(
    private val context: Context,
    private val pipelineEventDao: PipelineEventDao,
    private val settingsRepository: SettingsRepository,
    private val googleAuthManager: GoogleAuthManager,
    private val folderAccessManager: FolderAccessManager,
    private val backgroundActivityRepository: BackgroundActivityRepository?,
    private val deviceProfileManager: DeviceProfileManager,
    @Suppress("UNUSED_PARAMETER") internalMarker: Boolean
) : PipelineEventLogger {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        pipelineEventDao: PipelineEventDao,
        settingsRepository: SettingsRepository,
        googleAuthManager: GoogleAuthManager,
        folderAccessManager: FolderAccessManager,
        backgroundActivityRepository: BackgroundActivityRepository,
        deviceProfileManager: DeviceProfileManager
    ) : this(
        context = context,
        pipelineEventDao = pipelineEventDao,
        settingsRepository = settingsRepository,
        googleAuthManager = googleAuthManager,
        folderAccessManager = folderAccessManager,
        backgroundActivityRepository = backgroundActivityRepository,
        deviceProfileManager = deviceProfileManager,
        internalMarker = true
    )

    constructor(
        context: Context,
        pipelineEventDao: PipelineEventDao,
        settingsRepository: SettingsRepository,
        googleAuthManager: GoogleAuthManager,
        folderAccessManager: FolderAccessManager
    ) : this(
        context = context,
        pipelineEventDao = pipelineEventDao,
        settingsRepository = settingsRepository,
        googleAuthManager = googleAuthManager,
        folderAccessManager = folderAccessManager,
        backgroundActivityRepository = null,
        deviceProfileManager = DeviceProfileManager(context),
        internalMarker = true
    )

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal var networkStateProvider: () -> PipelineNetworkState = { readNetworkState(context) }

    @VisibleForTesting
    internal var mediaPermissionProvider: () -> Boolean = { hasMediaPermission(context) }

    @VisibleForTesting
    internal var forceStopEvaluatorOverride: (suspend (AppSettings, Long, Long) -> ForceStopAssessment)? = null

    override suspend fun log(
        stage: PipelineStage,
        result: PipelineResult,
        reasonCode: PipelineReasonCode,
        recordingId: Long?,
        details: String?
    ) {
        val now = currentTimeMillisProvider()
        val event = PipelineEventEntity(
            recordingId = recordingId,
            timestamp = now,
            stage = stage.name,
            result = result.name,
            reasonCode = reasonCode.name,
            details = PipelineEventLogger.sanitizeDetails(details)
        )
        pipelineEventDao.insertAndPrune(
            event = event,
            cutoffTimestamp = now - PipelineEventLogger.RETENTION_MILLIS,
            maxRows = PipelineEventLogger.MAX_EVENTS
        )
    }

    fun observeEventsForRecording(recordingId: Long): Flow<List<PipelineEventEntity>> =
        pipelineEventDao.observeEventsForRecording(recordingId)

    fun observeHistoryItem(recordingId: Long): Flow<HistoryItemModel?> =
        pipelineEventDao.observeRecordingWithUploadById(recordingId)
            .map { it?.toHistoryItemModel() }
            .distinctUntilChanged()

    fun observeHistoryQueueContext(): Flow<HistoryQueueContext> {
        return combine(
            pipelineEventDao.observeActiveUploadingRecordingId().distinctUntilChanged(),
            pipelineEventDao.observePendingQueueCandidates().distinctUntilChanged(),
            settingsRepository.settings,
            googleAuthManager.authState,
            folderAccessManager.accessState
        ) { activeUploadingId, pendingCandidates, settings, authState, accessState ->
            val now = currentTimeMillisProvider()
            HistoryQueueContext(
                authState = authState,
                folderAccessState = accessState,
                mediaPermissionGranted = mediaPermissionProvider(),
                activeUploadingRecordingId = activeUploadingId,
                oldestEligiblePendingRecordingId = computeOldestEligibleCandidateId(
                    candidates = pendingCandidates,
                    nowMillis = now
                ),
                settings = settings
            )
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    fun observeDiagnosticsSnapshot(limitRecordings: Int = 50): Flow<PipelineDiagnosticsSnapshot> {
        val dbFlows = combine(
            pipelineEventDao.observeLatestRecordingsWithUpload(limitRecordings),
            pipelineEventDao.observeRecentEvents(100),
            pipelineEventDao.observePendingCount(),
            pipelineEventDao.observeOldestPendingDetectedAt(),
            combine(
                pipelineEventDao.observeLastTriggerTimestamp(),
                pipelineEventDao.observeLastSuccessfulUploadTimestamp()
            ) { triggerTs, uploadTs -> triggerTs to uploadTs }
        ) { recs, events, pendingCount, oldestPending, (lastTriggerTs, lastSuccessTs) ->
            DbDiagnosticsState(
                recordings = recs,
                events = events,
                pendingCount = pendingCount,
                oldestPendingDetectedAt = oldestPending,
                lastTriggerTs = lastTriggerTs,
                lastSuccessTs = lastSuccessTs
            )
        }

        val configFlows = combine(
            settingsRepository.settings,
            googleAuthManager.authState,
            folderAccessManager.accessState
        ) { settings, authState, accessState ->
            Triple(settings, authState, accessState)
        }

        return combine(dbFlows, configFlows) { dbState, (settings, authState, accessState) ->
            val now = currentTimeMillisProvider()
            val networkState = networkStateProvider()
            val mediaPermGranted = mediaPermissionProvider()
            val notificationsGranted = areNotificationsGranted(context)
            val batteryExempt = isBatteryOptimizationExempt(context)
            val appBgRestricted = isAppBackgroundRestricted(context)
            val standbyBucket = BackgroundPowerAssessment.readAppStandbyBucket(context)
            val lastWorkerRunTs = backgroundActivityRepository?.getLastWorkerRunTimestamp()?.takeIf { it > 0L }

            val effectiveLastTrigger = listOfNotNull(
                dbState.lastTriggerTs?.takeIf { it > 0L },
                settings.lastContentTriggerTimestamp.takeIf { it > 0L }
            ).maxOrNull()

            val effectiveLastWorkerRun = listOfNotNull(
                lastWorkerRunTs,
                dbState.lastTriggerTs?.takeIf { it > 0L }
            ).maxOrNull()

            val powerAssessment = BackgroundPowerAssessment.assessFromDevice(
                isBatteryOptimizationExempt = batteryExempt,
                isAppBackgroundRestricted = appBgRestricted,
                appStandbyBucket = standbyBucket,
                deviceProfile = deviceProfileManager.getProfileForCurrentDevice(),
                settings = settings,
                lastWorkerRunTimestamp = effectiveLastWorkerRun ?: 0L,
                nowMillis = now
            )

            val forceStopAssessment = evaluateForceStop(
                settings = settings,
                processStartAt = ProcessStartTracker.getProcessStartMillis(),
                now = now,
                pendingCount = dbState.pendingCount,
                oldestPendingDetectedAt = dbState.oldestPendingDetectedAt,
                lastWorkerRunTimestamp = lastWorkerRunTs,
                isAppBackgroundRestricted = powerAssessment.isHardRestricted
            )

            val oldestAge = dbState.oldestPendingDetectedAt
                ?.takeIf { dbState.pendingCount > 0 && it > 0L }
                ?.let { (now - it).coerceAtLeast(0L) }

            val healthSummary = PipelineHealthSummary(
                backupEnabled = settings.backupEnabled,
                driveConnected = settings.isDriveConnected,
                authState = authState,
                folderAccessState = accessState,
                folderSelected = settings.isFolderSelected,
                mediaPermissionGranted = mediaPermGranted,
                notificationsGranted = notificationsGranted,
                batteryOptimizationExempt = batteryExempt,
                isAppBackgroundRestricted = powerAssessment.isHardRestricted,
                wifiOnly = settings.wifiOnly,
                pendingCount = dbState.pendingCount,
                oldestPendingDetectedAt = dbState.oldestPendingDetectedAt,
                oldestPendingAgeMillis = oldestAge,
                lastTriggerTimeMillis = effectiveLastTrigger,
                lastSuccessfulUploadTimeMillis = dbState.lastSuccessTs,
                lastWorkerRunTimestamp = effectiveLastWorkerRun,
                forceStopAssessment = forceStopAssessment,
                processStartTimeMillis = ProcessStartTracker.getProcessStartMillis(),
                backgroundPowerStatus = powerAssessment.status,
                appStandbyBucket = standbyBucket
            )

            val diagnosticItems = mapRecordingDiagnostics(
                rows = dbState.recordings,
                events = dbState.events,
                settings = settings,
                authState = authState,
                folderAccessState = accessState,
                mediaPermissionGranted = mediaPermGranted,
                networkState = networkState,
                nowMillis = now
            )

            val report = PipelineDiagnosticReportFormatter.buildReport(
                summary = healthSummary,
                recordings = diagnosticItems,
                events = dbState.events,
                manufacturer = Build.MANUFACTURER ?: "Unknown",
                model = Build.MODEL ?: "Unknown",
                androidRelease = Build.VERSION.RELEASE ?: "Unknown",
                sdkInt = Build.VERSION.SDK_INT,
                appVersionName = BuildConfig.VERSION_NAME,
                nowMillis = now
            )

            PipelineDiagnosticsSnapshot(
                healthSummary = healthSummary,
                recordings = diagnosticItems,
                recentEvents = dbState.events,
                reportText = report
            )
        }.flowOn(Dispatchers.IO)
    }

    suspend fun getQueueBlockingContext(): Pair<Long?, Long?> = withContext(Dispatchers.IO) {
        val now = currentTimeMillisProvider()
        val rows = pipelineEventDao.observeLatestRecordingsWithUpload(200).first()
        computeQueueBlockingIds(rows, now)
    }

    fun mapRecordingDiagnostics(
        rows: List<RecordingWithUpload>,
        events: List<PipelineEventEntity>,
        settings: AppSettings,
        authState: AuthState,
        folderAccessState: AccessState,
        mediaPermissionGranted: Boolean,
        networkState: PipelineNetworkState,
        nowMillis: Long
    ): List<RecordingDiagnosticItem> {
        val (activeUploadingId, oldestEligibleId) = computeQueueBlockingIds(rows, nowMillis)
        val latestEventByRec = events
            .filter { it.recordingId != null }
            .groupBy { it.recordingId!! }
            .mapValues { (_, list) -> list.firstOrNull() }

        val maxRetries = settings.retryScheduleMinutes.size.coerceAtLeast(1)

        return rows.map { row ->
            val rec = row.recording
            val upload = row.upload
            val uploadStatus = upload?.uploadStatus ?: if (rec.fileStatus == FileStatus.READY) {
                UploadStatus.WAITING
            } else {
                UploadStatus.DETECTED
            }
            val retryCount = upload?.retryCount ?: 0
            val nextRetryAt = upload?.nextRetryAt
            val errorMsg = upload?.errorMessage
            val latestEvent = latestEventByRec[rec.recordingId]
            val extension = rec.originalFilename.substringAfterLast('.', rec.fileFormat.ifBlank { "m4a" })
            val masked = "Recording_${rec.recordingId}.$extension"

            val reason = RecordingDiagnosticReasonResolver.resolve(
                recordingId = rec.recordingId,
                detectedTimestamp = rec.detectedTimestamp,
                fileStatus = rec.fileStatus,
                uploadStatus = uploadStatus,
                hasUploadRow = upload != null,
                retryCount = retryCount,
                nextRetryAt = nextRetryAt,
                errorMessage = errorMsg,
                settings = settings,
                authState = authState,
                folderAccessState = folderAccessState,
                mediaPermissionGranted = mediaPermissionGranted,
                networkState = networkState,
                activeUploadingRecordingId = activeUploadingId,
                oldestEligiblePendingRecordingId = oldestEligibleId,
                latestEventReasonCode = latestEvent?.reasonCode,
                latestEventDetails = latestEvent?.details,
                nowMillis = nowMillis
            )

            RecordingDiagnosticItem(
                recordingId = rec.recordingId,
                uploadId = upload?.uploadId,
                originalFilename = rec.originalFilename,
                maskedFilename = masked,
                fileSize = rec.fileSize,
                fileFormat = rec.fileFormat,
                detectedTimestamp = rec.detectedTimestamp,
                fileStatus = rec.fileStatus,
                uploadStatus = uploadStatus,
                hasUploadRow = upload != null,
                retryCount = retryCount,
                maxRetries = maxRetries,
                nextRetryAt = nextRetryAt,
                errorMessage = errorMsg,
                diagnostic = reason
            )
        }
    }

    private suspend fun evaluateForceStop(
        settings: AppSettings,
        processStartAt: Long,
        now: Long,
        pendingCount: Int = 0,
        oldestPendingDetectedAt: Long? = null,
        lastWorkerRunTimestamp: Long? = null,
        isAppBackgroundRestricted: Boolean = false
    ): ForceStopAssessment {
        forceStopEvaluatorOverride?.let { return it.invoke(settings, processStartAt, now) }

        val startupWorkersPreserved = ProcessStartTracker.wereStartupWorkersPreserved()
        val systemForceStopTs = readRecentForceStopExitTimestamp(context, startupWorkersPreserved)
        val (triggerStates, reconciliationStates) = readWorkManagerStates(context)
        val lastBgEventTs = pipelineEventDao.getLastBackgroundActivityTimestamp()

        return assessForceStop(
            settings = settings,
            processStartAt = processStartAt,
            nowMillis = now,
            systemForceStopTimestamp = systemForceStopTs,
            triggerWorkStates = triggerStates,
            reconciliationWorkStates = reconciliationStates,
            lastBackgroundEventTimestamp = lastBgEventTs,
            pendingCount = pendingCount,
            oldestPendingDetectedAt = oldestPendingDetectedAt,
            lastWorkerRunTimestamp = lastWorkerRunTimestamp,
            isAppBackgroundRestricted = isAppBackgroundRestricted,
            startupWorkersPreserved = startupWorkersPreserved,
            acknowledgedForceStopTimestamp = settings.acknowledgedForceStopTimestamp
        )
    }

    private data class DbDiagnosticsState(
        val recordings: List<RecordingWithUpload>,
        val events: List<PipelineEventEntity>,
        val pendingCount: Int,
        val oldestPendingDetectedAt: Long?,
        val lastTriggerTs: Long?,
        val lastSuccessTs: Long?
    )

    companion object {
        private val STALL_GAP_THRESHOLD_MS = TimeUnit.MINUTES.toMillis(90)
        private val PENDING_WITHOUT_WORKER_THRESHOLD_MS = TimeUnit.HOURS.toMillis(2)
        private val RECENT_FORCE_STOP_WINDOW_MS = TimeUnit.HOURS.toMillis(24)

        fun computeOldestEligibleCandidateId(
            candidates: List<PendingQueueCandidate>,
            nowMillis: Long
        ): Long? {
            return candidates
                .asSequence()
                .filter { candidate ->
                    candidate.uploadStatus == UploadStatus.WAITING ||
                        (candidate.uploadStatus == UploadStatus.RETRY_PENDING &&
                            (candidate.nextRetryAt == null || candidate.nextRetryAt <= nowMillis))
                }
                .sortedWith(
                    compareBy<PendingQueueCandidate>(
                        { if (it.retryCount == 0) 0 else 1 },
                        {
                            if (it.retryCount == 0) {
                                it.detectedTimestamp
                            } else {
                                it.nextRetryAt ?: 0L
                            }
                        },
                        { it.detectedTimestamp },
                        { it.recordingId }
                    )
                )
                .firstOrNull()
                ?.recordingId
        }

        fun computeQueueBlockingIds(
            rows: List<RecordingWithUpload>,
            nowMillis: Long
        ): Pair<Long?, Long?> {
            val activeUploadingId = rows.firstOrNull {
                it.recording.fileStatus != FileStatus.IGNORED &&
                    it.upload?.uploadStatus == UploadStatus.UPLOADING
            }?.recording?.recordingId

            val eligibleCandidates = rows.mapNotNull { row ->
                val rec = row.recording
                val upload = row.upload
                if (rec.fileStatus == FileStatus.READY && upload != null) {
                    PendingQueueCandidate(
                        recordingId = rec.recordingId,
                        uploadStatus = upload.uploadStatus,
                        nextRetryAt = upload.nextRetryAt,
                        retryCount = upload.retryCount,
                        uploadEnqueuedAt = upload.uploadEnqueuedAt,
                        readyAt = rec.readyAt,
                        detectedTimestamp = rec.detectedTimestamp
                    )
                } else {
                    null
                }
            }

            return activeUploadingId to computeOldestEligibleCandidateId(eligibleCandidates, nowMillis)
        }

        fun assessForceStop(
            settings: AppSettings,
            processStartAt: Long,
            nowMillis: Long,
            systemForceStopTimestamp: Long?,
            triggerWorkStates: List<WorkInfo.State>,
            reconciliationWorkStates: List<WorkInfo.State>,
            lastBackgroundEventTimestamp: Long?,
            pendingCount: Int = 0,
            oldestPendingDetectedAt: Long? = null,
            lastWorkerRunTimestamp: Long? = null,
            isAppBackgroundRestricted: Boolean = false,
            startupWorkersPreserved: Boolean? = null,
            acknowledgedForceStopTimestamp: Long = settings.acknowledgedForceStopTimestamp
        ): ForceStopAssessment {
            val latestWorkerRun = listOfNotNull(
                lastWorkerRunTimestamp?.takeIf { it > 0L },
                lastBackgroundEventTimestamp?.takeIf { it > 0L }
            ).maxOrNull()

            val unrecoveredExitTs = systemForceStopTimestamp
                ?.takeIf { it > 0L }
                ?.takeIf { nowMillis - it <= RECENT_FORCE_STOP_WINDOW_MS }
                ?.takeIf { startupWorkersPreserved != true }
                ?.takeIf { exitTs -> latestWorkerRun == null || latestWorkerRun <= exitTs }
                ?.takeIf { exitTs -> acknowledgedForceStopTimestamp < exitTs }

            if (unrecoveredExitTs != null) {
                return ForceStopAssessment(
                    status = ForceStopStatus.DETECTED_FORCE_STOP,
                    summary = "Force-stop detected at ${PipelineDiagnosticReportFormatter.formatTimestamp(unrecoveredExitTs)}",
                    exitTimestamp = unrecoveredExitTs,
                    isRecent = true
                )
            }

            if (isAppBackgroundRestricted) {
                return ForceStopAssessment(
                    status = ForceStopStatus.WORKERS_CANCELLED,
                    summary = "Background activity is restricted in phone Battery settings",
                    exitTimestamp = null,
                    isRecent = true
                )
            }

            if (settings.backupEnabled && settings.isDriveConnected && settings.isFolderSelected) {
                val triggerActive = triggerWorkStates.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.RUNNING || it == WorkInfo.State.BLOCKED }
                val reconActive = reconciliationWorkStates.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.RUNNING || it == WorkInfo.State.BLOCKED }
                val triggerCancelled = triggerWorkStates.isNotEmpty() && triggerWorkStates.all { it == WorkInfo.State.CANCELLED || it == WorkInfo.State.FAILED }
                val reconCancelled = reconciliationWorkStates.isNotEmpty() && reconciliationWorkStates.all { it == WorkInfo.State.CANCELLED || it == WorkInfo.State.FAILED }

                if (!triggerActive || !reconActive || triggerCancelled || reconCancelled) {
                    return ForceStopAssessment(
                        status = ForceStopStatus.WORKERS_CANCELLED,
                        summary = "Background WorkManager tasks missing or cancelled",
                        exitTimestamp = null,
                        isRecent = true
                    )
                }

                if (pendingCount > 0 &&
                    oldestPendingDetectedAt != null &&
                    oldestPendingDetectedAt > 0L &&
                    (nowMillis - oldestPendingDetectedAt) > PENDING_WITHOUT_WORKER_THRESHOLD_MS
                ) {
                    if (latestWorkerRun == null || (nowMillis - latestWorkerRun) > PENDING_WITHOUT_WORKER_THRESHOLD_MS) {
                        return ForceStopAssessment(
                            status = ForceStopStatus.SUSPECTED_STALLED,
                            summary = "No WorkManager run for over 2 hours while recordings are pending (restricted or force-stopped)",
                            exitTimestamp = null,
                            isRecent = true
                        )
                    }
                }

                if (pendingCount > 0 &&
                    latestWorkerRun != null &&
                    latestWorkerRun > 0L &&
                    latestWorkerRun <= processStartAt &&
                    processStartAt - latestWorkerRun > STALL_GAP_THRESHOLD_MS
                ) {
                    return ForceStopAssessment(
                        status = ForceStopStatus.SUSPECTED_STALLED,
                        summary = "No background worker activity for ${PipelineDiagnosticReportFormatter.formatDurationAge(processStartAt - latestWorkerRun)} before app start",
                        exitTimestamp = null,
                        isRecent = true
                    )
                }
            }

            return ForceStopAssessment(
                status = ForceStopStatus.NONE,
                summary = "No recent force-stop detected",
                exitTimestamp = null,
                isRecent = false
            )
        }

        internal fun isBenignUserExitDescription(description: String?): Boolean {
            if (description.isNullOrBlank()) return false
            val lower = description.lowercase()
            return lower.contains("remove task") ||
                lower.contains("removetask") ||
                lower.contains("swipe")
        }

        private fun readRecentForceStopExitTimestamp(
            context: Context,
            startupWorkersPreserved: Boolean? = ProcessStartTracker.wereStartupWorkersPreserved()
        ): Long? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            if (startupWorkersPreserved == true) return null
            return try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
                val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                reasons.firstOrNull { info ->
                    info.reason == android.app.ApplicationExitInfo.REASON_USER_REQUESTED &&
                        !isBenignUserExitDescription(info.description)
                }?.timestamp
            } catch (_: Throwable) {
                null
            }
        }

        private fun readWorkManagerStates(context: Context): Pair<List<WorkInfo.State>, List<WorkInfo.State>> {
            return try {
                val wm = WorkManager.getInstance(context)
                val triggers = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_CONTENT_TRIGGER)
                    .get(2, TimeUnit.SECONDS)
                    .map { it.state }
                val recons = wm.getWorkInfosForUniqueWork(WorkScheduler.WORK_NAME_RECONCILIATION)
                    .get(2, TimeUnit.SECONDS)
                    .map { it.state }
                triggers to recons
            } catch (_: Throwable) {
                emptyList<WorkInfo.State>() to emptyList()
            }
        }

        fun readNetworkState(context: Context): PipelineNetworkState {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return PipelineNetworkState.CONNECTED
                val network = cm.activeNetwork ?: return PipelineNetworkState.OFFLINE
                val caps = cm.getNetworkCapabilities(network) ?: return PipelineNetworkState.OFFLINE
                when {
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> PipelineNetworkState.OFFLINE
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> PipelineNetworkState.METERED
                    else -> PipelineNetworkState.CONNECTED
                }
            } catch (_: Throwable) {
                PipelineNetworkState.CONNECTED
            }
        }

        fun hasMediaPermission(context: Context): Boolean {
            val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            return try {
                ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) {
                false
            }
        }

        fun areNotificationsGranted(context: Context): Boolean {
            return try {
                NotificationManagerCompat.from(context).areNotificationsEnabled()
            } catch (_: Throwable) {
                true
            }
        }

        fun isBatteryOptimizationExempt(context: Context): Boolean {
            return try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
            } catch (_: Throwable) {
                false
            }
        }

        fun isAppBackgroundRestricted(context: Context): Boolean {
            return try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                am?.isBackgroundRestricted ?: false
            } catch (_: Throwable) {
                false
            }
        }
    }
}
