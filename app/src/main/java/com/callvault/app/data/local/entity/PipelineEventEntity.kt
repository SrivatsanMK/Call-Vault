package com.callvault.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Privacy-safe audit entry describing a pipeline decision, state transition, or worker lifecycle event.
 * Never stores filenames, URIs, email addresses, phone numbers, or auth tokens.
 */
@Entity(
    tableName = "pipeline_events",
    indices = [
        Index(value = ["recordingId"]),
        Index(value = ["timestamp"]),
        Index(value = ["reasonCode"])
    ]
)
data class PipelineEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val recordingId: Long? = null,
    val timestamp: Long,
    val stage: String,
    val result: String,
    val reasonCode: String,
    val details: String? = null
)
