package com.callvault.app.ui.screens.history

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.TerminalSeparatorType
import androidx.paging.cachedIn
import androidx.paging.insertSeparators
import androidx.paging.map
import com.callvault.app.R
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.repository.PipelineDiagnosticsRepository
import com.callvault.app.domain.diagnostics.PipelineNetworkState
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.usecase.DriveUploadManager
import com.callvault.app.util.RedactingLogger
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import androidx.work.ExistingWorkPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject

enum class HistoryFilter(
    @StringRes val labelResId: Int,
    val label: String,
    val uploadStatus: UploadStatus?
) {
    ALL(R.string.history_filter_all, "All", null),
    COMPLETED(R.string.history_filter_completed, "Completed", UploadStatus.COMPLETED),
    PENDING(R.string.history_filter_pending, "Pending", UploadStatus.WAITING),
    FAILED(R.string.history_filter_failed, "Failed", UploadStatus.FAILED),
    SKIPPED(R.string.history_filter_skipped, "Skipped", null)
}

enum class DateFilterPreset {
    ALL_TIME,
    TODAY,
    LAST_7_DAYS,
    LAST_30_DAYS
}

enum class HistoryNetworkState {
    CONNECTED,
    METERED,
    OFFLINE;

    fun toPipelineNetworkState(): PipelineNetworkState = when (this) {
        CONNECTED -> PipelineNetworkState.CONNECTED
        METERED -> PipelineNetworkState.METERED
        OFFLINE -> PipelineNetworkState.OFFLINE
    }
}

data class HistoryDiagnosticContext(
    val authState: AuthState = AuthState.CONNECTED,
    val folderAccessState: AccessState = AccessState.OK,
    val mediaPermissionGranted: Boolean = true,
    val activeUploadingRecordingId: Long? = null,
    val oldestEligiblePendingRecordingId: Long? = null,
    val settings: AppSettings = AppSettings()
)

data class UndoableIgnore(
    val recordingId: Long,
    val uploadId: String?,
    val message: String
)

sealed interface HistoryListRow {
    val rowKey: String

    data class DateHeader(
        val label: String,
        override val rowKey: String = "header:$label"
    ) : HistoryListRow

    data class Item(
        val model: HistoryItemModel,
        override val rowKey: String = "item:${model.recordingId}"
    ) : HistoryListRow
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HistoryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val uploadRepository: UploadRepository,
    private val settingsRepository: SettingsRepository,
    private val recordingScanner: RecordingScanner,
    private val driveUploadManager: DriveUploadManager,
    private val retryScheduler: RetryScheduler,
    private val diagnosticsRepository: PipelineDiagnosticsRepository?
) : ViewModel() {

    constructor(
        context: Context,
        uploadRepository: UploadRepository,
        settingsRepository: SettingsRepository,
        recordingScanner: RecordingScanner,
        driveUploadManager: DriveUploadManager,
        retryScheduler: RetryScheduler
    ) : this(
        context = context,
        uploadRepository = uploadRepository,
        settingsRepository = settingsRepository,
        recordingScanner = recordingScanner,
        driveUploadManager = driveUploadManager,
        retryScheduler = retryScheduler,
        diagnosticsRepository = null
    )

    private val _selectedFilter = MutableStateFlow(HistoryFilter.ALL)
    val selectedFilter: StateFlow<HistoryFilter> = _selectedFilter.asStateFlow()

    private val _dateRange = MutableStateFlow<Pair<Long?, Long?>>(Pair(null, null))
    val dateRange: StateFlow<Pair<Long?, Long?>> = _dateRange.asStateFlow()

    private val _selectedRecordingId = MutableStateFlow<Long?>(null)
    private val _selectedItemFallback = MutableStateFlow<HistoryItemModel?>(null)

    val selectedItem: StateFlow<HistoryItemModel?> = _selectedRecordingId
        .flatMapLatest { recordingId ->
            if (recordingId == null) {
                flowOf(null)
            } else if (diagnosticsRepository != null) {
                diagnosticsRepository.observeHistoryItem(recordingId)
                    .map { dbItem ->
                        dbItem ?: _selectedItemFallback.value?.takeIf { it.recordingId == recordingId }
                    }
                    .onStart {
                        emit(_selectedItemFallback.value?.takeIf { it.recordingId == recordingId })
                    }
            } else {
                _selectedItemFallback.map { it?.takeIf { item -> item.recordingId == recordingId } }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    val selectedItemEvents: StateFlow<List<PipelineEventEntity>> = _selectedRecordingId
        .flatMapLatest { recordingId ->
            if (recordingId == null || diagnosticsRepository == null) {
                flowOf(emptyList())
            } else {
                diagnosticsRepository.observeEventsForRecording(recordingId)
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _isRetryingAll = MutableStateFlow(false)
    val isRetryingAll: StateFlow<Boolean> = _isRetryingAll.asStateFlow()

    private val _userMessage = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val userMessage: SharedFlow<String> = _userMessage.asSharedFlow()

    private val _undoableIgnore = MutableSharedFlow<UndoableIgnore>(extraBufferCapacity = 8)
    val undoableIgnore: SharedFlow<UndoableIgnore> = _undoableIgnore.asSharedFlow()

    private val _networkState = MutableStateFlow(readCurrentNetworkState())
    val networkState: StateFlow<HistoryNetworkState> = _networkState.asStateFlow()

    private val connectivityManager: ConnectivityManager? = try {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    } catch (_: Exception) {
        null
    }

    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _networkState.value = readCurrentNetworkState()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            _networkState.value = readCurrentNetworkState()
        }

        override fun onLost(network: Network) {
            _networkState.value = readCurrentNetworkState()
        }
    }

    init {
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        } catch (_: Exception) {
            networkCallbackRegistered = false
        }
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

    @VisibleForTesting
    internal fun setNetworkStateForTest(state: HistoryNetworkState) {
        _networkState.value = state
    }

    private fun readCurrentNetworkState(): HistoryNetworkState {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return HistoryNetworkState.CONNECTED
            val network = cm.activeNetwork ?: return HistoryNetworkState.OFFLINE
            val caps = cm.getNetworkCapabilities(network) ?: return HistoryNetworkState.OFFLINE
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                HistoryNetworkState.OFFLINE
            } else if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                HistoryNetworkState.METERED
            } else {
                HistoryNetworkState.CONNECTED
            }
        } catch (_: Exception) {
            HistoryNetworkState.CONNECTED
        }
    }

    private val stabilizedSettingsFlow: Flow<AppSettings> = settingsRepository.settings
        .map { it.withoutBackgroundTelemetry() }
        .distinctUntilChanged()

    val isSettingsLoaded: StateFlow<Boolean> = settingsRepository.settings
        .map { true }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = false
        )

    val settings: StateFlow<AppSettings> = stabilizedSettingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AppSettings()
    )

    val diagnosticContext: StateFlow<HistoryDiagnosticContext> = if (diagnosticsRepository != null) {
        diagnosticsRepository.observeHistoryQueueContext()
            .map { ctx ->
                HistoryDiagnosticContext(
                    authState = ctx.authState,
                    folderAccessState = ctx.folderAccessState,
                    mediaPermissionGranted = ctx.mediaPermissionGranted,
                    activeUploadingRecordingId = ctx.activeUploadingRecordingId,
                    oldestEligiblePendingRecordingId = ctx.oldestEligiblePendingRecordingId,
                    settings = ctx.settings.withoutBackgroundTelemetry()
                )
            }
            .distinctUntilChanged()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = HistoryDiagnosticContext()
            )
    } else {
        stabilizedSettingsFlow.map { currentSettings ->
            HistoryDiagnosticContext(settings = currentSettings)
        }.distinctUntilChanged().stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = HistoryDiagnosticContext()
        )
    }

    val failedCount: StateFlow<Int> = uploadRepository.failedRecordingsCount
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = 0
        )

    val skippedCount: StateFlow<Int> = uploadRepository.skippedCount
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = 0
        )

    private val rawPagedHistory: Flow<PagingData<HistoryItemModel>> = combine(
        _selectedFilter,
        _dateRange
    ) { filter, range ->
        Pair(filter, range)
    }.flatMapLatest { (filter, range) ->
        if (filter == HistoryFilter.SKIPPED) {
            uploadRepository.getPagedSkippedHistory(range.first, range.second)
        } else {
            uploadRepository.getPagedHistory(filter.uploadStatus, range.first, range.second)
        }
    }

    val pagedHistory: Flow<PagingData<HistoryItemModel>> =
        rawPagedHistory.cachedIn(viewModelScope)

    val pagedHistoryRows: Flow<PagingData<HistoryListRow>> =
        rawPagedHistory
            .map { pagingData -> insertDateHeaders(pagingData = pagingData) }
            .cachedIn(viewModelScope)

    fun setFilter(filter: HistoryFilter) {
        _selectedFilter.value = filter
    }

    fun setDateRange(startDate: Long?, endDate: Long?) {
        _dateRange.value = Pair(startDate, endDate)
    }

    fun clearDateRange() {
        _dateRange.value = Pair(null, null)
    }

    fun selectItem(item: HistoryItemModel?) {
        _selectedItemFallback.value = item
        _selectedRecordingId.value = item?.recordingId
    }

    fun refreshHistory() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            RedactingLogger.i("History", "Refreshing recording history via immediate scan")
            _isRefreshing.value = true
            try {
                recordingScanner.scanNow()
                val dueCount = recordingScanner.ensureReadyUploadsBackfilledAndCountDue()
                val currentSettings = settingsRepository.settings.first()
                if (dueCount > 0 && currentSettings.backupEnabled) {
                    if (!currentSettings.isDriveConnected || diagnosticContext.value.authState != AuthState.CONNECTED) {
                        _userMessage.emit(
                            str(
                                R.string.history_msg_refresh_signin,
                                "Reconnect Google Drive to upload new recordings"
                            )
                        )
                    } else {
                        WorkScheduler.scheduleUploadWork(
                            context = context,
                            settingsRepository = settingsRepository,
                            isExpedited = true
                        )
                    }
                }
            } catch (e: Exception) {
                RedactingLogger.e("History", "Error refreshing recording history", e)
                _userMessage.emit(str(R.string.history_msg_refresh_failed, "Could not refresh recordings"))
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun retryUpload(uploadId: String?, recordingId: Long? = null) {
        viewModelScope.launch {
            val currentSelected = selectedItem.value
            if (currentSelected != null &&
                (currentSelected.recordingId == recordingId || (uploadId != null && currentSelected.uploadId == uploadId))
            ) {
                if (currentSelected.uploadStatus == UploadStatus.COMPLETED) {
                    _userMessage.emit(str(R.string.history_msg_already_uploaded, "Upload is already completed"))
                    return@launch
                }
                if (currentSelected.uploadStatus == UploadStatus.UPLOADING) {
                    return@launch
                }
            }
            if (uploadId != null) {
                uploadRepository.retryUpload(uploadId)
                emitQueuedStatusMessage(defaultMsg = str(R.string.history_msg_queued_retry, "Queued for upload retry"))
                if (recordingId == null || _selectedRecordingId.value == recordingId || currentSelected?.uploadId == uploadId) {
                    selectItem(null)
                }
            } else if (recordingId != null) {
                if (currentSelected?.recordingId == recordingId && currentSelected.isDuplicateSkipped) {
                    _userMessage.emit(
                        str(
                            R.string.history_msg_duplicate_skipped,
                            "Already backed up to Drive with identical audio"
                        )
                    )
                    return@launch
                }
                val queued = uploadRepository.retryOrQueueRecording(recordingId)
                if (queued) {
                    emitQueuedStatusMessage(defaultMsg = str(R.string.history_msg_queued_retry, "Queued for upload retry"))
                } else {
                    recordingScanner.enqueueImmediateStabilityCheck(recordingId)
                    _userMessage.emit(str(R.string.history_msg_queued_retry, "Queued for upload retry"))
                }
                if (_selectedRecordingId.value == recordingId) {
                    selectItem(null)
                }
            }
        }
    }

    fun retryAllFailed() {
        if (_isRetryingAll.value) return
        viewModelScope.launch {
            _isRetryingAll.value = true
            try {
                val count = uploadRepository.retryAllFailedUploads()
                if (count > 0) {
                    val enabled = scheduleQueueAndWakeupIfEnabled()
                    if (enabled) {
                        _userMessage.emit(
                            plural(
                                R.plurals.history_msg_queued_failed_count,
                                count,
                                "Queued $count failed recording(s) for retry",
                                count
                            )
                        )
                    } else {
                        _userMessage.emit(
                            str(
                                R.string.history_msg_queued_paused,
                                "Queued; turn on Automatic backup in Settings to upload"
                            )
                        )
                    }
                } else {
                    _userMessage.emit(str(R.string.history_msg_no_failed, "No failed recordings to retry"))
                }
            } finally {
                _isRetryingAll.value = false
            }
        }
    }

    fun ignoreRecording(recordingId: Long, uploadId: String? = null) {
        viewModelScope.launch {
            val isUploading = diagnosticContext.value.activeUploadingRecordingId == recordingId ||
                selectedItem.value?.let { it.recordingId == recordingId && it.uploadStatus == UploadStatus.UPLOADING } == true
            if (isUploading) {
                _userMessage.emit(
                    str(
                        R.string.history_msg_wait_active_upload,
                        "Wait for the active upload to finish before hiding"
                    )
                )
                return@launch
            }
            if (uploadId != null) {
                uploadRepository.ignoreUpload(uploadId)
            } else {
                uploadRepository.ignoreRecording(recordingId)
            }
            _undoableIgnore.emit(
                UndoableIgnore(
                    recordingId,
                    uploadId,
                    str(R.string.history_msg_ignored, "Recording ignored from backup")
                )
            )
            if (_selectedRecordingId.value == recordingId) {
                selectItem(null)
            }
        }
    }

    fun undoIgnore(recordingId: Long) {
        viewModelScope.launch {
            uploadRepository.unignoreRecording(recordingId)
            emitQueuedStatusMessage(
                defaultMsg = str(R.string.history_msg_restored, "Recording restored to backup queue")
            )
        }
    }

    fun backUpSkippedRecording(recordingId: Long) {
        viewModelScope.launch {
            val currentSelected = selectedItem.value
            if (currentSelected?.recordingId == recordingId && currentSelected.isDuplicateSkipped) {
                _userMessage.emit(
                    str(
                        R.string.history_msg_duplicate_skipped,
                        "Already backed up to Drive with identical audio"
                    )
                )
                return@launch
            }
            uploadRepository.backUpSkippedRecording(recordingId)
            emitQueuedStatusMessage(
                defaultMsg = str(R.string.history_msg_queued_backup, "Queued recording for backup")
            )
            if (_selectedRecordingId.value == recordingId) {
                selectItem(null)
            }
        }
    }

    private suspend fun emitQueuedStatusMessage(defaultMsg: String) {
        if (scheduleQueueAndWakeupIfEnabled()) {
            _userMessage.emit(defaultMsg)
        } else {
            _userMessage.emit(
                str(
                    R.string.history_msg_queued_paused,
                    "Queued; turn on Automatic backup in Settings to upload"
                )
            )
        }
    }

    private suspend fun scheduleQueueAndWakeupIfEnabled(): Boolean {
        val currentSettings = settingsRepository.settings.first()
        if (!currentSettings.backupEnabled) {
            return false
        }
        WorkScheduler.scheduleUploadWork(
            context = context,
            settingsRepository = settingsRepository,
            isExpedited = true,
            policy = ExistingWorkPolicy.REPLACE
        )
        retryScheduler.scheduleNextWakeup()
        return true
    }

    private fun AppSettings.withoutBackgroundTelemetry(): AppSettings = copy(
        lastScanTimestamp = 0L,
        lastSeenMaxMediaId = 0L,
        lastUploadRunTimestamp = 0L,
        lastContentTriggerTimestamp = 0L,
        pendingTooLongStallStreak = 0,
        pendingTooLongNotified = false,
        acknowledgedForceStopTimestamp = 0L
    )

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

    companion object {
        private val dateFormatCache = object : ThreadLocal<MutableMap<String, SimpleDateFormat>>() {
            override fun initialValue(): MutableMap<String, SimpleDateFormat> = HashMap(8)
        }

        private fun cachedDateFormat(
            pattern: String,
            locale: Locale = Locale.getDefault(),
            timeZone: TimeZone = TimeZone.getDefault()
        ): SimpleDateFormat {
            val cache = dateFormatCache.get()!!
            val key = "$pattern|${locale.toLanguageTag()}|${timeZone.id}"
            return cache[key] ?: SimpleDateFormat(pattern, locale).apply {
                this.timeZone = timeZone
                cache[key] = this
            }
        }

        fun resolveInitialFilter(rawName: String?): HistoryFilter? {
            val normalized = rawName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return when (normalized.uppercase(Locale.US)) {
                "UPLOADING", "RETRY_PENDING", "DETECTED", "WAITING", "PENDING" -> HistoryFilter.PENDING
                else -> HistoryFilter.entries.firstOrNull {
                    it.name.equals(normalized, ignoreCase = true) ||
                        it.uploadStatus?.name.equals(normalized, ignoreCase = true)
                }
            }
        }

        fun dateRangeForPreset(
            preset: DateFilterPreset,
            nowMillis: Long = System.currentTimeMillis(),
            timeZone: TimeZone = TimeZone.getDefault()
        ): Pair<Long?, Long?> {
            if (preset == DateFilterPreset.ALL_TIME) return null to null
            val startCal = Calendar.getInstance(timeZone).apply {
                timeInMillis = nowMillis
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val endCal = Calendar.getInstance(timeZone).apply {
                timeInMillis = startCal.timeInMillis
                add(Calendar.DAY_OF_YEAR, 1)
                add(Calendar.MILLISECOND, -1)
            }
            when (preset) {
                DateFilterPreset.TODAY -> Unit
                DateFilterPreset.LAST_7_DAYS -> startCal.add(Calendar.DAY_OF_YEAR, -6)
                DateFilterPreset.LAST_30_DAYS -> startCal.add(Calendar.DAY_OF_YEAR, -29)
                DateFilterPreset.ALL_TIME -> Unit
            }
            return startCal.timeInMillis to endCal.timeInMillis
        }

        fun presetForDateRange(
            range: Pair<Long?, Long?>,
            nowMillis: Long = System.currentTimeMillis(),
            timeZone: TimeZone = TimeZone.getDefault()
        ): DateFilterPreset? {
            val start = range.first
            val end = range.second
            if (start == null && end == null) return DateFilterPreset.ALL_TIME
            if (start == null || end == null) return null
            return DateFilterPreset.entries
                .filter { it != DateFilterPreset.ALL_TIME }
                .firstOrNull { preset ->
                    dateRangeForPreset(preset, nowMillis, timeZone) == range
                }
        }

        fun formatFileSize(bytes: Long): String {
            if (bytes <= 0) return "0 B"
            val kb = bytes / 1024.0
            val mb = kb / 1024.0
            val gb = mb / 1024.0
            return when {
                gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
                mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
                kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
                else -> "$bytes B"
            }
        }

        fun insertDateHeaders(
            pagingData: PagingData<HistoryItemModel>,
            nowMillis: Long = System.currentTimeMillis(),
            timeZone: TimeZone = TimeZone.getDefault()
        ): PagingData<HistoryListRow> {
            return pagingData
                .map { HistoryListRow.Item(it) }
                .insertSeparators(terminalSeparatorType = TerminalSeparatorType.SOURCE_COMPLETE) { before, after ->
                    if (after == null) return@insertSeparators null
                    val afterLabel = formatDateHeader(
                        timestamp = after.model.detectedTimestamp,
                        nowMillis = nowMillis,
                        timeZone = timeZone
                    )
                    val beforeLabel = before?.let {
                        formatDateHeader(
                            timestamp = it.model.detectedTimestamp,
                            nowMillis = nowMillis,
                            timeZone = timeZone
                        )
                    }
                    if (beforeLabel != afterLabel) {
                        HistoryListRow.DateHeader(label = afterLabel)
                    } else {
                        null
                    }
                }
        }

        fun formatDateHeader(
            timestamp: Long,
            nowMillis: Long = System.currentTimeMillis(),
            timeZone: TimeZone = TimeZone.getDefault()
        ): String {
            val todayStart = dateRangeForPreset(DateFilterPreset.TODAY, nowMillis, timeZone).first!!
            val yesterdayCal = Calendar.getInstance(timeZone).apply {
                timeInMillis = todayStart
                add(Calendar.DAY_OF_YEAR, -1)
            }
            val yesterdayStart = yesterdayCal.timeInMillis
            return when {
                timestamp >= todayStart -> "Today"
                timestamp >= yesterdayStart -> "Yesterday"
                else -> cachedDateFormat("MMM d, yyyy", timeZone = timeZone).format(Date(timestamp))
            }
        }

        fun formatTimeOnly(timestamp: Long, is24Hour: Boolean = false): String {
            val pattern = if (is24Hour) "HH:mm" else "h:mm a"
            return cachedDateFormat(pattern).format(Date(timestamp))
        }

        fun formatFullDateTime(timestamp: Long, is24Hour: Boolean = false): String {
            val pattern = if (is24Hour) "MMM d, yyyy 'at' HH:mm" else "MMM d, yyyy 'at' h:mm a"
            return cachedDateFormat(pattern).format(Date(timestamp))
        }

        fun formatDateShort(timestamp: Long): String {
            return cachedDateFormat("MMM d").format(Date(timestamp))
        }

        fun formatRetryPendingLine(
            retryCount: Int,
            maxRetries: Int,
            nextRetryAt: Long?,
            nowMillis: Long = System.currentTimeMillis(),
            is24Hour: Boolean = false
        ): String {
            if (retryCount <= 0 || nextRetryAt == null) {
                return "Retry queued for immediate upload"
            }
            val totalRetries = maxOf(maxRetries, retryCount)
            val scheduledTime = formatTimeOnly(nextRetryAt, is24Hour)
            val remainingMs = nextRetryAt - nowMillis
            return if (remainingMs > 0L) {
                val countdown = RetryScheduleConfig.formatCountdownDuration(remainingMs)
                "Retry $retryCount of $totalRetries - next try in $countdown (at $scheduledTime)"
            } else {
                "Retry $retryCount of $totalRetries - ready now (scheduled for $scheduledTime)"
            }
        }

        fun formatFailedSummary(retryCount: Int): String {
            return if (retryCount > 0) {
                "Gave up after $retryCount ${if (retryCount == 1) "retry" else "retries"}"
            } else {
                "Upload failed"
            }
        }

        fun extractFailedReason(errorMessage: String?): String? {
            return RetryScheduleConfig.extractCleanErrorReason(errorMessage)
        }
    }
}
