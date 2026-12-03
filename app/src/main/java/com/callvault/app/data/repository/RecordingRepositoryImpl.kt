package com.callvault.app.data.repository

import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.domain.repository.RecordingRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RecordingRepositoryImpl @Inject constructor(
    private val recordingDao: RecordingDao
) : RecordingRepository {

    override suspend fun saveRecording(recording: RecordingEntity): Long {
        return recordingDao.insert(recording)
    }

    override suspend fun getRecordingBySourceKey(sourceKey: String): RecordingEntity? {
        return recordingDao.getRecordingBySourceKey(sourceKey)
    }

    override fun getRecordingById(recordingId: Long): Flow<RecordingEntity?> {
        return recordingDao.getRecordingById(recordingId)
    }

    override suspend fun clearAll() {
        recordingDao.deleteAll()
    }
}
