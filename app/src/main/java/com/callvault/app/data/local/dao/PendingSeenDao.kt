package com.callvault.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.callvault.app.data.local.entity.PendingSeenEntity

@Dao
interface PendingSeenDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: PendingSeenEntity)

    @Query("SELECT mediaId FROM pending_seen ORDER BY mediaId ASC")
    suspend fun getAllMediaIds(): List<Long>

    @Query("SELECT * FROM pending_seen ORDER BY mediaId ASC")
    suspend fun getAll(): List<PendingSeenEntity>

    @Query("DELETE FROM pending_seen WHERE mediaId = :mediaId")
    suspend fun deleteByMediaId(mediaId: Long)

    @Query("DELETE FROM pending_seen WHERE lastSeenAt < :cutoffTimestamp")
    suspend fun deleteOlderThan(cutoffTimestamp: Long): Int

    @Query("DELETE FROM pending_seen")
    suspend fun deleteAll()
}
