package com.callvault.app.domain.repository

import com.callvault.app.data.local.entity.RecordingEntity
import kotlinx.coroutines.flow.Flow

interface RecordingRepository {
    suspend fun saveRecording(recording: RecordingEntity): Long
    suspend fun getRecordingBySourceKey(sourceKey: String): RecordingEntity?
    fun getRecordingById(recordingId: Long): Flow<RecordingEntity?>
    suspend fun clearAll()
}
