package com.callvault.app.util

import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.model.HistoryItemModel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TimingLoggerTest {

    @Test
    fun `formatStepMessage matches rec id step and elapsed seconds format`() {
        val base = 1_700_000_000_000L
        val readyAt = base + 47_250L

        val message = TimingLogger.formatStepMessage(
            recordingId = 12L,
            step = "READY",
            fileModifiedAt = base,
            eventAt = readyAt
        )

        assertThat(message).isEqualTo("rec=12 step=READY +47s")
    }

    @Test
    fun `logStep uses Timing tag and never logs sensitive values`() {
        val recorded = mutableListOf<Pair<String, String>>()
        val previousPrinter = RedactingLogger.printer
        RedactingLogger.printer = object : RedactingLogger.LogPrinter {
            override fun print(priority: Int, tag: String, message: String, throwable: Throwable?) {
                recorded.add(tag to message)
            }
        }

        try {
            val base = 1_700_000_000_000L
            TimingLogger.logStep(12L, "READY", base, base + 47_000L)
        } finally {
            RedactingLogger.printer = previousPrinter
        }

        assertThat(recorded).containsExactly("Timing" to "rec=12 step=READY +47s")
    }

    @Test
    fun `formatTimelineSummary outputs plain words gaps for completed recording`() {
        val base = 1_700_000_000_000L
        val item = sampleItem(
            base = base,
            detectedAt = base + 6_000L,
            readyAt = base + 44_000L,
            uploadEnqueuedAt = base + 45_000L,
            uploadStartedAt = base + 71_000L,
            tokenReadyAt = base + 72_000L,
            folderReadyAt = base + 73_000L,
            uploadCompletedAt = base + 83_000L
        )

        val summary = TimingReportFormatter.formatTimelineSummary(item)

        assertThat(summary).isEqualTo(
            "Detected after 6s, Verified after 44s, Upload started after 71s, Finished after 83s"
        )
    }

    @Test
    fun `formatTimelineSummary handles in-progress and missing fileModifiedAt items gracefully`() {
        val base = 1_700_000_000_000L
        val partial = sampleItem(
            base = base,
            detectedAt = base + 6_000L,
            readyAt = base + 44_000L,
            uploadEnqueuedAt = base + 45_000L,
            uploadStartedAt = null,
            tokenReadyAt = null,
            folderReadyAt = null,
            uploadCompletedAt = null,
            status = UploadStatus.WAITING
        )

        assertThat(TimingReportFormatter.formatTimelineSummary(partial))
            .isEqualTo("Detected after 6s, Verified after 44s")

        val legacy = partial.copy(fileModifiedAt = null)
        assertThat(TimingReportFormatter.formatTimelineSummary(legacy))
            .isEqualTo("Timing data was not recorded for this item.")
    }

    @Test
    fun `buildRedactedReport includes all timing steps without leaking PII or redacting timestamps`() {
        val base = 1_700_000_000_000L
        val item = sampleItem(
            base = base,
            detectedAt = base + 6_000L,
            readyAt = base + 44_000L,
            uploadEnqueuedAt = base + 45_000L,
            uploadStartedAt = base + 71_000L,
            tokenReadyAt = base + 72_000L,
            folderReadyAt = base + 73_000L,
            uploadCompletedAt = base + 83_000L
        )

        val report = TimingReportFormatter.buildRedactedReport(item)

        assertThat(report).contains("Call Vault Timing Report (Redacted)")
        assertThat(report).contains("Recording: #12")
        assertThat(report).contains("Detected after 6s, Verified after 44s, Upload started after 71s, Finished after 83s")
        assertThat(report).contains("fileModifiedAt:")
        assertThat(report).contains("detectedAt:")
        assertThat(report).contains("readyAt:")
        assertThat(report).contains("uploadEnqueuedAt:")
        assertThat(report).contains("uploadStartedAt:")
        assertThat(report).contains("tokenReadyAt:")
        assertThat(report).contains("folderReadyAt:")
        assertThat(report).contains("uploadCompletedAt:")
        assertThat(report).contains("(+83s)")
        assertThat(report).contains("uploadEnqueued -> uploadStarted: 26s (26000ms)")

        // Ensure timestamps and size were NOT falsely flagged by RedactingLogger phone/token regex
        assertThat(report).doesNotContain("[REDACTED_")

        // Ensure sensitive fields from HistoryItemModel are NEVER present
        assertThat(report).doesNotContain("SecretContact")
        assertThat(report).doesNotContain("5551234567")
        assertThat(report).doesNotContain("content://")
        assertThat(report).doesNotContain("1DriveFileSecret999")
        assertThat(report).doesNotContain("alice@example.com")
    }

    private fun sampleItem(
        base: Long?,
        detectedAt: Long?,
        readyAt: Long?,
        uploadEnqueuedAt: Long?,
        uploadStartedAt: Long?,
        tokenReadyAt: Long?,
        folderReadyAt: Long?,
        uploadCompletedAt: Long?,
        status: UploadStatus = UploadStatus.COMPLETED
    ) = HistoryItemModel(
        recordingId = 12L,
        uploadId = "123e4567-e89b-12d3-a456-426614174000",
        originalFilename = "Call_SecretContact_+15551234567_alice@example.com.m4a",
        maskedFilename = "Recording_12.m4a",
        localUri = "content://media/external/audio/media/999",
        fileSize = 3_450_000L,
        fileFormat = "m4a",
        detectedTimestamp = base ?: 1_700_000_000_000L,
        uploadStatus = status,
        uploadCompletedAt = uploadCompletedAt,
        googleDriveFileId = "1DriveFileSecret999",
        retryCount = 0,
        errorMessage = "Secret error with content://foo/bar.m4a",
        sourceType = SourceType.MEDIASTORE,
        fileModifiedAt = base,
        detectedAt = detectedAt,
        readyAt = readyAt,
        uploadEnqueuedAt = uploadEnqueuedAt,
        uploadStartedAt = uploadStartedAt,
        tokenReadyAt = tokenReadyAt,
        folderReadyAt = folderReadyAt
    )
}
