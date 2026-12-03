package com.callvault.app.ui.screens.history

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.text.format.DateFormat
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import com.callvault.app.domain.repository.DriveRepository
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.callvault.app.R
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.RecordingDiagnosticReasonResolver
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.BackupStatus
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.source.AccessState
import com.callvault.app.ui.components.CvCard
import com.callvault.app.ui.components.CvTopBar
import com.callvault.app.ui.components.EmptyState
import com.callvault.app.ui.components.ErrorBanner
import com.callvault.app.ui.components.LiquidGlassBackdrop
import com.callvault.app.ui.components.LiquidGlassIconButton
import com.callvault.app.ui.components.PrimaryButton
import com.callvault.app.ui.components.SecondaryButton
import com.callvault.app.ui.components.ShimmerPlaceholder
import com.callvault.app.ui.components.StatusChip
import com.callvault.app.ui.components.rememberShimmerBrush
import com.callvault.app.ui.theme.CallVaultMotion
import com.callvault.app.ui.theme.CallVaultShapes
import com.callvault.app.ui.theme.CallVaultTheme
import com.callvault.app.ui.theme.LocalBackdropHazeState
import com.callvault.app.ui.theme.LocalLiquidGlassBottomPadding
import com.callvault.app.ui.theme.cvFilterChipBorder
import com.callvault.app.util.TimingReportFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(
    modifier: Modifier = Modifier,
    initialFilter: UploadStatus? = null,
    initialHistoryFilter: HistoryFilter? = null,
    viewModel: HistoryViewModel = hiltViewModel()
) {
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val dateRange by viewModel.dateRange.collectAsStateWithLifecycle()
    val selectedItem by viewModel.selectedItem.collectAsStateWithLifecycle()
    val selectedItemEvents by viewModel.selectedItemEvents.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val isRetryingAll by viewModel.isRetryingAll.collectAsStateWithLifecycle()
    val isSettingsLoaded by viewModel.isSettingsLoaded.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val failedCount by viewModel.failedCount.collectAsStateWithLifecycle()
    val skippedCount by viewModel.skippedCount.collectAsStateWithLifecycle()
    val networkState by viewModel.networkState.collectAsStateWithLifecycle()
    val diagnosticContext by viewModel.diagnosticContext.collectAsStateWithLifecycle()

    val pagedRows = viewModel.pagedHistoryRows.collectAsLazyPagingItems()
    val snackbarHostState = remember { SnackbarHostState() }
    val haptic = LocalHapticFeedback.current

    var showDateRangeDialog by remember { mutableStateOf(false) }
    var appliedInitialFilterKey by rememberSaveable { mutableStateOf<String?>(null) }

    // User message collector (dismisses stale snackbar before showing next)
    LaunchedEffect(Unit) {
        viewModel.userMessage.collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    // Undoable ignore action collector
    val undoActionLabel = stringResource(R.string.history_action_undo)
    LaunchedEffect(Unit) {
        viewModel.undoableIgnore.collect { action ->
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = action.message,
                actionLabel = undoActionLabel,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                viewModel.undoIgnore(action.recordingId)
            }
        }
    }

    val effectiveInitialFilter = initialHistoryFilter ?: initialFilter?.let { status ->
        HistoryViewModel.resolveInitialFilter(status.name)
    }
    LaunchedEffect(effectiveInitialFilter) {
        val key = effectiveInitialFilter?.name
        if (effectiveInitialFilter != null && appliedInitialFilterKey != key) {
            appliedInitialFilterKey = key
            viewModel.setFilter(effectiveInitialFilter)
        }
    }

    HistoryRowsContent(
        pagedRows = pagedRows,
        selectedFilter = selectedFilter,
        dateRange = dateRange,
        selectedItem = selectedItem,
        isRefreshing = isRefreshing,
        maskFilenames = settings.maskFilenames,
        failedCount = failedCount,
        skippedCount = skippedCount,
        showDateRangeDialog = showDateRangeDialog,
        snackbarHostState = snackbarHostState,
        onRefresh = { viewModel.refreshHistory() },
        onSelectFilter = { filter ->
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            viewModel.setFilter(filter)
        },
        onShowDateRangeDialog = { showDateRangeDialog = it },
        onSelectDateRange = { start, end ->
            viewModel.setDateRange(start, end)
            showDateRangeDialog = false
        },
        onClearDateRange = { viewModel.clearDateRange() },
        onRetryAllFailed = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.retryAllFailed()
        },
        onSelectItem = { viewModel.selectItem(it) },
        onRetryItem = { item ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            if (item.fileStatus == FileStatus.IGNORED) {
                viewModel.backUpSkippedRecording(item.recordingId)
            } else {
                viewModel.retryUpload(item.uploadId, item.recordingId)
            }
        },
        onIgnoreItem = { item ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.ignoreRecording(item.recordingId, item.uploadId)
        },
        onBackUpSkipped = { recordingId ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.backUpSkippedRecording(recordingId)
        },
        modifier = modifier,
        wifiOnly = settings.wifiOnly,
        backupEnabled = settings.backupEnabled,
        maxRetries = settings.retryScheduleMinutes.size.coerceAtLeast(1),
        networkState = networkState,
        diagnosticContext = diagnosticContext,
        driveFolderId = settings.driveFolderId,
        isRetryingAll = isRetryingAll,
        selectedItemEvents = selectedItemEvents,
        isSettingsLoaded = isSettingsLoaded
    )
}

@Composable
fun HistoryRowsContent(
    pagedRows: androidx.paging.compose.LazyPagingItems<HistoryListRow>,
    selectedFilter: HistoryFilter,
    dateRange: Pair<Long?, Long?>,
    selectedItem: HistoryItemModel?,
    isRefreshing: Boolean,
    maskFilenames: Boolean,
    failedCount: Int,
    skippedCount: Int,
    showDateRangeDialog: Boolean,
    snackbarHostState: SnackbarHostState,
    onRefresh: () -> Unit,
    onSelectFilter: (HistoryFilter) -> Unit,
    onShowDateRangeDialog: (Boolean) -> Unit,
    onSelectDateRange: (Long?, Long?) -> Unit,
    onClearDateRange: () -> Unit,
    onRetryAllFailed: () -> Unit,
    onSelectItem: (HistoryItemModel?) -> Unit,
    onRetryItem: (HistoryItemModel) -> Unit,
    onIgnoreItem: (HistoryItemModel) -> Unit,
    onBackUpSkipped: (Long) -> Unit,
    modifier: Modifier = Modifier,
    wifiOnly: Boolean = false,
    backupEnabled: Boolean = true,
    maxRetries: Int = RetryScheduleConfig.MAX_ENTRIES,
    networkState: HistoryNetworkState = HistoryNetworkState.CONNECTED,
    diagnosticContext: HistoryDiagnosticContext? = null,
    driveFolderId: String? = null,
    isRetryingAll: Boolean = false,
    selectedItemEvents: List<PipelineEventEntity> = emptyList(),
    isSettingsLoaded: Boolean = true
) {
    HistoryListScaffold(
        selectedFilter = selectedFilter,
        dateRange = dateRange,
        selectedItem = selectedItem,
        isRefreshing = isRefreshing,
        maskFilenames = maskFilenames,
        failedCount = failedCount,
        skippedCount = skippedCount,
        showDateRangeDialog = showDateRangeDialog,
        snackbarHostState = snackbarHostState,
        itemCount = pagedRows.itemCount,
        refreshState = pagedRows.loadState.refresh,
        appendState = pagedRows.loadState.append,
        onRetryPaging = { pagedRows.retry() },
        onRefresh = onRefresh,
        onSelectFilter = onSelectFilter,
        onShowDateRangeDialog = onShowDateRangeDialog,
        onSelectDateRange = onSelectDateRange,
        onClearDateRange = onClearDateRange,
        onRetryAllFailed = onRetryAllFailed,
        onSelectItem = onSelectItem,
        onRetryItem = onRetryItem,
        onIgnoreItem = onIgnoreItem,
        onBackUpSkipped = onBackUpSkipped,
        modifier = modifier,
        wifiOnly = wifiOnly,
        backupEnabled = backupEnabled,
        maxRetries = maxRetries,
        networkState = networkState,
        diagnosticContext = diagnosticContext,
        driveFolderId = driveFolderId,
        isRetryingAll = isRetryingAll,
        selectedItemEvents = selectedItemEvents,
        isSettingsLoaded = isSettingsLoaded
    ) {
        items(
            count = pagedRows.itemCount,
            key = pagedRows.itemKey { it.rowKey },
            contentType = { index ->
                when (pagedRows.peek(index)) {
                    is HistoryListRow.DateHeader -> "date_header"
                    is HistoryListRow.Item -> "history_item"
                    null -> "placeholder"
                }
            }
        ) { index ->
            val animModifier = Modifier.animateItem(
                fadeInSpec = CallVaultMotion.listItemFadeInSpec,
                placementSpec = CallVaultMotion.listItemPlacementSpec,
                fadeOutSpec = CallVaultMotion.listItemFadeOutSpec
            )
            when (val row = pagedRows[index]) {
                is HistoryListRow.DateHeader -> {
                    HistoryDateHeaderRow(
                        label = row.label,
                        isFirst = index == 0,
                        modifier = animModifier
                    )
                }
                is HistoryListRow.Item -> {
                    val item = row.model
                    SwipeableHistoryItemCard(
                        item = item,
                        maskFilenames = maskFilenames,
                        onClick = { onSelectItem(item) },
                        onRetry = { onRetryItem(item) },
                        onIgnore = { onIgnoreItem(item) },
                        onBackUpThisOne = if (item.fileStatus == FileStatus.IGNORED && !item.isDuplicateSkipped) {
                            { onBackUpSkipped(item.recordingId) }
                        } else {
                            null
                        },
                        wifiOnly = wifiOnly,
                        backupEnabled = backupEnabled,
                        maxRetries = maxRetries,
                        networkState = networkState,
                        diagnosticContext = diagnosticContext,
                        modifier = animModifier
                    )
                }
                null -> Unit
            }
        }
    }
}

@Composable
fun HistoryContent(
    pagedItems: androidx.paging.compose.LazyPagingItems<HistoryItemModel>,
    selectedFilter: HistoryFilter,
    dateRange: Pair<Long?, Long?>,
    selectedItem: HistoryItemModel?,
    isRefreshing: Boolean,
    maskFilenames: Boolean,
    failedCount: Int,
    skippedCount: Int,
    showDateRangeDialog: Boolean,
    snackbarHostState: SnackbarHostState,
    onRefresh: () -> Unit,
    onSelectFilter: (HistoryFilter) -> Unit,
    onShowDateRangeDialog: (Boolean) -> Unit,
    onSelectDateRange: (Long?, Long?) -> Unit,
    onClearDateRange: () -> Unit,
    onRetryAllFailed: () -> Unit,
    onSelectItem: (HistoryItemModel?) -> Unit,
    onRetryItem: (HistoryItemModel) -> Unit,
    onIgnoreItem: (HistoryItemModel) -> Unit,
    onBackUpSkipped: (Long) -> Unit,
    modifier: Modifier = Modifier,
    wifiOnly: Boolean = false,
    backupEnabled: Boolean = true,
    maxRetries: Int = RetryScheduleConfig.MAX_ENTRIES,
    networkState: HistoryNetworkState = HistoryNetworkState.CONNECTED,
    diagnosticContext: HistoryDiagnosticContext? = null,
    driveFolderId: String? = null,
    isRetryingAll: Boolean = false,
    selectedItemEvents: List<PipelineEventEntity> = emptyList(),
    isSettingsLoaded: Boolean = true
) {
    val sectionHeaderNowMs = remember(selectedFilter, dateRange, pagedItems.itemCount) {
        System.currentTimeMillis()
    }
    HistoryListScaffold(
        selectedFilter = selectedFilter,
        dateRange = dateRange,
        selectedItem = selectedItem,
        isRefreshing = isRefreshing,
        maskFilenames = maskFilenames,
        failedCount = failedCount,
        skippedCount = skippedCount,
        showDateRangeDialog = showDateRangeDialog,
        snackbarHostState = snackbarHostState,
        itemCount = pagedItems.itemCount,
        refreshState = pagedItems.loadState.refresh,
        appendState = pagedItems.loadState.append,
        onRetryPaging = { pagedItems.retry() },
        onRefresh = onRefresh,
        onSelectFilter = onSelectFilter,
        onShowDateRangeDialog = onShowDateRangeDialog,
        onSelectDateRange = onSelectDateRange,
        onClearDateRange = onClearDateRange,
        onRetryAllFailed = onRetryAllFailed,
        onSelectItem = onSelectItem,
        onRetryItem = onRetryItem,
        onIgnoreItem = onIgnoreItem,
        onBackUpSkipped = onBackUpSkipped,
        modifier = modifier,
        wifiOnly = wifiOnly,
        backupEnabled = backupEnabled,
        maxRetries = maxRetries,
        networkState = networkState,
        diagnosticContext = diagnosticContext,
        driveFolderId = driveFolderId,
        isRetryingAll = isRetryingAll,
        selectedItemEvents = selectedItemEvents,
        isSettingsLoaded = isSettingsLoaded
    ) {
        items(
            count = pagedItems.itemCount,
            key = pagedItems.itemKey { it.recordingId }
        ) { index ->
            val item = pagedItems[index]
            if (item != null) {
                val prevItem = if (index > 0) pagedItems.peek(index - 1) else null
                val headerLabel = HistoryViewModel.formatDateHeader(
                    timestamp = item.detectedTimestamp,
                    nowMillis = sectionHeaderNowMs
                )
                val prevHeaderLabel = prevItem?.let {
                    HistoryViewModel.formatDateHeader(
                        timestamp = it.detectedTimestamp,
                        nowMillis = sectionHeaderNowMs
                    )
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                    modifier = Modifier.animateItem(
                        fadeInSpec = CallVaultMotion.listItemFadeInSpec,
                        placementSpec = CallVaultMotion.listItemPlacementSpec,
                        fadeOutSpec = CallVaultMotion.listItemFadeOutSpec
                    )
                ) {
                    if (headerLabel != prevHeaderLabel) {
                        HistoryDateHeaderRow(
                            label = headerLabel,
                            isFirst = index == 0
                        )
                    }
                    SwipeableHistoryItemCard(
                        item = item,
                        maskFilenames = maskFilenames,
                        onClick = { onSelectItem(item) },
                        onRetry = { onRetryItem(item) },
                        onIgnore = { onIgnoreItem(item) },
                        onBackUpThisOne = if (item.fileStatus == FileStatus.IGNORED && !item.isDuplicateSkipped) {
                            { onBackUpSkipped(item.recordingId) }
                        } else {
                            null
                        },
                        wifiOnly = wifiOnly,
                        backupEnabled = backupEnabled,
                        maxRetries = maxRetries,
                        networkState = networkState,
                        diagnosticContext = diagnosticContext
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryDateHeaderRow(
    label: String,
    isFirst: Boolean,
    modifier: Modifier = Modifier
) {
    Text(
        text = label,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .padding(
                top = if (isFirst) 2.dp else CallVaultTheme.spacing.sm,
                bottom = 2.dp
            )
            .semantics { heading() }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun HistoryListScaffold(
    selectedFilter: HistoryFilter,
    dateRange: Pair<Long?, Long?>,
    selectedItem: HistoryItemModel?,
    isRefreshing: Boolean,
    maskFilenames: Boolean,
    failedCount: Int,
    skippedCount: Int,
    showDateRangeDialog: Boolean,
    snackbarHostState: SnackbarHostState,
    itemCount: Int,
    refreshState: LoadState,
    appendState: LoadState,
    onRetryPaging: () -> Unit,
    onRefresh: () -> Unit,
    onSelectFilter: (HistoryFilter) -> Unit,
    onShowDateRangeDialog: (Boolean) -> Unit,
    onSelectDateRange: (Long?, Long?) -> Unit,
    onClearDateRange: () -> Unit,
    onRetryAllFailed: () -> Unit,
    onSelectItem: (HistoryItemModel?) -> Unit,
    onRetryItem: (HistoryItemModel) -> Unit,
    onIgnoreItem: (HistoryItemModel) -> Unit,
    onBackUpSkipped: (Long) -> Unit,
    modifier: Modifier = Modifier,
    wifiOnly: Boolean = false,
    backupEnabled: Boolean = true,
    maxRetries: Int = RetryScheduleConfig.MAX_ENTRIES,
    networkState: HistoryNetworkState = HistoryNetworkState.CONNECTED,
    diagnosticContext: HistoryDiagnosticContext? = null,
    driveFolderId: String? = null,
    isRetryingAll: Boolean = false,
    selectedItemEvents: List<PipelineEventEntity> = emptyList(),
    isSettingsLoaded: Boolean = true,
    listItemsContent: LazyListScope.() -> Unit
) {
    val glass = CallVaultTheme.liquidGlass
    val backdropHaze = LocalBackdropHazeState.current
    val bottomDockPadding = LocalLiquidGlassBottomPadding.current
    val listState = rememberLazyListState()
    val queryKey = "${selectedFilter.name}:${dateRange.first}:${dateRange.second}"
    var previousQueryKey by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(queryKey) {
        if (previousQueryKey != null && previousQueryKey != queryKey) {
            listState.scrollToItem(0)
        }
        previousQueryKey = queryKey
    }

    val blockingError = if (itemCount == 0) refreshState as? LoadState.Error else null
    val isWaitingForInitialContent = itemCount == 0 &&
        (refreshState is LoadState.Loading || !isSettingsLoaded)
    val showEmptyState = itemCount == 0 && blockingError == null && !isWaitingForInitialContent
    var showDelayedSkeleton by remember { mutableStateOf(false) }
    LaunchedEffect(isWaitingForInitialContent) {
        if (isWaitingForInitialContent) {
            delay(120L)
            showDelayedSkeleton = true
        } else {
            showDelayedSkeleton = false
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (backdropHaze == null) {
            LiquidGlassBackdrop(modifier = Modifier.fillMaxSize())
        }
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                val dateFilterDesc = stringResource(R.string.history_filter_date_cd)
                val retryAllDesc = pluralStringResource(R.plurals.history_retry_all_cd, failedCount, failedCount)
                CvTopBar(
                    title = stringResource(R.string.history_title),
                    actions = {
                        LiquidGlassIconButton(
                            onClick = { onShowDateRangeDialog(true) },
                            tint = if (dateRange.first != null || dateRange.second != null)
                                MaterialTheme.colorScheme.primary
                            else
                                MaterialTheme.colorScheme.onSurface,
                            borderTint = if (dateRange.first != null || dateRange.second != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                null
                            },
                            modifier = Modifier.semantics {
                                contentDescription = dateFilterDesc
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.CalendarToday,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        if (failedCount > 0) {
                            LiquidGlassIconButton(
                                onClick = onRetryAllFailed,
                                enabled = !isRetryingAll,
                                tint = MaterialTheme.colorScheme.error,
                                borderTint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics {
                                    contentDescription = retryAllDesc
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                )
            },
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.padding(bottom = bottomDockPadding)
                )
            },
            modifier = Modifier.fillMaxSize()
        ) { innerPadding ->
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding())
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = CallVaultTheme.spacing.default,
                        end = CallVaultTheme.spacing.default,
                        top = CallVaultTheme.spacing.xs,
                        bottom = bottomDockPadding + CallVaultTheme.spacing.xxl
                    ),
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)
                ) {
                    // Filter Chips Row
                    item(key = "filter_chips") {
                        val visibleFilters = HistoryFilter.entries.filter {
                            it != HistoryFilter.SKIPPED || skippedCount > 0 || selectedFilter == HistoryFilter.SKIPPED
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs)
                        ) {
                            visibleFilters.forEach { filter ->
                                val isSelected = selectedFilter == filter
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { onSelectFilter(filter) },
                                    shape = CircleShape,
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = if (isSelected) {
                                            glass.specularTopLeft.copy(alpha = if (glass.isDark) 0.45f else 0.92f)
                                        } else {
                                            glass.dividerColor
                                        }
                                    ),
                                    label = {
                                        Text(
                                            text = stringResource(filter.labelResId),
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = glass.glassWell,
                                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        selectedContainerColor = if (glass.isDark) {
                                            Color(0x528C9EFF)
                                        } else {
                                            Color(0xF0FFFFFF)
                                        },
                                        selectedLabelColor = MaterialTheme.colorScheme.primary
                                    )
                                )
                            }
                        }
                    }

                    // Active Date Range Dismissible Chip
                    if (dateRange.first != null) {
                        item(key = "date_filter_chip") {
                            ActiveDateFilterChip(
                                dateRange = dateRange,
                                onEdit = { onShowDateRangeDialog(true) },
                                onDismiss = onClearDateRange
                            )
                        }
                    }

                    when {
                        blockingError != null -> {
                            item(key = "load_error") {
                                ErrorBanner(
                                    title = stringResource(R.string.history_load_error_title),
                                    message = blockingError.error.localizedMessage
                                        ?: stringResource(R.string.history_load_error_fallback),
                                    onRetry = onRetryPaging
                                )
                            }
                        }
                        isWaitingForInitialContent -> {
                            if (showDelayedSkeleton) {
                                item(key = "loading_skeleton") {
                                    HistoryLoadingSkeleton()
                                }
                            }
                        }
                        else -> {
                            // Keep items() unconditionally registered so 1 -> 0 transitions finish exiting smoothly
                            listItemsContent()

                            if (showEmptyState) {
                                item(key = "empty_state") {
                                    EmptyState(
                                        title = when (selectedFilter) {
                                            HistoryFilter.COMPLETED -> stringResource(R.string.history_empty_completed)
                                            HistoryFilter.PENDING -> stringResource(R.string.history_empty_pending)
                                            HistoryFilter.FAILED -> stringResource(R.string.history_empty_failed)
                                            HistoryFilter.SKIPPED -> stringResource(R.string.history_empty_skipped)
                                            HistoryFilter.ALL -> stringResource(R.string.history_empty_all)
                                        },
                                        body = stringResource(R.string.history_empty_hint),
                                        icon = Icons.Default.Audiotrack,
                                        modifier = Modifier.animateItem(
                                            fadeInSpec = CallVaultMotion.emptyStateFadeInSpec,
                                            placementSpec = CallVaultMotion.listItemPlacementSpec,
                                            fadeOutSpec = CallVaultMotion.listItemFadeOutSpec
                                        )
                                    )
                                }
                            } else {
                                when (appendState) {
                                    is LoadState.Loading -> {
                                        item(key = "append_loading") {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = CallVaultTheme.spacing.md)
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(24.dp),
                                                    strokeWidth = 2.5.dp
                                                )
                                            }
                                        }
                                    }
                                    is LoadState.Error -> {
                                        item(key = "append_error") {
                                            CvCard(
                                                enableHaze = false,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.history_load_more_error),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    SecondaryButton(
                                                        text = stringResource(R.string.history_load_more_retry),
                                                        onClick = onRetryPaging,
                                                        fullWidth = false
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    is LoadState.NotLoading -> Unit
                                }
                            }
                        }
                    }

                    item(key = "bottom_spacer") {
                        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xl))
                    }
                }
            }
        }
    }

    // Detail Modal Bottom Sheet
    selectedItem?.let { item ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sheetScope = rememberCoroutineScope()
        val dismissSheet: () -> Unit = {
            sheetScope.launch {
                try {
                    if (sheetState.isVisible) {
                        sheetState.hide()
                    }
                } finally {
                    onSelectItem(null)
                }
            }
        }
        ModalBottomSheet(
            onDismissRequest = { onSelectItem(null) },
            sheetState = sheetState,
            shape = CallVaultShapes.extraLarge,
            containerColor = if (glass.isDark) Color(0xEB1A2236) else Color(0xF2F4F7FF),
            scrimColor = if (glass.isDark) Color(0x88040814) else Color(0x380F172A)
        ) {
            HistoryDetailBottomSheet(
                item = item,
                maskFilenames = maskFilenames,
                onRetry = { onRetryItem(item) },
                onIgnore = { onIgnoreItem(item) },
                onBackUpThisOne = { onBackUpSkipped(item.recordingId) },
                onDismiss = dismissSheet,
                wifiOnly = wifiOnly,
                backupEnabled = backupEnabled,
                maxRetries = maxRetries,
                networkState = networkState,
                diagnosticContext = diagnosticContext,
                driveFolderId = driveFolderId,
                latestEvents = selectedItemEvents
            )
        }
    }

    // Date Range Picker Dialog
    if (showDateRangeDialog) {
        DateRangeFilterDialog(
            currentRange = dateRange,
            onSelectRange = onSelectDateRange,
            onDismiss = { onShowDateRangeDialog(false) }
        )
    }
}

@Composable
fun ActiveDateFilterChip(
    dateRange: Pair<Long?, Long?>,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    nowMillis: Long = System.currentTimeMillis()
) {
    val clearDateDesc = stringResource(R.string.history_clear_date_cd)
    val start = dateRange.first ?: return
    val end = dateRange.second ?: nowMillis
    val label = when (HistoryViewModel.presetForDateRange(dateRange, nowMillis)) {
        DateFilterPreset.TODAY -> stringResource(R.string.history_date_today)
        DateFilterPreset.LAST_7_DAYS -> stringResource(R.string.history_date_7d)
        DateFilterPreset.LAST_30_DAYS -> stringResource(R.string.history_date_30d)
        else -> "${HistoryViewModel.formatDateShort(start)} – ${HistoryViewModel.formatDateShort(end)}"
    }
    InputChip(
        selected = true,
        onClick = onEdit,
        shape = CircleShape,
        colors = InputChipDefaults.inputChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
        ),
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.CalendarToday,
                contentDescription = null,
                modifier = Modifier.size(InputChipDefaults.IconSize)
            )
        },
        label = {
            Text(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        trailingIcon = {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { contentDescription = clearDateDesc }
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        },
        modifier = modifier
    )
}

data class HistoryStatusPresentation(
    val badgeStatus: BackupStatus,
    val label: String
)

@Composable
fun HistoryStatusPresentation.localizedLabel(): String {
    return when (label) {
        "Skipped" -> stringResource(R.string.status_skipped)
        "Checking" -> stringResource(R.string.status_checking)
        "Recording in progress" -> stringResource(R.string.status_recording_in_progress)
        "Waiting" -> stringResource(R.string.status_waiting)
        "Uploading" -> stringResource(R.string.status_uploading)
        "Completed" -> stringResource(R.string.status_completed)
        "Failed" -> stringResource(R.string.status_failed)
        "Retry Pending" -> stringResource(R.string.status_retry_pending)
        else -> label
    }
}

fun HistoryItemModel.isActivelyRecording(nowMillis: Long): Boolean =
    fileStatus == FileStatus.STABILIZING &&
        !hasUploadRow &&
        lastChangedAt != null &&
        (nowMillis - lastChangedAt) in 0L..com.callvault.app.domain.scanner.StabilityChecker.STILL_RECORDING_WINDOW_MS

fun resolveHistoryStatusPresentation(item: HistoryItemModel): HistoryStatusPresentation =
    resolveHistoryStatusPresentation(
        fileStatus = item.fileStatus,
        uploadStatus = item.uploadStatus,
        hasUploadRow = item.hasUploadRow
    )

fun resolveHistoryStatusPresentation(
    item: HistoryItemModel,
    nowMillis: Long
): HistoryStatusPresentation {
    if (item.isActivelyRecording(nowMillis)) {
        return HistoryStatusPresentation(
            badgeStatus = BackupStatus.DETECTED,
            label = "Recording in progress"
        )
    }
    return resolveHistoryStatusPresentation(item)
}

fun resolveHistoryStatusPresentation(
    fileStatus: FileStatus,
    uploadStatus: UploadStatus,
    hasUploadRow: Boolean
): HistoryStatusPresentation {
    if (fileStatus == FileStatus.IGNORED) {
        return HistoryStatusPresentation(
            badgeStatus = BackupStatus.DETECTED,
            label = "Skipped"
        )
    }
    if (!hasUploadRow) {
        return when (fileStatus) {
            FileStatus.READY -> HistoryStatusPresentation(
                badgeStatus = BackupStatus.WAITING,
                label = "Waiting"
            )
            FileStatus.STABILIZING,
            FileStatus.DETECTED -> HistoryStatusPresentation(
                badgeStatus = BackupStatus.DETECTED,
                label = "Checking"
            )
            FileStatus.IGNORED -> HistoryStatusPresentation(
                badgeStatus = BackupStatus.DETECTED,
                label = "Skipped"
            )
        }
    }
    return when (uploadStatus) {
        UploadStatus.DETECTED -> if (fileStatus == FileStatus.STABILIZING || fileStatus == FileStatus.DETECTED) {
            HistoryStatusPresentation(BackupStatus.DETECTED, "Checking")
        } else {
            HistoryStatusPresentation(BackupStatus.WAITING, "Waiting")
        }
        UploadStatus.WAITING -> HistoryStatusPresentation(BackupStatus.WAITING, "Waiting")
        UploadStatus.UPLOADING -> HistoryStatusPresentation(BackupStatus.UPLOADING, "Uploading")
        UploadStatus.COMPLETED -> HistoryStatusPresentation(BackupStatus.COMPLETED, "Completed")
        UploadStatus.FAILED -> HistoryStatusPresentation(BackupStatus.FAILED, "Failed")
        UploadStatus.RETRY_PENDING -> HistoryStatusPresentation(BackupStatus.RETRY_PENDING, "Retry Pending")
    }
}

/**
 * Swipeable History Item Card with Dismiss to Ignore (Left) and Retry (Right)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableHistoryItemCard(
    item: HistoryItemModel,
    maskFilenames: Boolean,
    onClick: () -> Unit,
    onRetry: () -> Unit,
    onIgnore: () -> Unit,
    modifier: Modifier = Modifier,
    onBackUpThisOne: (() -> Unit)? = null,
    wifiOnly: Boolean = false,
    backupEnabled: Boolean = true,
    maxRetries: Int = RetryScheduleConfig.MAX_ENTRIES,
    networkState: HistoryNetworkState = HistoryNetworkState.CONNECTED,
    diagnosticContext: HistoryDiagnosticContext? = null
) {
    val canSwipeRightRetry = (item.fileStatus == FileStatus.IGNORED && !item.isDuplicateSkipped) ||
        (item.fileStatus == FileStatus.READY &&
            (item.uploadStatus == UploadStatus.FAILED || item.uploadStatus == UploadStatus.RETRY_PENDING))
    val canSwipeLeftIgnore = item.fileStatus != FileStatus.IGNORED &&
        item.uploadStatus != UploadStatus.UPLOADING

    key(item.recordingId) {
        val dismissState = rememberSwipeToDismissBoxState()
        val dismissScope = rememberCoroutineScope()

        LaunchedEffect(item.recordingId, item.fileStatus, item.uploadStatus) {
            if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
                dismissState.reset()
            }
        }

        SwipeToDismissBox(
            state = dismissState,
            enableDismissFromStartToEnd = canSwipeRightRetry,
            enableDismissFromEndToStart = canSwipeLeftIgnore,
            onDismiss = { direction ->
                when (direction) {
                    SwipeToDismissBoxValue.StartToEnd -> {
                        onRetry()
                        dismissScope.launch { dismissState.reset() }
                    }
                    SwipeToDismissBoxValue.EndToStart -> {
                        onIgnore()
                        dismissScope.launch {
                            delay(500L)
                            if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
                                dismissState.reset()
                            }
                        }
                    }
                    SwipeToDismissBoxValue.Settled -> Unit
                }
            },
            backgroundContent = {
                val direction = dismissState.dismissDirection
                val color by animateColorAsState(
                    targetValue = when (dismissState.targetValue) {
                        SwipeToDismissBoxValue.StartToEnd -> MaterialTheme.colorScheme.primaryContainer
                        SwipeToDismissBoxValue.EndToStart -> CallVaultTheme.statusColors.failed.containerColor
                        SwipeToDismissBoxValue.Settled -> Color.Transparent
                    },
                    label = "swipe_bg"
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CallVaultShapes.medium)
                        .background(color)
                        .padding(horizontal = 20.dp),
                    contentAlignment = if (direction == SwipeToDismissBoxValue.StartToEnd)
                        Alignment.CenterStart
                    else
                        Alignment.CenterEnd
                ) {
                    if (direction == SwipeToDismissBoxValue.StartToEnd) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.history_action_retry_upload),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (item.fileStatus == FileStatus.IGNORED) {
                                    stringResource(R.string.history_action_back_up_this_one)
                                } else {
                                    stringResource(R.string.history_action_retry)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else if (direction == SwipeToDismissBoxValue.EndToStart) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.history_action_ignore),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = CallVaultTheme.statusColors.failed.color
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Default.VisibilityOff,
                                contentDescription = stringResource(R.string.history_action_ignore),
                                tint = CallVaultTheme.statusColors.failed.color
                            )
                        }
                    }
                }
            },
            modifier = modifier
        ) {
            HistoryItemCard(
                item = item,
                maskFilenames = maskFilenames,
                onClick = onClick,
                onBackUpThisOne = onBackUpThisOne,
                onRetry = onRetry,
                wifiOnly = wifiOnly,
                backupEnabled = backupEnabled,
                maxRetries = maxRetries,
                networkState = networkState,
                diagnosticContext = diagnosticContext
            )
        }
    }
}

@Composable
private fun resolveSkippedReasonText(
    item: HistoryItemModel,
    diagnosticContext: HistoryDiagnosticContext?,
    latestEventReasonCode: String? = null,
    latestEventDetails: String? = null
): String {
    val isDuplicate = item.isDuplicateSkipped ||
        item.errorMessage?.contains("duplicate", ignoreCase = true) == true ||
        (latestEventReasonCode == PipelineReasonCode.STABILITY_OK.name &&
            latestEventDetails?.contains("duplicate", ignoreCase = true) == true)
    if (isDuplicate) {
        return stringResource(R.string.history_skipped_reason_duplicate)
    }
    val settings = diagnosticContext?.settings
    val isBeforeSetup = if (settings != null) {
        !settings.backupExistingRecordings &&
            settings.backupFirstEnabledTimestamp > 0L &&
            item.detectedTimestamp < settings.backupFirstEnabledTimestamp &&
            item.readyAt == null &&
            item.uploadId == null
    } else {
        item.uploadId == null && item.readyAt == null
    }
    return if (isBeforeSetup) {
        stringResource(R.string.history_skipped_reason_before_setup)
    } else {
        stringResource(R.string.history_skipped_reason_manual)
    }
}

@Composable
internal fun resolveWaitingReasonText(
    item: HistoryItemModel,
    wifiOnly: Boolean,
    networkState: HistoryNetworkState,
    backupEnabled: Boolean = true,
    diagnosticContext: HistoryDiagnosticContext? = null
): String {
    val err = item.errorMessage
    if (!err.isNullOrBlank()) {
        if (err.contains("quota", ignoreCase = true) ||
            err.contains("storage is full", ignoreCase = true) ||
            err.contains("authorization", ignoreCase = true) ||
            err.contains("reconnect", ignoreCase = true) ||
            err.contains("sign in", ignoreCase = true)
        ) {
            return err
        }
    }
    if (diagnosticContext != null) {
        if (!diagnosticContext.settings.isDriveConnected || diagnosticContext.authState != AuthState.CONNECTED) {
            return stringResource(R.string.history_waiting_for_signin)
        }
        if (!diagnosticContext.mediaPermissionGranted) {
            return stringResource(R.string.history_waiting_audio_permission)
        }
        if (!diagnosticContext.settings.isFolderSelected || diagnosticContext.folderAccessState != AccessState.OK) {
            return stringResource(R.string.history_waiting_folder_access)
        }
    }
    if (!backupEnabled) {
        return stringResource(R.string.history_paused_backup_off)
    }
    if (wifiOnly && networkState != HistoryNetworkState.CONNECTED) {
        return stringResource(R.string.history_waiting_for_wifi)
    }
    if (!wifiOnly && networkState == HistoryNetworkState.OFFLINE) {
        return stringResource(R.string.history_waiting_for_internet)
    }
    val hasActiveAhead = diagnosticContext?.activeUploadingRecordingId != null &&
        diagnosticContext.activeUploadingRecordingId != item.recordingId
    val hasEarlierAhead = diagnosticContext?.oldestEligiblePendingRecordingId != null &&
        diagnosticContext.oldestEligiblePendingRecordingId != item.recordingId
    return if (hasActiveAhead || hasEarlierAhead) {
        stringResource(R.string.history_waiting_behind_active)
    } else {
        stringResource(R.string.history_waiting_in_queue)
    }
}

@Composable
fun HistoryItemCard(
    item: HistoryItemModel,
    maskFilenames: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onBackUpThisOne: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    wifiOnly: Boolean = false,
    backupEnabled: Boolean = true,
    maxRetries: Int = RetryScheduleConfig.MAX_ENTRIES,
    networkState: HistoryNetworkState = HistoryNetworkState.CONNECTED,
    currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() },
    diagnosticContext: HistoryDiagnosticContext? = null
) {
    val context = LocalContext.current
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }
    val displayName = if (maskFilenames) item.maskedFilename else item.originalFilename
    val formattedSize = HistoryViewModel.formatFileSize(item.fileSize)
    val formattedTime = HistoryViewModel.formatTimeOnly(item.detectedTimestamp, is24Hour = is24Hour)
    var nowMs by remember(
        item.recordingId,
        item.uploadId,
        item.nextRetryAt,
        item.uploadStatus,
        item.fileStatus,
        item.lastChangedAt
    ) {
        mutableLongStateOf(currentTimeMillisProvider())
    }
    LaunchedEffect(
        item.recordingId,
        item.uploadId,
        item.uploadStatus,
        item.fileStatus,
        item.nextRetryAt,
        item.lastChangedAt
    ) {
        if (item.uploadStatus == UploadStatus.RETRY_PENDING && item.nextRetryAt != null) {
            while (isActive) {
                delay(30_000L)
                nowMs = currentTimeMillisProvider()
            }
        } else if (
            item.fileStatus == FileStatus.STABILIZING &&
            !item.hasUploadRow &&
            item.lastChangedAt != null
        ) {
            val expiresAt = item.lastChangedAt +
                com.callvault.app.domain.scanner.StabilityChecker.STILL_RECORDING_WINDOW_MS
            val remaining = expiresAt - nowMs
            if (remaining >= 0L) {
                delay(remaining + 250L)
                nowMs = currentTimeMillisProvider()
            }
        }
    }
    val statusPresentation = resolveHistoryStatusPresentation(item, nowMs)
    val isLargeFontScale = LocalDensity.current.fontScale >= 1.5f

    CvCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        enableHaze = false,
        contentPadding = CallVaultTheme.spacing.default
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
            modifier = Modifier.animateContentSize(animationSpec = CallVaultMotion.listItemSizeSpec)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(CallVaultTheme.liquidGlass.glassWell)
                        .border(1.dp, CallVaultTheme.liquidGlass.dividerColor, CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.Audiotrack,
                        contentDescription = stringResource(R.string.history_audio_recording_cd),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = if (isLargeFontScale) 2 else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(
                            R.string.history_recording_subtitle,
                            formattedTime,
                            formattedSize,
                            item.fileFormat.uppercase()
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (!isLargeFontScale) {
                    Spacer(modifier = Modifier.width(8.dp))
                    AnimatedHistoryStatusBadge(statusPresentation = statusPresentation)
                }
            }

            if (isLargeFontScale) {
                AnimatedHistoryStatusBadge(statusPresentation = statusPresentation)
            }

            if (item.fileStatus == FileStatus.IGNORED) {
                Text(
                    text = resolveSkippedReasonText(item, diagnosticContext),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (onBackUpThisOne != null && !item.isDuplicateSkipped) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        SecondaryButton(
                            text = stringResource(R.string.history_action_back_up_this_one),
                            onClick = onBackUpThisOne,
                            fullWidth = false
                        )
                    }
                }
            } else if (item.uploadStatus == UploadStatus.RETRY_PENDING) {
                val retryLine = HistoryViewModel.formatRetryPendingLine(
                    retryCount = item.retryCount,
                    maxRetries = maxRetries,
                    nextRetryAt = item.nextRetryAt,
                    nowMillis = nowMs,
                    is24Hour = is24Hour
                )
                Text(
                    text = retryLine,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = CallVaultTheme.statusColors.retryPending.color
                )
                val isDueRetry = item.nextRetryAt == null || item.nextRetryAt <= nowMs || item.retryCount == 0
                if (isDueRetry) {
                    val waitingReason = resolveWaitingReasonText(
                        item = item,
                        wifiOnly = wifiOnly,
                        networkState = networkState,
                        backupEnabled = backupEnabled,
                        diagnosticContext = diagnosticContext
                    )
                    if (waitingReason != stringResource(R.string.history_waiting_in_queue)) {
                        Text(
                            text = waitingReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                val cleanError = HistoryViewModel.extractFailedReason(item.errorMessage)
                if (!cleanError.isNullOrBlank()) {
                    Text(
                        text = cleanError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else if (item.uploadStatus == UploadStatus.FAILED) {
                val failedSummary = HistoryViewModel.formatFailedSummary(item.retryCount)
                val cleanError = HistoryViewModel.extractFailedReason(item.errorMessage)
                if (isLargeFontScale) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = failedSummary,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = CallVaultTheme.statusColors.failed.color
                        )
                        if (!cleanError.isNullOrBlank()) {
                            Text(
                                text = cleanError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (onRetry != null) {
                            SecondaryButton(
                                text = stringResource(R.string.history_action_retry_now),
                                onClick = onRetry,
                                fullWidth = true
                            )
                        }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = failedSummary,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = CallVaultTheme.statusColors.failed.color
                            )
                            if (!cleanError.isNullOrBlank()) {
                                Text(
                                    text = cleanError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (onRetry != null) {
                            SecondaryButton(
                                text = stringResource(R.string.history_action_retry_now),
                                onClick = onRetry,
                                fullWidth = false
                            )
                        }
                    }
                }
            } else if (
                (item.uploadStatus == UploadStatus.WAITING ||
                    (item.uploadStatus == UploadStatus.DETECTED && item.fileStatus == FileStatus.READY))
            ) {
                val waitingText = resolveWaitingReasonText(
                    item = item,
                    wifiOnly = wifiOnly,
                    networkState = networkState,
                    backupEnabled = backupEnabled,
                    diagnosticContext = diagnosticContext
                )
                Text(
                    text = waitingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AnimatedHistoryStatusBadge(
    statusPresentation: HistoryStatusPresentation
) {
    AnimatedContent(
        targetState = statusPresentation,
        transitionSpec = {
            fadeIn(animationSpec = tween(durationMillis = 180)) togetherWith
                fadeOut(animationSpec = tween(durationMillis = 150))
        },
        label = "history_status_badge"
    ) { target ->
        StatusChip(
            status = target.badgeStatus,
            customLabel = target.localizedLabel()
        )
    }
}

/**
 * Detail Modal Bottom Sheet with Plain-Language Timeline & Collapsible Technical Details
 */
@Composable
fun HistoryDetailBottomSheet(
    item: HistoryItemModel,
    maskFilenames: Boolean,
    onRetry: () -> Unit,
    onIgnore: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onBackUpThisOne: () -> Unit = {},
    wifiOnly: Boolean = false,
    backupEnabled: Boolean = true,
    maxRetries: Int = RetryScheduleConfig.MAX_ENTRIES,
    networkState: HistoryNetworkState = HistoryNetworkState.CONNECTED,
    currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() },
    diagnosticContext: HistoryDiagnosticContext? = null,
    driveFolderId: String? = null,
    latestEvents: List<PipelineEventEntity> = emptyList()
) {
    val displayName = if (maskFilenames) item.maskedFilename else item.originalFilename
    val context = LocalContext.current
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }
    val isLargeFontScale = LocalDensity.current.fontScale >= 1.5f
    var showTechDetails by remember(item.recordingId) { mutableStateOf(false) }
    var nowMillis by remember(item.recordingId, item.uploadId, item.nextRetryAt, item.uploadStatus, item.lastChangedAt) {
        mutableLongStateOf(currentTimeMillisProvider())
    }
    val statusPresentation = resolveHistoryStatusPresentation(item, nowMillis)
    val statusLabel = statusPresentation.localizedLabel()
    val isStillChecking = !item.hasUploadRow && item.fileStatus != FileStatus.READY && item.fileStatus != FileStatus.IGNORED
    val latestEvent = latestEvents.firstOrNull()
    val resolvedEventReasonCode = latestEvent?.reasonCode ?: if (item.isDuplicateSkipped) {
        PipelineReasonCode.STABILITY_OK.name
    } else {
        null
    }
    val resolvedEventDetails = latestEvent?.details ?: if (item.isDuplicateSkipped) {
        "reason=duplicate_checksum"
    } else {
        null
    }
    val closeSheetDesc = stringResource(R.string.action_close)
    val formattedSizeText = HistoryViewModel.formatFileSize(item.fileSize)

    LaunchedEffect(item.uploadId, item.uploadStatus, item.nextRetryAt, isStillChecking) {
        if (item.uploadStatus == UploadStatus.RETRY_PENDING && item.nextRetryAt != null) {
            while (isActive) {
                delay(60_000L)
                nowMillis = currentTimeMillisProvider()
            }
        } else if (isStillChecking) {
            while (isActive) {
                delay(15_000L)
                nowMillis = currentTimeMillisProvider()
            }
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = CallVaultTheme.spacing.xl)
                .padding(bottom = CallVaultTheme.spacing.xxl)
        ) {
        // Header reserves 48dp slot for the pinned Close button while staying inside the scroll container
        if (isLargeFontScale) {
            Spacer(modifier = Modifier.height(48.dp))
            Column(
                verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(
                        R.string.history_detail_file_subtitle,
                        item.fileFormat.uppercase(),
                        formattedSizeText
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                StatusChip(
                    status = statusPresentation.badgeStatus,
                    customLabel = statusLabel
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.xs),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(
                            R.string.history_detail_file_subtitle,
                            item.fileFormat.uppercase(),
                            formattedSizeText
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                StatusChip(
                    status = statusPresentation.badgeStatus,
                    customLabel = statusLabel
                )

                Spacer(modifier = Modifier.size(48.dp))
            }
        }
        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.lg))

        val effectiveSettings = (diagnosticContext?.settings ?: AppSettings(
            googleAccountEmail = "connected",
            selectedFolderUri = "configured",
            backupEnabled = backupEnabled,
            wifiOnly = wifiOnly,
            retryScheduleMinutes = List(maxRetries.coerceAtLeast(1)) { 1 }
        )).copy(
            backupEnabled = backupEnabled,
            wifiOnly = wifiOnly
        )
        val diagnosticSummary = RecordingDiagnosticReasonResolver.resolve(
            recordingId = item.recordingId,
            detectedTimestamp = item.detectedTimestamp,
            fileStatus = item.fileStatus,
            uploadStatus = item.uploadStatus,
            hasUploadRow = item.hasUploadRow,
            retryCount = item.retryCount,
            nextRetryAt = item.nextRetryAt,
            errorMessage = item.errorMessage,
            settings = effectiveSettings,
            authState = diagnosticContext?.authState ?: AuthState.CONNECTED,
            folderAccessState = diagnosticContext?.folderAccessState ?: AccessState.OK,
            mediaPermissionGranted = diagnosticContext?.mediaPermissionGranted ?: true,
            networkState = networkState.toPipelineNetworkState(),
            activeUploadingRecordingId = diagnosticContext?.activeUploadingRecordingId,
            oldestEligiblePendingRecordingId = diagnosticContext?.oldestEligiblePendingRecordingId,
            latestEventReasonCode = resolvedEventReasonCode,
            latestEventDetails = resolvedEventDetails,
            nowMillis = nowMillis
        )

        // Highlight card for RETRY_PENDING (with live 1-min countdown), FAILED, WAITING, IGNORED, or STABILIZING states
        if (item.fileStatus == FileStatus.IGNORED || isStillChecking) {
            val statusStyle = CallVaultTheme.statusColors.waiting
            Surface(
                shape = CallVaultShapes.medium,
                color = statusStyle.containerColor,
                border = BorderStroke(1.dp, statusStyle.color.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(CallVaultTheme.spacing.default)
                ) {
                    Text(
                        text = diagnosticSummary.reason,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = statusStyle.onContainerColor
                    )
                    diagnosticSummary.nextActionLabel?.let { nextLabel ->
                        Text(
                            text = stringResource(R.string.diagnostics_next_action_label, nextLabel),
                            style = MaterialTheme.typography.bodySmall,
                            color = statusStyle.onContainerColor
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))
        } else {
            when (item.uploadStatus) {
                UploadStatus.RETRY_PENDING -> {
                    val statusStyle = CallVaultTheme.statusColors.retryPending
                    val retryLine = HistoryViewModel.formatRetryPendingLine(
                        retryCount = item.retryCount,
                        maxRetries = maxRetries,
                        nextRetryAt = item.nextRetryAt,
                        nowMillis = nowMillis,
                        is24Hour = is24Hour
                    )
                    val cleanError = HistoryViewModel.extractFailedReason(item.errorMessage)
                    Surface(
                        shape = CallVaultShapes.medium,
                        color = statusStyle.containerColor,
                        border = BorderStroke(1.dp, statusStyle.color.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(CallVaultTheme.spacing.default)
                        ) {
                            Text(
                                text = retryLine,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = statusStyle.onContainerColor
                            )
                            Text(
                                text = diagnosticSummary.reason,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = statusStyle.onContainerColor
                            )
                            if (!cleanError.isNullOrBlank()) {
                                Text(
                                    text = cleanError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = statusStyle.onContainerColor
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))
                }
                UploadStatus.FAILED -> {
                    val statusStyle = CallVaultTheme.statusColors.failed
                    val failedSummary = HistoryViewModel.formatFailedSummary(item.retryCount)
                    val cleanError = HistoryViewModel.extractFailedReason(item.errorMessage)
                    Surface(
                        shape = CallVaultShapes.medium,
                        color = statusStyle.containerColor,
                        border = BorderStroke(1.dp, statusStyle.color.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(CallVaultTheme.spacing.default)
                        ) {
                            Text(
                                text = failedSummary,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = statusStyle.onContainerColor
                            )
                            if (!cleanError.isNullOrBlank()) {
                                Text(
                                    text = cleanError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = statusStyle.onContainerColor
                                )
                            }
                            diagnosticSummary.nextActionLabel?.let { nextLabel ->
                                Text(
                                    text = stringResource(R.string.diagnostics_next_action_label, nextLabel),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = statusStyle.onContainerColor
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))
                }
                UploadStatus.WAITING,
                UploadStatus.DETECTED -> {
                    val statusStyle = CallVaultTheme.statusColors.waiting
                    val waitingText = diagnosticSummary.reason
                    Surface(
                        shape = CallVaultShapes.medium,
                        color = statusStyle.containerColor,
                        border = BorderStroke(1.dp, statusStyle.color.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(CallVaultTheme.spacing.default)
                        ) {
                            Text(
                                text = waitingText,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = statusStyle.onContainerColor
                            )
                            diagnosticSummary.nextActionLabel?.let { nextLabel ->
                                Text(
                                    text = stringResource(R.string.diagnostics_next_action_label, nextLabel),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = statusStyle.onContainerColor
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))
                }
                else -> Unit
            }
        }

        // Plain-Language Timeline: Detected > Verified > Uploading > Completed
        CvCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.history_timeline_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

                TimelineStepRow(
                    stepName = stringResource(R.string.status_detected),
                    description = stringResource(
                        R.string.history_timeline_detected_desc,
                        HistoryViewModel.formatTimeOnly(item.detectedTimestamp, is24Hour = is24Hour)
                    ),
                    isComplete = true,
                    isCurrent = false
                )
                TimelineStepRow(
                    stepName = stringResource(
                        if (isStillChecking) R.string.status_checking else R.string.status_verified
                    ),
                    description = when {
                        isStillChecking ->
                            stringResource(R.string.history_timeline_checking_desc)
                        item.fileStatus == FileStatus.IGNORED ->
                            resolveSkippedReasonText(
                                item = item,
                                diagnosticContext = diagnosticContext,
                                latestEventReasonCode = resolvedEventReasonCode,
                                latestEventDetails = resolvedEventDetails
                            )
                        !item.hasChecksum ->
                            stringResource(R.string.history_timeline_checking_unverified_desc)
                        else ->
                            stringResource(R.string.history_timeline_verified_desc)
                    },
                    isComplete = !isStillChecking && item.fileStatus != FileStatus.IGNORED && item.hasChecksum,
                    isCurrent = isStillChecking
                )
                if (item.retryCount > 0) {
                    for (attemptNumber in 1..item.retryCount) {
                        val isLatestFailedAttempt = attemptNumber == item.retryCount
                        TimelineStepRow(
                            stepName = stringResource(R.string.history_timeline_attempt_title, attemptNumber),
                            description = when {
                                !isLatestFailedAttempt ->
                                    stringResource(R.string.history_timeline_attempt_prior_desc)
                                item.lastFailureAt != null ->
                                    stringResource(
                                        R.string.history_timeline_attempt_last_failed_desc,
                                        HistoryViewModel.formatTimeOnly(item.lastFailureAt, is24Hour = is24Hour)
                                    )
                                else ->
                                    stringResource(R.string.history_timeline_attempt_last_failed_generic)
                            },
                            isComplete = false,
                            isCurrent = false,
                            isFailed = true
                        )
                    }
                    if (item.uploadStatus == UploadStatus.RETRY_PENDING && item.fileStatus != FileStatus.IGNORED) {
                        val retryNum = item.retryCount
                        TimelineStepRow(
                            stepName = stringResource(R.string.history_timeline_retry_scheduled_title, retryNum),
                            description = HistoryViewModel.formatRetryPendingLine(
                                retryCount = item.retryCount,
                                maxRetries = maxRetries,
                                nextRetryAt = item.nextRetryAt,
                                nowMillis = nowMillis,
                                is24Hour = is24Hour
                            ),
                            isComplete = false,
                            isCurrent = true,
                            isFailed = false
                        )
                    } else if (item.uploadStatus != UploadStatus.FAILED && item.fileStatus != FileStatus.IGNORED) {
                        TimelineStepRow(
                            stepName = stringResource(R.string.history_timeline_attempt_title, item.retryCount + 1),
                            description = when (item.uploadStatus) {
                                UploadStatus.UPLOADING ->
                                    stringResource(R.string.history_timeline_uploading_desc)
                                UploadStatus.COMPLETED ->
                                    stringResource(R.string.history_timeline_uploaded_desc, formattedSizeText)
                                else ->
                                    stringResource(R.string.history_timeline_queued_desc)
                            },
                            isComplete = item.uploadStatus == UploadStatus.COMPLETED,
                            isCurrent = item.uploadStatus == UploadStatus.UPLOADING,
                            isFailed = false
                        )
                    }
                } else {
                    TimelineStepRow(
                        stepName = stringResource(R.string.status_uploading),
                        description = when {
                            item.fileStatus == FileStatus.IGNORED ->
                                stringResource(R.string.history_timeline_skipped_desc)
                            item.uploadStatus == UploadStatus.UPLOADING ->
                                stringResource(R.string.history_timeline_uploading_desc)
                            item.uploadStatus == UploadStatus.COMPLETED ->
                                stringResource(R.string.history_timeline_uploaded_desc, formattedSizeText)
                            else ->
                                stringResource(R.string.history_timeline_queued_desc)
                        },
                        isComplete = item.uploadStatus == UploadStatus.COMPLETED,
                        isCurrent = item.uploadStatus == UploadStatus.UPLOADING ||
                            (item.uploadStatus == UploadStatus.RETRY_PENDING && item.fileStatus != FileStatus.IGNORED),
                        isFailed = item.uploadStatus == UploadStatus.FAILED && item.fileStatus != FileStatus.IGNORED
                    )
                }
                TimelineStepRow(
                    stepName = when {
                        item.fileStatus == FileStatus.IGNORED -> stringResource(R.string.status_skipped)
                        item.uploadStatus == UploadStatus.FAILED -> stringResource(R.string.status_failed)
                        else -> stringResource(R.string.status_completed)
                    },
                    description = when {
                        item.fileStatus == FileStatus.IGNORED ->
                            resolveSkippedReasonText(
                                item = item,
                                diagnosticContext = diagnosticContext,
                                latestEventReasonCode = resolvedEventReasonCode,
                                latestEventDetails = resolvedEventDetails
                            )
                        item.uploadStatus == UploadStatus.COMPLETED ->
                            stringResource(R.string.history_stored_in_drive, DriveRepository.DRIVE_FOLDER_NAME)
                        item.uploadStatus == UploadStatus.FAILED ->
                            item.errorMessage ?: stringResource(R.string.history_timeline_failed_desc)
                        else ->
                            stringResource(R.string.history_timeline_pending_confirm_desc)
                    },
                    isComplete = item.fileStatus != FileStatus.IGNORED && item.uploadStatus == UploadStatus.COMPLETED,
                    isCurrent = false,
                    isFailed = item.fileStatus != FileStatus.IGNORED && item.uploadStatus == UploadStatus.FAILED,
                    isLast = true
                )
            }
        }

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

        // Plain-words Timeline summary + Copy Timing Report button
        val timingSummary = remember(item) { TimingReportFormatter.formatTimelineSummary(item) }
        val stageBreakdown = remember(item) { TimingReportFormatter.formatStageBreakdown(item) }
        val timingClipLabel = stringResource(
            R.string.history_timing_clipboard_label,
            stringResource(R.string.app_name)
        )
        val timingCopiedToast = stringResource(R.string.history_timing_report_copied)

        CvCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.history_timing_section_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                Text(
                    text = timingSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (stageBreakdown != null) {
                    Spacer(modifier = Modifier.height(CallVaultTheme.spacing.xs))
                    Text(
                        text = stageBreakdown,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))
                SecondaryButton(
                    text = stringResource(R.string.history_copy_timing_report),
                    onClick = {
                        val reportText = TimingReportFormatter.buildRedactedReport(item)
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = ClipData.newPlainText(timingClipLabel, reportText)
                        clipboard?.setPrimaryClip(clip)
                        Toast.makeText(context, timingCopiedToast, Toast.LENGTH_SHORT).show()
                    },
                    icon = Icons.Default.ContentCopy,
                    fullWidth = true
                )
            }
        }

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.md))

        // Collapsible Technical Details Card
        CvCard(
            contentPadding = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showTechDetails = !showTechDetails }
                        .padding(CallVaultTheme.spacing.default)
                ) {
                    Text(
                        text = stringResource(R.string.history_tech_details_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (showTechDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = stringResource(
                            if (showTechDetails) R.string.action_collapse else R.string.action_expand
                        ),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                AnimatedVisibility(visible = showTechDetails) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = CallVaultTheme.spacing.default,
                                end = CallVaultTheme.spacing.default,
                                bottom = CallVaultTheme.spacing.default
                            )
                    ) {
                        DetailRow(
                            label = stringResource(R.string.history_detail_recording_id),
                            value = "#${item.recordingId}"
                        )
                        if (item.uploadId != null) {
                            DetailRow(
                                label = stringResource(R.string.history_detail_upload_id),
                                value = if (item.uploadId.length > 12) {
                                    item.uploadId.take(12) + "…"
                                } else {
                                    item.uploadId
                                }
                            )
                        }
                        DetailRow(
                            label = stringResource(R.string.history_detail_file_format),
                            value = item.fileFormat.uppercase()
                        )
                        DetailRow(
                            label = stringResource(R.string.history_detail_file_size),
                            value = pluralStringResource(
                                R.plurals.history_detail_file_size_bytes,
                                if (item.fileSize == 1L) 1 else 2,
                                item.fileSize
                            )
                        )
                        DetailRow(
                            label = stringResource(R.string.history_detail_retry_count),
                            value = item.retryCount.toString()
                        )
                        if (item.lastFailureAt != null) {
                            DetailRow(
                                label = stringResource(R.string.history_detail_last_failure),
                                value = HistoryViewModel.formatFullDateTime(item.lastFailureAt, is24Hour = is24Hour)
                            )
                        }
                        if (item.nextRetryAt != null) {
                            DetailRow(
                                label = stringResource(R.string.history_detail_next_retry),
                                value = HistoryViewModel.formatFullDateTime(item.nextRetryAt, is24Hour = is24Hour)
                            )
                        }
                        if (item.googleDriveFileId != null) {
                            DetailRow(
                                label = stringResource(R.string.history_detail_drive_file_id),
                                value = if (item.googleDriveFileId.length > 16) {
                                    item.googleDriveFileId.take(16) + "…"
                                } else {
                                    item.googleDriveFileId
                                }
                            )
                        }
                        if (item.errorMessage != null) {
                            DetailRow(
                                label = stringResource(R.string.history_detail_last_error),
                                value = item.errorMessage
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(CallVaultTheme.spacing.lg))

        // Action Buttons: Back up this one (if skipped non-duplicate) / Open in Drive / Retry / Ignore
        if (item.fileStatus == FileStatus.IGNORED) {
            if (!item.isDuplicateSkipped) {
                PrimaryButton(
                    text = stringResource(R.string.history_action_back_up_this_one),
                    onClick = onBackUpThisOne,
                    icon = Icons.Default.CloudUpload,
                    fullWidth = true
                )
            }
        } else {
            val driveOpenErrorText = stringResource(R.string.history_drive_open_error)
            val openDriveAction = {
                try {
                    val intent = Intent(
                        Intent.ACTION_VIEW,
                        DriveRepository.folderBrowseUrl(driveFolderId).toUri()
                    )
                    context.startActivity(intent)
                    onDismiss()
                } catch (_: Exception) {
                    Toast.makeText(context, driveOpenErrorText, Toast.LENGTH_SHORT).show()
                }
            }
            val canRetryNow = item.uploadStatus != UploadStatus.UPLOADING && !isStillChecking
            val canIgnoreItem = item.uploadStatus != UploadStatus.UPLOADING

            @Composable
            fun PrimaryActionButton(fullWidth: Boolean, buttonModifier: Modifier = Modifier) {
                if (item.uploadStatus == UploadStatus.COMPLETED) {
                    PrimaryButton(
                        text = stringResource(R.string.history_action_open_drive),
                        onClick = openDriveAction,
                        icon = Icons.AutoMirrored.Filled.OpenInNew,
                        fullWidth = fullWidth,
                        modifier = buttonModifier
                    )
                } else {
                    PrimaryButton(
                        text = stringResource(R.string.history_action_retry_now),
                        onClick = onRetry,
                        enabled = canRetryNow,
                        icon = Icons.Default.Refresh,
                        fullWidth = fullWidth,
                        modifier = buttonModifier
                    )
                }
            }

            if (isLargeFontScale) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    PrimaryActionButton(fullWidth = true)
                    SecondaryButton(
                        text = stringResource(R.string.history_action_ignore),
                        onClick = onIgnore,
                        enabled = canIgnoreItem,
                        icon = Icons.Default.VisibilityOff,
                        fullWidth = true
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)
                ) {
                    PrimaryActionButton(
                        fullWidth = false,
                        buttonModifier = Modifier.weight(1f)
                    )
                    SecondaryButton(
                        text = stringResource(R.string.history_action_ignore),
                        onClick = onIgnore,
                        enabled = canIgnoreItem,
                        icon = Icons.Default.VisibilityOff,
                        fullWidth = false,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        }

        // Pinned Close button stays reachable even when scrolled down inside the sheet
        LiquidGlassIconButton(
            onClick = onDismiss,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = CallVaultTheme.spacing.xl)
                .semantics { contentDescription = closeSheetDesc }
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun TimelineStepRow(
    stepName: String,
    description: String,
    isComplete: Boolean,
    isCurrent: Boolean,
    isFailed: Boolean = false,
    isLast: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isFailed -> CallVaultTheme.statusColors.failed.containerColor
                            isComplete -> CallVaultTheme.statusColors.completed.containerColor
                            isCurrent -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
            ) {
                Icon(
                    imageVector = when {
                        isFailed -> Icons.Default.Error
                        isComplete -> Icons.Default.Check
                        isCurrent -> Icons.Default.HourglassTop
                        else -> Icons.Default.RadioButtonUnchecked
                    },
                    contentDescription = null,
                    tint = when {
                        isFailed -> CallVaultTheme.statusColors.failed.color
                        isComplete -> CallVaultTheme.statusColors.completed.color
                        isCurrent -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(12.dp)
                )
            }

            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(24.dp)
                        .background(
                            if (isComplete)
                                CallVaultTheme.statusColors.completed.color.copy(alpha = 0.5f)
                            else
                                MaterialTheme.colorScheme.outlineVariant
                        )
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 0.dp else 8.dp)
        ) {
            Text(
                text = stepName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = when {
                    isFailed -> CallVaultTheme.statusColors.failed.color
                    isComplete -> MaterialTheme.colorScheme.onSurface
                    isCurrent -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    val stackVertical = LocalDensity.current.fontScale >= 1.5f
    if (stackVertical) {
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = modifier.fillMaxWidth()
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.md)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun DateRangeFilterDialog(
    currentRange: Pair<Long?, Long?>,
    onSelectRange: (Long?, Long?) -> Unit,
    onDismiss: () -> Unit,
    nowMillis: Long = System.currentTimeMillis()
) {
    val selectedPreset = HistoryViewModel.presetForDateRange(currentRange, nowMillis)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_date_dialog_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = stringResource(R.string.history_date_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))

                DateFilterOption(
                    label = stringResource(R.string.history_date_all),
                    selected = selectedPreset == DateFilterPreset.ALL_TIME,
                    onClick = { onSelectRange(null, null) }
                )
                DateFilterOption(
                    label = stringResource(R.string.history_date_today),
                    selected = selectedPreset == DateFilterPreset.TODAY,
                    onClick = {
                        val range = HistoryViewModel.dateRangeForPreset(DateFilterPreset.TODAY, nowMillis)
                        onSelectRange(range.first, range.second)
                    }
                )
                DateFilterOption(
                    label = stringResource(R.string.history_date_7d),
                    selected = selectedPreset == DateFilterPreset.LAST_7_DAYS,
                    onClick = {
                        val range = HistoryViewModel.dateRangeForPreset(DateFilterPreset.LAST_7_DAYS, nowMillis)
                        onSelectRange(range.first, range.second)
                    }
                )
                DateFilterOption(
                    label = stringResource(R.string.history_date_30d),
                    selected = selectedPreset == DateFilterPreset.LAST_30_DAYS,
                    onClick = {
                        val range = HistoryViewModel.dateRangeForPreset(DateFilterPreset.LAST_30_DAYS, nowMillis)
                        onSelectRange(range.first, range.second)
                    }
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
            ) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@Composable
private fun DateFilterOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = CallVaultTheme.spacing.minTouchTarget)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
fun HistoryLoadingSkeleton() {
    val shimmerBrush = rememberShimmerBrush()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CallVaultTheme.spacing.sm)
    ) {
        repeat(5) {
            CvCard(
                enableHaze = false,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ShimmerPlaceholder(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape),
                        brush = shimmerBrush
                    )
                    Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                    Column(modifier = Modifier.weight(1f)) {
                        ShimmerPlaceholder(
                            modifier = Modifier
                                .fillMaxWidth(0.7f)
                                .height(18.dp),
                            brush = shimmerBrush
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        ShimmerPlaceholder(
                            modifier = Modifier
                                .fillMaxWidth(0.4f)
                                .height(12.dp),
                            brush = shimmerBrush
                        )
                    }
                    Spacer(modifier = Modifier.width(CallVaultTheme.spacing.md))
                    ShimmerPlaceholder(
                        modifier = Modifier
                            .width(80.dp)
                            .height(28.dp)
                            .clip(CircleShape),
                        brush = shimmerBrush
                    )
                }
            }
        }
    }
}

private fun sampleHistoryPreviewItem(
    uploadStatus: UploadStatus = UploadStatus.COMPLETED,
    previewNowMillis: Long = 1_700_000_000_000L
): HistoryItemModel {
    val base = 1_700_000_000_000L
    return HistoryItemModel(
        recordingId = 12L,
        uploadId = "upload-uuid-12",
        originalFilename = "Call_Alex_Johnson_+15551234567.m4a",
        maskedFilename = "Recording_12.m4a",
        localUri = "content://media/external/audio/media/12",
        fileSize = 2_450_000L,
        fileFormat = "m4a",
        detectedTimestamp = base,
        uploadStatus = uploadStatus,
        uploadCompletedAt = if (uploadStatus == UploadStatus.COMPLETED) base + 83_000L else null,
        googleDriveFileId = if (uploadStatus == UploadStatus.COMPLETED) "drive-file-id-123" else null,
        retryCount = when (uploadStatus) {
            UploadStatus.FAILED -> 6
            UploadStatus.RETRY_PENDING -> 2
            else -> 0
        },
        errorMessage = when (uploadStatus) {
            UploadStatus.FAILED -> "Gave up after 6 retries: Server temporarily unavailable."
            UploadStatus.RETRY_PENDING -> "Request timed out while uploading."
            else -> null
        },
        sourceType = SourceType.MEDIASTORE,
        fileModifiedAt = base,
        detectedAt = base + 6_000L,
        readyAt = base + 44_000L,
        uploadEnqueuedAt = base + 45_000L,
        uploadStartedAt = base + 71_000L,
        tokenReadyAt = base + 72_000L,
        folderReadyAt = base + 73_000L,
        lastFailureAt = if (uploadStatus == UploadStatus.RETRY_PENDING || uploadStatus == UploadStatus.FAILED) {
            previewNowMillis - 120_000L
        } else {
            null
        },
        nextRetryAt = if (uploadStatus == UploadStatus.RETRY_PENDING) {
            previewNowMillis + 80 * 60_000L
        } else {
            null
        }
    )
}

@Preview(
    name = "History Date Dialog - Light 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun HistoryDateDialogLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        DateRangeFilterDialog(
            currentRange = Pair(null, null),
            onSelectRange = { _, _ -> },
            onDismiss = {}
        )
    }
}

@Preview(
    name = "History Date Dialog - Light 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun HistoryDateDialogLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        DateRangeFilterDialog(
            currentRange = Pair(null, null),
            onSelectRange = { _, _ -> },
            onDismiss = {}
        )
    }
}

@Preview(
    name = "History Date Dialog - Dark 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun HistoryDateDialogDark1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        DateRangeFilterDialog(
            currentRange = Pair(null, null),
            onSelectRange = { _, _ -> },
            onDismiss = {}
        )
    }
}

@Preview(
    name = "History Date Dialog - Dark 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun HistoryDateDialogDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        DateRangeFilterDialog(
            currentRange = Pair(null, null),
            onSelectRange = { _, _ -> },
            onDismiss = {}
        )
    }
}

@Composable
private fun HistoryDetailSheetPreviewSurface(
    item: HistoryItemModel,
    wifiOnly: Boolean = false,
    currentTimeMillisProvider: () -> Long = { 1_700_000_000_000L }
) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge.copy(
            bottomStart = CornerSize(0.dp),
            bottomEnd = CornerSize(0.dp)
        ),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        HistoryDetailBottomSheet(
            item = item,
            maskFilenames = true,
            onRetry = {},
            onIgnore = {},
            onDismiss = {},
            wifiOnly = wifiOnly,
            currentTimeMillisProvider = currentTimeMillisProvider,
            modifier = Modifier.padding(top = CallVaultTheme.spacing.default)
        )
    }
}

@Preview(
    name = "History Detail Sheet - Light 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun HistoryDetailSheetLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        HistoryDetailSheetPreviewSurface(sampleHistoryPreviewItem())
    }
}

@Preview(
    name = "History Detail Sheet - Light 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun HistoryDetailSheetLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        HistoryDetailSheetPreviewSurface(sampleHistoryPreviewItem())
    }
}

@Preview(
    name = "History Detail Sheet - Dark 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun HistoryDetailSheetDark1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        HistoryDetailSheetPreviewSurface(sampleHistoryPreviewItem())
    }
}

@Preview(
    name = "History Detail Sheet - Dark 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun HistoryDetailSheetDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        HistoryDetailSheetPreviewSurface(sampleHistoryPreviewItem(UploadStatus.FAILED))
    }
}

@Preview(
    name = "History Detail Sheet Retry Pending - Light 1.0x",
    widthDp = 360,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun HistoryDetailSheetRetryPendingLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        HistoryDetailSheetPreviewSurface(sampleHistoryPreviewItem(UploadStatus.RETRY_PENDING))
    }
}

@Preview(
    name = "History Detail Sheet Retry Pending - Light 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun HistoryDetailSheetRetryPendingLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        HistoryDetailSheetPreviewSurface(sampleHistoryPreviewItem(UploadStatus.RETRY_PENDING))
    }
}

@Preview(
    name = "History Detail Sheet Retry Pending - Dark 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun HistoryDetailSheetRetryPendingDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        HistoryDetailSheetPreviewSurface(sampleHistoryPreviewItem(UploadStatus.RETRY_PENDING))
    }
}

@Preview(
    name = "History Detail Sheet Waiting Wi-Fi - Light 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun HistoryDetailSheetWaitingWifiLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        HistoryDetailSheetPreviewSurface(
            item = sampleHistoryPreviewItem(UploadStatus.WAITING),
            wifiOnly = true
        )
    }
}

@Preview(
    name = "History Detail Sheet Waiting Wi-Fi - Dark 2.0x",
    widthDp = 360,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun HistoryDetailSheetWaitingWifiDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        HistoryDetailSheetPreviewSurface(
            item = sampleHistoryPreviewItem(UploadStatus.WAITING),
            wifiOnly = true
        )
    }
}

@Composable
private fun HistoryScreenPreviewContent() {
    val previewNow = remember { System.currentTimeMillis() }
    val sampleItems = listOf(
        sampleHistoryPreviewItem(UploadStatus.COMPLETED, previewNow),
        sampleHistoryPreviewItem(UploadStatus.RETRY_PENDING, previewNow).copy(recordingId = 15L),
        sampleHistoryPreviewItem(UploadStatus.FAILED, previewNow).copy(recordingId = 13L),
        sampleHistoryPreviewItem(UploadStatus.WAITING, previewNow).copy(recordingId = 14L)
    )
    val pagedItems = flowOf(androidx.paging.PagingData.from(sampleItems)).collectAsLazyPagingItems()
    HistoryContent(
        pagedItems = pagedItems,
        selectedFilter = HistoryFilter.ALL,
        dateRange = Pair(null, null),
        selectedItem = null,
        isRefreshing = false,
        maskFilenames = true,
        failedCount = 1,
        skippedCount = 1,
        showDateRangeDialog = false,
        snackbarHostState = remember { SnackbarHostState() },
        onRefresh = {},
        onSelectFilter = {},
        onShowDateRangeDialog = {},
        onSelectDateRange = { _, _ -> },
        onClearDateRange = {},
        onRetryAllFailed = {},
        onSelectItem = {},
        onRetryItem = {},
        onIgnoreItem = {},
        onBackUpSkipped = {},
        wifiOnly = true
    )
}

@Preview(
    name = "History Screen - Light 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun HistoryScreenLight1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        HistoryScreenPreviewContent()
    }
}

@Preview(
    name = "History Screen - Light 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true
)
@Composable
private fun HistoryScreenLight2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.LIGHT) {
        HistoryScreenPreviewContent()
    }
}

@Preview(
    name = "History Screen - Dark 1.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 1.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun HistoryScreenDark1xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        HistoryScreenPreviewContent()
    }
}

@Preview(
    name = "History Screen - Dark 2.0x",
    widthDp = 360,
    heightDp = 640,
    fontScale = 2.0f,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun HistoryScreenDark2xPreview() {
    CallVaultTheme(themePreference = ThemePreference.DARK) {
        HistoryScreenPreviewContent()
    }
}
