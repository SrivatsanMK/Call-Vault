package com.callvault.app.data.local.entity

import androidx.room.Embedded
import androidx.room.Relation

/**
 * Data class representing a recording and its associated Google Drive upload state.
 */
data class RecordingWithUpload(
    @Embedded
    val recording: RecordingEntity,

    @Relation(
        parentColumn = "recordingId",
        entityColumn = "recordingId"
    )
    val upload: UploadEntity?
)
