package com.callvault.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Tracks MediaStore items observed while IS_PENDING = 1 so they are re-queried and picked up
 * once published (IS_PENDING = 0), even if their DATE_MODIFIED predates the last scan window.
 *
 * Strictly Zero-PII: stores only numeric MediaStore IDs and timestamps.
 */
@Entity(
    tableName = "pending_seen",
    indices = [Index(value = ["lastSeenAt"])]
)
data class PendingSeenEntity(
    @PrimaryKey
    val mediaId: Long,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val sourceType: String = "MEDIASTORE"
)
