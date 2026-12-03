package com.callvault.app.domain.repository

import androidx.paging.PagingData
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.model.ActiveUploadProgress
import com.callvault.app.domain.model.DashboardCounters
import com.callvault.app.domain.model.HistoryItemModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

interface UploadRepository {
    suspend fun saveUpload(upload: UploadEntity)
    suspend fun updateUpload(upload: UploadEntity)

    val dashboardCounters: Flow<DashboardCounters>
    val lastBackupTimestamp: Flow<Long?>
    val skippedCount: Flow<Int>
    val failedRecordingsCount: Flow<Int>
        get() = dashboardCounters.map { it.failedCount }
    val activeUploadProgress: Flow<ActiveUploadProgress?>
        get() = flowOf(null)
    val recentCompletedBackups: Flow<List<HistoryItemModel>>
        get() = flowOf(emptyList())

    fun getPagedHistory(
        filterStatus: UploadStatus?,
        startDate: Long? = null,
        endDate: Long? = null
    ): Flow<PagingData<HistoryItemModel>>

    fun getPagedSkippedHistory(
        startDate: Long? = null,
        endDate: Long? = null
    ): Flow<PagingData<HistoryItemModel>>

    suspend fun retryUpload(uploadId: String)
    suspend fun retryOrQueueRecording(recordingId: Long): Boolean = false
    suspend fun retryAllFailedUploads(): Int
    suspend fun ignoreUpload(uploadId: String)
    suspend fun ignoreRecording(recordingId: Long)
    suspend fun unignoreUpload(uploadId: String)
    suspend fun unignoreRecording(recordingId: Long) {
        backUpSkippedRecording(recordingId)
    }
    suspend fun backUpSkippedRecording(recordingId: Long)
    suspend fun revertUnstartedPreSetupUploads(firstEnabledTs: Long): Int = 0

    suspend fun seedFakeData()
    suspend fun clearAll()
}
