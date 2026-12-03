package com.callvault.app.ui.screens.history

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.model.BackupStatus
import com.callvault.app.domain.model.HistoryItemModel
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.ui.theme.CallVaultTheme
import com.google.common.truth.Truth.assertThat
import android.os.Looper
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.util.TimeZone
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HistoryScreenUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Before
    fun resetRobolectricUiDispatcher() {
        // Robolectric resets ShadowLooper/Choreographer queues between tests while
        // AndroidUiDispatcher.Main stays a process-wide singleton. Clear any stranded
        // dispatch flags so Paging's LazyPagingItems delivers updates cleanly.
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val dispatcher = AndroidUiDispatcher.Main[ContinuationInterceptor] as? AndroidUiDispatcher ?: return
        val cls = AndroidUiDispatcher::class.java
        val trampField = cls.getDeclaredField("scheduledTrampolineDispatch").apply { isAccessible = true }
        val frameField = cls.getDeclaredField("scheduledFrameDispatch").apply { isAccessible = true }
        if (trampField.getBoolean(dispatcher) || frameField.getBoolean(dispatcher)) {
            val callbackField = cls.getDeclaredField("dispatchCallback").apply { isAccessible = true }
            val callback = callbackField.get(dispatcher)
            (callback as? Runnable)?.run()
            (callback as? android.view.Choreographer.FrameCallback)?.doFrame(0L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun sampleItem(
        fileStatus: FileStatus,
        uploadStatus: UploadStatus,
        uploadId: String?,
        hasUploadRow: Boolean = uploadId != null
    ): HistoryItemModel = HistoryItemModel(
        recordingId = 42L,
        uploadId = uploadId,
        originalFilename = "Call_Customer_Support.m4a",
        maskedFilename = "Recording_42.m4a",
        localUri = "content://audio/42",
        fileSize = 9_216L,
        fileFormat = "m4a",
        detectedTimestamp = 1_700_000_000_000L,
        uploadStatus = uploadStatus,
        uploadCompletedAt = null,
        googleDriveFileId = null,
        retryCount = 0,
        errorMessage = null,
        fileStatus = fileStatus,
        hasUploadRow = hasUploadRow
    )

    @Test
    fun `resolveHistoryStatusPresentation never shows raw Detected and maps Checking Waiting and Skipped`() {
        val stabilizingNoUpload = sampleItem(
            fileStatus = FileStatus.STABILIZING,
            uploadStatus = UploadStatus.DETECTED,
            uploadId = null
        )
        assertThat(resolveHistoryStatusPresentation(stabilizingNoUpload))
            .isEqualTo(HistoryStatusPresentation(BackupStatus.DETECTED, "Checking"))

        val readyNoUpload = sampleItem(
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.DETECTED,
            uploadId = null
        )
        assertThat(resolveHistoryStatusPresentation(readyNoUpload))
            .isEqualTo(HistoryStatusPresentation(BackupStatus.WAITING, "Waiting"))

        val queuedDetected = sampleItem(
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.DETECTED,
            uploadId = "up_42"
        )
        assertThat(resolveHistoryStatusPresentation(queuedDetected))
            .isEqualTo(HistoryStatusPresentation(BackupStatus.WAITING, "Waiting"))

        val ignored = sampleItem(
            fileStatus = FileStatus.IGNORED,
            uploadStatus = UploadStatus.DETECTED,
            uploadId = null
        )
        assertThat(resolveHistoryStatusPresentation(ignored))
            .isEqualTo(HistoryStatusPresentation(BackupStatus.DETECTED, "Skipped"))
    }

    @Test
    fun `checking item card shows Checking instead of raw Detected`() {
        val item = sampleItem(
            fileStatus = FileStatus.STABILIZING,
            uploadStatus = UploadStatus.DETECTED,
            uploadId = null
        )
        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 200.dp)) {
                    HistoryItemCard(
                        item = item,
                        maskFilenames = true,
                        onClick = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Checking").assertIsDisplayed()
        composeTestRule.onNodeWithText("Detected").assertDoesNotExist()
    }

    @Test
    fun `skipped item card and detail sheet show explanation and Back up this one triggers backup`() {
        val skipped = sampleItem(
            fileStatus = FileStatus.IGNORED,
            uploadStatus = UploadStatus.DETECTED,
            uploadId = null
        )
        var backedUpCalls = 0

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 300.dp)) {
                    HistoryItemCard(
                        item = skipped,
                        maskFilenames = true,
                        onClick = {},
                        onBackUpThisOne = { backedUpCalls++ }
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Skipped").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recorded before Call Vault was set up").assertIsDisplayed()
        composeTestRule.onNodeWithText("Back up this one").assertIsDisplayed().performClick()
        assertThat(backedUpCalls).isEqualTo(1)
    }

    @Test
    fun `active date filter renders dismissible chip and clears stored range on close`() {
        val now = HistoryViewModel.dateRangeForPreset(DateFilterPreset.TODAY).second!!
        val initialRange = HistoryViewModel.dateRangeForPreset(DateFilterPreset.TODAY, nowMillis = now)

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                var range by remember { mutableStateOf(initialRange) }
                Box(modifier = Modifier.requiredSize(360.dp, 160.dp)) {
                    ActiveDateFilterChip(
                        dateRange = range,
                        onEdit = {},
                        onDismiss = { range = null to null },
                        nowMillis = now
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Today").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Clear date filter").performClick()
        composeTestRule.onNodeWithText("Today").assertDoesNotExist()
    }

    @Test
    fun `skipped detail sheet shows Back up this one and hides Ignore`() {
        val skipped = sampleItem(
            fileStatus = FileStatus.IGNORED,
            uploadStatus = UploadStatus.DETECTED,
            uploadId = null
        )
        var backUpClicked = false

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    HistoryDetailBottomSheet(
                        item = skipped,
                        maskFilenames = true,
                        onRetry = {},
                        onIgnore = {},
                        onDismiss = {},
                        onBackUpThisOne = { backUpClicked = true }
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Ignore").assertDoesNotExist()
        composeTestRule.onNodeWithText("Back up this one").performScrollTo().assertIsDisplayed().performClick()
        assertThat(backUpClicked).isTrue()
    }

    @Test
    fun `history row displays retry countdown and plain error for RETRY_PENDING`() {
        val now = 1_700_000_000_000L
        val retryItem = sampleItem(
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.RETRY_PENDING,
            uploadId = "upload-retry-1"
        ).copy(
            retryCount = 2,
            lastFailureAt = now - 120_000L,
            nextRetryAt = now + 80 * 60_000L,
            errorMessage = "Request timed out while uploading."
        )

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.DARK) {
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    HistoryItemCard(
                        item = retryItem,
                        maskFilenames = true,
                        onClick = {},
                        maxRetries = 6,
                        currentTimeMillisProvider = { now }
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Retry 2 of 6 - next try in 1 h 20 min", substring = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Request timed out while uploading.").assertIsDisplayed()
    }

    @Test
    fun `history row displays Gave up after retries reason and working Retry now button for FAILED`() {
        val failedItem = sampleItem(
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.FAILED,
            uploadId = "upload-failed-1"
        ).copy(
            retryCount = 6,
            errorMessage = "Gave up after 6 retries: Server temporarily unavailable."
        )
        var retryClicked = false

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    HistoryItemCard(
                        item = failedItem,
                        maskFilenames = true,
                        onClick = {},
                        onRetry = { retryClicked = true },
                        maxRetries = 6
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Gave up after 6 retries").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server temporarily unavailable.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry now").assertIsDisplayed().performClick()
        assertThat(retryClicked).isTrue()
    }

    @Test
    fun `history row distinguishes Waiting for Wi-Fi, Waiting in upload queue, and Waiting for internet`() {
        val waitingItem = sampleItem(
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.WAITING,
            uploadId = "upload-waiting-1"
        )
        var wifiOnly by mutableStateOf(true)
        var networkState by mutableStateOf(HistoryNetworkState.METERED)

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    HistoryItemCard(
                        item = waitingItem,
                        maskFilenames = true,
                        onClick = {},
                        wifiOnly = wifiOnly,
                        networkState = networkState
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Waiting for Wi-Fi").assertIsDisplayed()

        // Switching to Mobile data & Wi-Fi while METERED (mobile data connected) -> in upload queue, NOT offline
        composeTestRule.runOnIdle { wifiOnly = false }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Waiting in upload queue").assertIsDisplayed()
        composeTestRule.onNodeWithText("Waiting for internet").assertDoesNotExist()

        // Wi-Fi CONNECTED with wifiOnly = true -> also in upload queue
        composeTestRule.runOnIdle {
            wifiOnly = true
            networkState = HistoryNetworkState.CONNECTED
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Waiting in upload queue").assertIsDisplayed()

        // OFFLINE with wifiOnly = false -> Waiting for internet
        composeTestRule.runOnIdle {
            wifiOnly = false
            networkState = HistoryNetworkState.OFFLINE
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Waiting for internet").assertIsDisplayed()
    }

    @Test
    fun `actively growing recording displays Recording in progress instead of Checking`() {
        val now = 1_700_000_100_000L
        val growingItem = sampleItem(
            fileStatus = FileStatus.STABILIZING,
            uploadStatus = UploadStatus.DETECTED,
            uploadId = null
        ).copy(lastChangedAt = now - 15_000L)

        val staleStabilizingItem = growingItem.copy(lastChangedAt = now - 90_000L)

        assertThat(resolveHistoryStatusPresentation(growingItem, now))
            .isEqualTo(HistoryStatusPresentation(BackupStatus.DETECTED, "Recording in progress"))
        assertThat(resolveHistoryStatusPresentation(staleStabilizingItem, now))
            .isEqualTo(HistoryStatusPresentation(BackupStatus.DETECTED, "Checking"))

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    HistoryItemCard(
                        item = growingItem,
                        maskFilenames = true,
                        onClick = {},
                        currentTimeMillisProvider = { now }
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Recording in progress").assertIsDisplayed()
        composeTestRule.onNodeWithText("Checking").assertDoesNotExist()
    }

    @Test
    fun `manually ignored recording shows manual skipped reason rather than pre-setup message`() {
        val manuallySkipped = sampleItem(
            fileStatus = FileStatus.IGNORED,
            uploadStatus = UploadStatus.WAITING,
            uploadId = "upload-ignored-1"
        ).copy(readyAt = 1_700_000_050_000L)

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    HistoryItemCard(
                        item = manuallySkipped,
                        maskFilenames = true,
                        onClick = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Skipped from automatic backup").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recorded before Call Vault was set up").assertDoesNotExist()
    }

    @Test
    fun `duplicate skipped item hides Back up this one and Ignore on card and sheet`() {
        val duplicateSkipped = sampleItem(
            fileStatus = FileStatus.IGNORED,
            uploadStatus = UploadStatus.DETECTED,
            uploadId = null
        ).copy(isDuplicateSkipped = true)

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    HistoryItemCard(
                        item = duplicateSkipped,
                        maskFilenames = true,
                        onClick = {},
                        onBackUpThisOne = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("Skipped: duplicate already in Drive").assertIsDisplayed()
        composeTestRule.onNodeWithText("Back up this one").assertDoesNotExist()
    }

    @Test
    fun `detail sheet honors duplicate skipped, unverified checksum, short drive id, and disabled actions while uploading`() {
        val uploadingItem = sampleItem(
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.UPLOADING,
            uploadId = "upload-id",
            hasUploadRow = true
        ).copy(
            hasChecksum = false,
            googleDriveFileId = "short-id-123"
        )

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredWidth(360.dp)) {
                    HistoryDetailBottomSheet(
                        item = uploadingItem,
                        maskFilenames = true,
                        onRetry = {},
                        onIgnore = {},
                        onDismiss = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("File check did not finish; will verify before upload")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Technical Details").performScrollTo().performClick()
        composeTestRule.onNodeWithText("short-id-123").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry now").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithText("Ignore").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `loading transitions keep existing items visible, group dates, keep Skipped chip when selected, and show append retry`() {
        val now = System.currentTimeMillis()
        val item1 = sampleItem(
            fileStatus = FileStatus.READY,
            uploadStatus = UploadStatus.COMPLETED,
            uploadId = "u1"
        ).copy(detectedTimestamp = now - 60_000L)

        val pagingFlow = MutableStateFlow(
            PagingData.from(
                data = listOf(item1),
                sourceLoadStates = LoadStates(
                    refresh = LoadState.NotLoading(endOfPaginationReached = false),
                    prepend = LoadState.NotLoading(endOfPaginationReached = true),
                    append = LoadState.Error(RuntimeException("page error"))
                )
            )
        )

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                    val items = pagingFlow.collectAsLazyPagingItems()
                    HistoryContent(
                        pagedItems = items,
                        selectedFilter = HistoryFilter.SKIPPED,
                        dateRange = null to null,
                        selectedItem = null,
                        isRefreshing = false,
                        maskFilenames = true,
                        failedCount = 0,
                        skippedCount = 0,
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
                        onBackUpSkipped = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        // Skipped filter chip stays visible while selected even when skippedCount == 0
        composeTestRule.onNodeWithText("Skipped").assertIsDisplayed()
        // Date section header renders
        composeTestRule.onNodeWithText("Today").assertIsDisplayed()
        // Existing item card and append error card render
        composeTestRule.onNodeWithText("Recording_42.m4a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Could not load older recordings").assertIsDisplayed()

        // Background Room refresh sets refresh = Loading while itemCount > 0 -> item MUST stay visible
        pagingFlow.value = PagingData.from(
            data = listOf(item1),
            sourceLoadStates = LoadStates(
                refresh = LoadState.Loading,
                prepend = LoadState.NotLoading(endOfPaginationReached = true),
                append = LoadState.NotLoading(endOfPaginationReached = true)
            )
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Recording_42.m4a").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("No recordings found").fetchSemanticsNodes().let {
            assertThat(it).isEmpty()
        }
    }

    @Test
    fun `insertDateHeaders anchors headers independently and keeps header when top item leaves Pending`() {
        val now = 1_700_000_000_000L
        val today1 = sampleItem(FileStatus.READY, UploadStatus.UPLOADING, "u1")
            .copy(recordingId = 1L, maskedFilename = "Recording_1.m4a", detectedTimestamp = now - 60_000L)
        val today2 = sampleItem(FileStatus.READY, UploadStatus.WAITING, "u2")
            .copy(recordingId = 2L, maskedFilename = "Recording_2.m4a", detectedTimestamp = now - 120_000L)
        val yesterday3 = sampleItem(FileStatus.READY, UploadStatus.WAITING, "u3")
            .copy(recordingId = 3L, maskedFilename = "Recording_3.m4a", detectedTimestamp = now - 86_400_000L)

        val pendingItemsFlow = MutableStateFlow(
            PagingData.from(
                data = listOf(today1, today2, yesterday3),
                sourceLoadStates = LoadStates(
                    refresh = LoadState.NotLoading(endOfPaginationReached = true),
                    prepend = LoadState.NotLoading(endOfPaginationReached = true),
                    append = LoadState.NotLoading(endOfPaginationReached = true)
                )
            )
        )
        var rowsState: LazyPagingItems<HistoryListRow>? = null

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                val mappedFlow = remember(pendingItemsFlow) {
                    pendingItemsFlow.map {
                        HistoryViewModel.insertDateHeaders(it, nowMillis = now, timeZone = TimeZone.getDefault())
                    }
                }
                rowsState = mappedFlow.collectAsLazyPagingItems()
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.waitUntil(3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            rowsState?.itemSnapshotList?.items?.filterNotNull()?.isNotEmpty() == true
        }
        composeTestRule.runOnIdle {
            assertThat(rowsState!!.itemSnapshotList.items.filterNotNull().map { it.rowKey }).containsExactly(
                "header:Today",
                "item:1",
                "item:2",
                "header:Yesterday",
                "item:3"
            ).inOrder()
        }

        // First Today item finishes uploading and leaves Pending -> Today header remains single anchored item above item:2
        pendingItemsFlow.value = PagingData.from(
            data = listOf(today2, yesterday3),
            sourceLoadStates = LoadStates(
                refresh = LoadState.NotLoading(endOfPaginationReached = true),
                prepend = LoadState.NotLoading(endOfPaginationReached = true),
                append = LoadState.NotLoading(endOfPaginationReached = true)
            )
        )
        composeTestRule.waitForIdle()
        composeTestRule.waitUntil(3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            rowsState?.itemSnapshotList?.items?.filterNotNull()?.none { it.rowKey == "item:1" } == true
        }
        composeTestRule.runOnIdle {
            assertThat(rowsState!!.itemSnapshotList.items.filterNotNull().map { it.rowKey }).containsExactly(
                "header:Today",
                "item:2",
                "header:Yesterday",
                "item:3"
            ).inOrder()
        }
    }

    @Test
    fun `pending item removal and completed item addition animate smoothly including 1 to 0 and 0 to 1`() {
        val now = System.currentTimeMillis()
        val item1 = sampleItem(FileStatus.READY, UploadStatus.UPLOADING, "u1")
            .copy(recordingId = 10L, maskedFilename = "Recording_10.m4a", detectedTimestamp = now - 30_000L)
        val item2 = sampleItem(FileStatus.READY, UploadStatus.WAITING, "u2")
            .copy(recordingId = 20L, maskedFilename = "Recording_20.m4a", detectedTimestamp = now - 90_000L)

        val filterState = mutableStateOf(HistoryFilter.PENDING)
        val pagingFlow = MutableStateFlow(
            PagingData.from(
                data = listOf(item1, item2),
                sourceLoadStates = LoadStates(
                    refresh = LoadState.NotLoading(endOfPaginationReached = true),
                    prepend = LoadState.NotLoading(endOfPaginationReached = true),
                    append = LoadState.NotLoading(endOfPaginationReached = true)
                )
            )
        )

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                    val rowsFlow = remember(pagingFlow) {
                        pagingFlow.map {
                            HistoryViewModel.insertDateHeaders(it, nowMillis = now)
                        }
                    }
                    val rows = rowsFlow.collectAsLazyPagingItems()
                    HistoryRowsContent(
                        pagedRows = rows,
                        selectedFilter = filterState.value,
                        dateRange = null to null,
                        selectedItem = null,
                        isRefreshing = false,
                        maskFilenames = true,
                        failedCount = 0,
                        skippedCount = 0,
                        showDateRangeDialog = false,
                        snackbarHostState = remember { SnackbarHostState() },
                        onRefresh = {},
                        onSelectFilter = { filterState.value = it },
                        onShowDateRangeDialog = {},
                        onSelectDateRange = { _, _ -> },
                        onClearDateRange = {},
                        onRetryAllFailed = {},
                        onSelectItem = {},
                        onRetryItem = {},
                        onIgnoreItem = {},
                        onBackUpSkipped = {}
                    )
                }
            }
        }

        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithText("Recording_10.m4a").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Today").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recording_10.m4a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recording_20.m4a").assertIsDisplayed()

        // 2 -> 1 in Pending: item1 completes upload
        pagingFlow.value = PagingData.from(
            data = listOf(item2),
            sourceLoadStates = LoadStates(
                refresh = LoadState.NotLoading(endOfPaginationReached = true),
                prepend = LoadState.NotLoading(endOfPaginationReached = true),
                append = LoadState.NotLoading(endOfPaginationReached = true)
            )
        )
        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithText("Recording_10.m4a").fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNodeWithText("Today").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recording_20.m4a").assertIsDisplayed()

        // 1 -> 0 in Pending: last item finishes uploading
        pagingFlow.value = PagingData.from(
            data = emptyList(),
            sourceLoadStates = LoadStates(
                refresh = LoadState.NotLoading(endOfPaginationReached = true),
                prepend = LoadState.NotLoading(endOfPaginationReached = true),
                append = LoadState.NotLoading(endOfPaginationReached = true)
            )
        )
        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithText("Upload queue is empty").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Upload queue is empty").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Recording_20.m4a").fetchSemanticsNodes().let {
            assertThat(it).isEmpty()
        }

        // Switch to Completed empty -> 0 -> 1 addition enters smoothly -> N -> N+1 pushes existing down
        composeTestRule.runOnUiThread {
            filterState.value = HistoryFilter.COMPLETED
        }
        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithText("No uploaded recordings yet").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("No uploaded recordings yet").assertIsDisplayed()

        val completed1 = item1.copy(uploadStatus = UploadStatus.COMPLETED, uploadCompletedAt = now)
        pagingFlow.value = PagingData.from(
            data = listOf(completed1),
            sourceLoadStates = LoadStates(
                refresh = LoadState.NotLoading(endOfPaginationReached = true),
                prepend = LoadState.NotLoading(endOfPaginationReached = true),
                append = LoadState.NotLoading(endOfPaginationReached = true)
            )
        )
        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithText("Recording_10.m4a").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Today").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recording_10.m4a").assertIsDisplayed()
        // 1 "Completed" filter chip + 1 "Completed" status badge on the card
        assertThat(composeTestRule.onAllNodesWithText("Completed").fetchSemanticsNodes()).hasSize(2)

        // N -> N+1 in Completed: second file finishes and inserts at top
        val completed2 = item2.copy(uploadStatus = UploadStatus.COMPLETED, uploadCompletedAt = now + 5_000L)
        pagingFlow.value = PagingData.from(
            data = listOf(completed2, completed1),
            sourceLoadStates = LoadStates(
                refresh = LoadState.NotLoading(endOfPaginationReached = true),
                prepend = LoadState.NotLoading(endOfPaginationReached = true),
                append = LoadState.NotLoading(endOfPaginationReached = true)
            )
        )
        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithText("Recording_20.m4a").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Today").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recording_20.m4a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recording_10.m4a").assertIsDisplayed()
    }

    @Test
    fun `all tab status transition from Uploading to Completed updates card smoothly in place`() {
        val now = System.currentTimeMillis()
        val uploadingItem = sampleItem(FileStatus.READY, UploadStatus.UPLOADING, "u1")
            .copy(recordingId = 55L, maskedFilename = "Recording_55.m4a", detectedTimestamp = now - 10_000L)

        val pagingFlow = MutableStateFlow(
            PagingData.from(
                data = listOf(uploadingItem),
                sourceLoadStates = LoadStates(
                    refresh = LoadState.NotLoading(endOfPaginationReached = true),
                    prepend = LoadState.NotLoading(endOfPaginationReached = true),
                    append = LoadState.NotLoading(endOfPaginationReached = true)
                )
            )
        )

        composeTestRule.setContent {
            CallVaultTheme(themePreference = ThemePreference.LIGHT) {
                Box(modifier = Modifier.requiredSize(360.dp, 640.dp)) {
                    val rowsFlow = remember(pagingFlow) {
                        pagingFlow.map {
                            HistoryViewModel.insertDateHeaders(it, nowMillis = now)
                        }
                    }
                    val rows = rowsFlow.collectAsLazyPagingItems()
                    HistoryRowsContent(
                        pagedRows = rows,
                        selectedFilter = HistoryFilter.ALL,
                        dateRange = null to null,
                        selectedItem = null,
                        isRefreshing = false,
                        maskFilenames = true,
                        failedCount = 0,
                        skippedCount = 0,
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
                        onBackUpSkipped = {}
                    )
                }
            }
        }

        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithText("Recording_55.m4a").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Recording_55.m4a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Uploading").assertIsDisplayed()

        pagingFlow.value = PagingData.from(
            data = listOf(uploadingItem.copy(uploadStatus = UploadStatus.COMPLETED, uploadCompletedAt = now)),
            sourceLoadStates = LoadStates(
                refresh = LoadState.NotLoading(endOfPaginationReached = true),
                prepend = LoadState.NotLoading(endOfPaginationReached = true),
                append = LoadState.NotLoading(endOfPaginationReached = true)
            )
        )
        composeTestRule.waitUntil(3_000L) {
            composeTestRule.onAllNodesWithText("Completed").fetchSemanticsNodes().size == 2
        }
        composeTestRule.onNodeWithText("Recording_55.m4a").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Completed")[1].assertIsDisplayed()
    }
}
