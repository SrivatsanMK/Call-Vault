package com.callvault.app.domain.repository

import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.WorkerRunType
import kotlinx.coroutines.flow.Flow

interface BackgroundActivityRepository {
    fun observeLast7Days(): Flow<BackgroundActivitySummary>
    suspend fun recordWorkerRun(type: WorkerRunType)
    suspend fun getLastWorkerRunTimestamp(): Long = 0L
}
