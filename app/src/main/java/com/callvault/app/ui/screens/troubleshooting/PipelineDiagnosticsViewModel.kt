package com.callvault.app.ui.screens.troubleshooting

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import com.callvault.app.R
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.data.repository.PipelineDiagnosticsRepository
import com.callvault.app.data.repository.PipelineDiagnosticsSnapshot
import com.callvault.app.domain.diagnostics.DiagnosticNextAction
import com.callvault.app.domain.diagnostics.PipelineHealthSummary
import com.callvault.app.domain.diagnostics.RecordingDiagnosticItem
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.source.FolderAccessManager
import com.callvault.app.worker.RetryScheduler
import com.callvault.app.worker.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PipelineDiagnosticsUiState(
    val healthSummary: PipelineHealthSummary = PipelineHealthSummary(),
    val recordings: List<RecordingDiagnosticItem> = emptyList(),
    val filteredRecordings: List<RecordingDiagnosticItem> = emptyList(),
    val recentEvents: List<PipelineEventEntity> = emptyList(),
    val selectedRecording: RecordingDiagnosticItem? = null,
    val selectedRecordingEvents: List<PipelineEventEntity> = emptyList(),
    val filterOnlyNotUploaded: Boolean = false,
    val maskFilenames: Boolean = true,
    val reportText: String = "",
    val isRefreshing: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PipelineDiagnosticsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val diagnosticsRepository: PipelineDiagnosticsRepository,
    private val uploadRepository: UploadRepository,
    private val settingsRepository: SettingsRepository,
    private val folderAccessManager: FolderAccessManager,
    private val recordingScanner: RecordingScanner,
    private val retryScheduler: RetryScheduler
) : ViewModel() {

    private val _selectedRecordingId = MutableStateFlow<Long?>(null)
    private val _filterOnlyNotUploaded = MutableStateFlow(false)
    private val _isRefreshing = MutableStateFlow(false)
    private val _userMessage = MutableSharedFlow<String>()
    val userMessage: SharedFlow<String> = _userMessage.asSharedFlow()

    private val selectedEventsFlow = _selectedRecordingId.flatMapLatest { recId ->
        if (recId == null) {
            flowOf(emptyList())
        } else {
            diagnosticsRepository.observeEventsForRecording(recId)
        }
    }

    val uiState: StateFlow<PipelineDiagnosticsUiState> = combine(
        diagnosticsRepository.observeDiagnosticsSnapshot(limitRecordings = 50),
        settingsRepository.settings,
        combine(
            _selectedRecordingId,
            selectedEventsFlow,
            _filterOnlyNotUploaded,
            _isRefreshing
        ) { recId, recEvents, onlyNotUploaded, refreshing ->
            SelectionControlsState(recId, recEvents, onlyNotUploaded, refreshing)
        }
    ) { snapshot: PipelineDiagnosticsSnapshot, settings, controls ->
        val filtered = if (controls.onlyNotUploaded) {
            snapshot.recordings.filter { it.uploadStatus != UploadStatus.COMPLETED }
        } else {
            snapshot.recordings
        }
        val selectedItem = controls.selectedRecordingId?.let { id ->
            snapshot.recordings.firstOrNull { it.recordingId == id }
        }
        PipelineDiagnosticsUiState(
            healthSummary = snapshot.healthSummary,
            recordings = snapshot.recordings,
            filteredRecordings = filtered,
            recentEvents = snapshot.recentEvents,
            selectedRecording = selectedItem,
            selectedRecordingEvents = controls.selectedEvents,
            filterOnlyNotUploaded = controls.onlyNotUploaded,
            maskFilenames = settings.maskFilenames,
            reportText = snapshot.reportText,
            isRefreshing = controls.isRefreshing
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = PipelineDiagnosticsUiState()
    )

    fun selectRecording(item: RecordingDiagnosticItem?) {
        _selectedRecordingId.value = item?.recordingId
    }

    fun setFilterOnlyNotUploaded(onlyNotUploaded: Boolean) {
        _filterOnlyNotUploaded.value = onlyNotUploaded
    }

    fun refreshDiagnostics() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                folderAccessManager.verifyCurrentAccess()
                recordingScanner.scanNow()
                val dueCount = recordingScanner.ensureReadyUploadsBackfilledAndCountDue()
                if (dueCount > 0 && settingsRepository.settings.first().backupEnabled) {
                    WorkScheduler.scheduleUploadWork(
                        context = context,
                        settingsRepository = settingsRepository,
                        isExpedited = true
                    )
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun executeAction(item: RecordingDiagnosticItem) {
        viewModelScope.launch {
            when (item.diagnostic.nextAction) {
                DiagnosticNextAction.RETRY_NOW,
                DiagnosticNextAction.FREE_DRIVE_SPACE -> {
                    val uploadId = item.uploadId
                    if (uploadId != null) {
                        uploadRepository.retryUpload(uploadId)
                    } else if (!uploadRepository.retryOrQueueRecording(item.recordingId)) {
                        recordingScanner.enqueueImmediateStabilityCheck(item.recordingId)
                        _userMessage.emit(context.getString(R.string.diagnostics_msg_retry_queued))
                        selectRecording(null)
                        return@launch
                    }
                    WorkScheduler.scheduleUploadWork(
                        context = context,
                        settingsRepository = settingsRepository,
                        isExpedited = true,
                        policy = ExistingWorkPolicy.REPLACE
                    )
                    retryScheduler.scheduleNextWakeup()
                    _userMessage.emit(context.getString(R.string.diagnostics_msg_retry_queued))
                    selectRecording(null)
                }
                DiagnosticNextAction.BACK_UP_SKIPPED -> {
                    uploadRepository.backUpSkippedRecording(item.recordingId)
                    WorkScheduler.scheduleUploadWork(
                        context = context,
                        settingsRepository = settingsRepository,
                        isExpedited = true
                    )
                    _userMessage.emit(context.getString(R.string.diagnostics_msg_retry_queued))
                    selectRecording(null)
                }
                DiagnosticNextAction.TRIGGER_UPLOAD_QUEUE -> {
                    WorkScheduler.scheduleUploadWork(
                        context = context,
                        settingsRepository = settingsRepository,
                        isExpedited = true,
                        policy = ExistingWorkPolicy.APPEND_OR_REPLACE
                    )
                    _userMessage.emit(context.getString(R.string.diagnostics_msg_upload_triggered))
                }
                else -> Unit
            }
        }
    }

    private data class SelectionControlsState(
        val selectedRecordingId: Long?,
        val selectedEvents: List<PipelineEventEntity>,
        val onlyNotUploaded: Boolean,
        val isRefreshing: Boolean
    )
}
