package com.callvault.app.util

import com.callvault.app.domain.model.HistoryItemModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Privacy-safe timing instrumentation helper.
 * Logs only recording IDs, step names, and elapsed seconds relative to fileModifiedAt.
 */
object TimingLogger {
    const val TAG = "Timing"

    fun formatElapsedSeconds(baseMillis: Long?, eventMillis: Long?): String {
        if (baseMillis == null || baseMillis <= 0L || eventMillis == null || eventMillis <= 0L) {
            return "+?s"
        }
        val deltaSeconds = (eventMillis - baseMillis) / 1000L
        return if (deltaSeconds >= 0L) "+${deltaSeconds}s" else "${deltaSeconds}s"
    }

    fun formatStepMessage(
        recordingId: Long,
        step: String,
        fileModifiedAt: Long?,
        eventAt: Long
    ): String {
        val elapsed = formatElapsedSeconds(fileModifiedAt, eventAt)
        return "rec=$recordingId step=$step $elapsed"
    }

    fun logStep(
        recordingId: Long,
        step: String,
        fileModifiedAt: Long?,
        eventAt: Long
    ) {
        RedactingLogger.i(TAG, formatStepMessage(recordingId, step, fileModifiedAt, eventAt))
    }
}

/**
 * Formats plain-language timeline summaries and redacted text-only timing reports
 * for the History detail bottom sheet.
 */
object TimingReportFormatter {

    fun formatTimelineSummary(item: HistoryItemModel): String {
        val base = item.fileModifiedAt
        if (base == null || base <= 0L) {
            return "Timing data was not recorded for this item."
        }

        val parts = buildList {
            formatMilestoneClause("Detected", base, item.detectedAt)?.let(::add)
            formatMilestoneClause("Verified", base, item.readyAt)?.let(::add)
            formatMilestoneClause("Upload started", base, item.uploadStartedAt)?.let(::add)
            formatMilestoneClause("Finished", base, item.uploadCompletedAt)?.let(::add)
        }

        return if (parts.isEmpty()) {
            "Waiting for timing milestones…"
        } else {
            parts.joinToString(", ")
        }
    }

    fun formatStageBreakdown(item: HistoryItemModel): String? {
        val segments = buildList {
            formatDeltaSegment("Stabilize", item.detectedAt, item.readyAt)?.let(::add)
            formatDeltaSegment("Queue wait", item.uploadEnqueuedAt, item.uploadStartedAt)?.let(::add)
            formatDeltaSegment("Token", item.uploadStartedAt, item.tokenReadyAt)?.let(::add)
            formatDeltaSegment("Folder", item.tokenReadyAt, item.folderReadyAt)?.let(::add)
            formatDeltaSegment("Upload", item.folderReadyAt, item.uploadCompletedAt)?.let(::add)
        }
        return if (segments.isEmpty()) null else segments.joinToString(" • ")
    }

    fun buildRedactedReport(item: HistoryItemModel): String {
        val base = item.fileModifiedAt
        val raw = buildString {
            appendLine("Call Vault Timing Report (Redacted)")
            appendLine("Recording: #${item.recordingId}")
            appendLine(
                "Format: ${item.fileFormat.uppercase(Locale.US)} | " +
                    "Size: ${formatHumanFileSize(item.fileSize)} | " +
                    "Status: ${item.uploadStatus.name} | " +
                    "Retries: ${item.retryCount}"
            )
            appendLine("Source: ${item.sourceType?.name ?: "UNKNOWN"}")
            appendLine("Timeline: ${formatTimelineSummary(item)}")
            appendLine()
            appendLine("Timestamps (UTC):")
            appendStepLine("fileModifiedAt", item.fileModifiedAt, base)
            appendStepLine("detectedAt", item.detectedAt, base)
            appendStepLine("readyAt", item.readyAt, base)
            appendStepLine("uploadEnqueuedAt", item.uploadEnqueuedAt, base)
            appendStepLine("uploadStartedAt", item.uploadStartedAt, base)
            appendStepLine("tokenReadyAt", item.tokenReadyAt, base)
            appendStepLine("folderReadyAt", item.folderReadyAt, base)
            appendStepLine("uploadCompletedAt", item.uploadCompletedAt, base)
            if (item.lastFailureAt != null) {
                appendStepLine("lastFailureAt", item.lastFailureAt, base)
            }
            if (item.nextRetryAt != null) {
                appendStepLine("nextRetryAt", item.nextRetryAt, base)
            }
            appendLine()
            appendLine("Stage Gaps:")
            appendGapLine("fileModified -> detected", item.fileModifiedAt, item.detectedAt)
            appendGapLine("detected -> ready", item.detectedAt, item.readyAt)
            appendGapLine("ready -> uploadEnqueued", item.readyAt, item.uploadEnqueuedAt)
            appendGapLine("uploadEnqueued -> uploadStarted", item.uploadEnqueuedAt, item.uploadStartedAt)
            appendGapLine("uploadStarted -> tokenReady", item.uploadStartedAt, item.tokenReadyAt)
            appendGapLine("tokenReady -> folderReady", item.tokenReadyAt, item.folderReadyAt)
            appendGapLine("folderReady -> uploadCompleted", item.folderReadyAt, item.uploadCompletedAt)
            appendGapLine("total (fileModified -> uploadCompleted)", item.fileModifiedAt, item.uploadCompletedAt)
        }.trimEnd()

        return RedactingLogger.redact(raw)
    }

    private fun formatMilestoneClause(label: String, baseMillis: Long, eventMillis: Long?): String? {
        if (eventMillis == null || eventMillis <= 0L) return null
        val deltaSeconds = (eventMillis - baseMillis) / 1000L
        return if (deltaSeconds >= 0L) {
            "$label after ${deltaSeconds}s"
        } else {
            "$label ${-deltaSeconds}s before file finalized"
        }
    }

    private fun formatDeltaSegment(label: String, startMillis: Long?, endMillis: Long?): String? {
        if (startMillis == null || startMillis <= 0L || endMillis == null || endMillis <= 0L) return null
        val deltaSeconds = (endMillis - startMillis) / 1000L
        return "$label: ${deltaSeconds}s"
    }

    private fun StringBuilder.appendStepLine(label: String, ts: Long?, base: Long?) {
        if (ts == null || ts <= 0L) {
            appendLine("- $label: not recorded")
            return
        }
        val iso = formatUtcIso(ts)
        val offset = TimingLogger.formatElapsedSeconds(base, ts)
        appendLine("- $label: $iso ($offset)")
    }

    private fun StringBuilder.appendGapLine(label: String, start: Long?, end: Long?) {
        if (start == null || start <= 0L || end == null || end <= 0L) {
            appendLine("- $label: pending")
            return
        }
        val deltaMs = end - start
        val deltaSec = deltaMs / 1000L
        appendLine("- $label: ${deltaSec}s (${deltaMs}ms)")
    }

    private fun formatUtcIso(epochMillis: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(epochMillis))
    }

    private fun formatHumanFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }
}
