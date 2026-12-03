package com.callvault.app.domain.model

import kotlinx.serialization.Serializable

enum class WorkerRunType(val key: String, val displayLabel: String) {
    CONTENT_TRIGGER("contentTrigger", "Content triggers"),
    CONTENT_TRIGGER_SKIPPED_UNRELATED("contentTriggerSkippedUnrelated", "Skipped unrelated"),
    RECONCILIATION("reconciliation", "Safety-net scans"),
    STABILITY_CHECK("stabilityCheck", "Stability checks"),
    UPLOAD("upload", "Upload jobs")
}

@Serializable
data class DailyWorkerRunCounts(
    val date: String,
    val contentTrigger: Int = 0,
    val contentTriggerSkippedUnrelated: Int = 0,
    val reconciliation: Int = 0,
    val stabilityCheck: Int = 0,
    val upload: Int = 0
) {
    val total: Int
        get() = contentTrigger + contentTriggerSkippedUnrelated + reconciliation + stabilityCheck + upload
}

data class BackgroundActivitySummary(
    val days: List<DailyWorkerRunCounts> = emptyList(),
    val totalContentTrigger: Int = 0,
    val totalContentTriggerSkippedUnrelated: Int = 0,
    val totalReconciliation: Int = 0,
    val totalStabilityCheck: Int = 0,
    val totalUpload: Int = 0,
    val lastWorkerRunTimestamp: Long = 0L
) {
    val totalRuns: Int
        get() = totalContentTrigger + totalReconciliation + totalStabilityCheck + totalUpload
}
