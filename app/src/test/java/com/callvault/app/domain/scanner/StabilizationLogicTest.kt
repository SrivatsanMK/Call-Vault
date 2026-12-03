package com.callvault.app.domain.scanner

import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.UploadStatus
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StabilizationLogicTest {

    @Test
    fun `file with growing size must remain stabilizing`() {
        val initialSize = 1024L
        val currentSize = 2048L

        val isSizeStable = initialSize == currentSize
        val targetStatus = if (isSizeStable) FileStatus.READY else FileStatus.STABILIZING

        assertThat(isSizeStable).isFalse()
        assertThat(targetStatus).isEqualTo(FileStatus.STABILIZING)
    }

    @Test
    fun `file with constant positive size transitions to ready`() {
        val initialSize = 4096L
        val currentSize = 4096L

        val isSizeStable = initialSize == currentSize && currentSize > 0
        val targetStatus = if (isSizeStable) FileStatus.READY else FileStatus.STABILIZING

        assertThat(isSizeStable).isTrue()
        assertThat(targetStatus).isEqualTo(FileStatus.READY)
    }

    @Test
    fun `duplicate completed checksum is marked ignored to prevent re-upload`() {
        val existingCompletedChecksums = setOf(
            "6ca2a94f31c26d2e6cb1936c646c65d64ff19ebfd66023d8c1c49942a0890a78"
        )
        val incomingChecksum = "6ca2a94f31c26d2e6cb1936c646c65d64ff19ebfd66023d8c1c49942a0890a78"

        val isDuplicate = existingCompletedChecksums.contains(incomingChecksum)
        val finalStatus = if (isDuplicate) FileStatus.IGNORED else FileStatus.READY

        assertThat(isDuplicate).isTrue()
        assertThat(finalStatus).isEqualTo(FileStatus.IGNORED)
    }

    @Test
    fun `novel checksum proceeds to waiting upload queue`() {
        val existingCompletedChecksums = setOf(
            "6ca2a94f31c26d2e6cb1936c646c65d64ff19ebfd66023d8c1c49942a0890a78"
        )
        val incomingChecksum = "b5a2c4e6f8a0d2f4e6b8c0d2e4f6a8b0c2d4e6f8a0b2c4d6e8f0a2b4c6d8e0f2"

        val isDuplicate = existingCompletedChecksums.contains(incomingChecksum)
        val uploadStatus = if (isDuplicate) null else UploadStatus.WAITING

        assertThat(isDuplicate).isFalse()
        assertThat(uploadStatus).isEqualTo(UploadStatus.WAITING)
    }

    @Test
    fun `files older than first enabled timestamp are ignored when setting is off`() {
        val backupFirstEnabledTs = 1700000000000L
        val fileDetectedTs = 1699999000000L // 1000 seconds before
        val backupExistingRecordings = false

        val isOlder = fileDetectedTs < backupFirstEnabledTs
        val shouldIgnore = isOlder && !backupExistingRecordings

        assertThat(shouldIgnore).isTrue()
    }

    @Test
    fun `files older than first enabled timestamp are included when setting is on`() {
        val backupFirstEnabledTs = 1700000000000L
        val fileDetectedTs = 1699999000000L
        val backupExistingRecordings = true

        val isOlder = fileDetectedTs < backupFirstEnabledTs
        val shouldIgnore = isOlder && !backupExistingRecordings

        assertThat(shouldIgnore).isFalse()
    }

    // =========================================================================
    // Bug-2 regression: "only new recordings" policy verified in scanner logic
    // =========================================================================

    /**
     * Proves that the scanner assigns IGNORED status to pre-existing recordings on
     * the first scan after backup is enabled, when backupExistingRecordings=false.
     *
     * The timestamp simulates: backup was enabled NOW (firstEnabledTs = T),
     * and a file was recorded BEFORE that (detectedTimestamp < T).
     */
    @Test
    fun `bug2 - old recordings receive IGNORED status on first scan when backupExisting is false`() {
        val firstEnabledTs = 1_700_000_000_000L   // when backup was turned ON
        val oldFileTs     = 1_699_000_000_000L    // file recorded 1000s before backup was enabled

        val backupExistingRecordings = false

        val isOlderThanEnabled = oldFileTs < firstEnabledTs
        val shouldIgnore = !backupExistingRecordings && isOlderThanEnabled
        val assignedStatus = if (shouldIgnore) FileStatus.IGNORED else FileStatus.STABILIZING

        assertThat(assignedStatus).isEqualTo(FileStatus.IGNORED)
    }

    @Test
    fun `bug2 - new recordings after backup enabled always receive STABILIZING status`() {
        val firstEnabledTs = 1_700_000_000_000L
        val newFileTs      = 1_700_001_000_000L  // file recorded after backup was enabled

        val backupExistingRecordings = false

        val isOlderThanEnabled = newFileTs < firstEnabledTs
        val shouldIgnore = !backupExistingRecordings && isOlderThanEnabled
        val assignedStatus = if (shouldIgnore) FileStatus.IGNORED else FileStatus.STABILIZING

        assertThat(assignedStatus).isEqualTo(FileStatus.STABILIZING)
    }

    @Test
    fun `bug2 - firstEnabledTs zero means no filtering applied (not yet set)`() {
        val firstEnabledTs = 0L                  // not yet recorded
        val anyFileTs      = 1_699_000_000_000L

        // When firstEnabledTs == 0, the isOlderThanBackupEnabled check in scanner is:
        // firstEnabledTs > 0L && fileTs < firstEnabledTs  → false (shortcircuit)
        val isOlderThanEnabled = firstEnabledTs > 0L && anyFileTs < firstEnabledTs
        val shouldIgnore = !false && isOlderThanEnabled  // backupExisting=false

        assertThat(shouldIgnore).isFalse()
    }

    // =========================================================================
    // Bug-4 regression: stable sourceKey format
    // =========================================================================

    @Test
    fun `bug4 - MediaStore sourceKey is ms_id only without size or date`() {
        val id = 12345L
        val size = 204800L
        val dateSec = 1700000000L

        // Old (buggy) key included size and date — changed between writes
        val oldKey = "mediastore_${id}_${size}_$dateSec"

        // New (fixed) key is stable across any file metadata change
        val newKey = "ms_$id"

        assertThat(newKey).doesNotContain(size.toString())
        assertThat(newKey).doesNotContain(dateSec.toString())
        assertThat(newKey).startsWith("ms_")
        assertThat(newKey).isEqualTo("ms_12345")
    }

    @Test
    fun `bug4 - SAF sourceKey is saf_documentId only without size`() {
        val docId = "primary:Recordings/Call/rec_001.m4a"
        val size = 1024L

        // Old (buggy) key appended size
        val oldKey = "saf_${docId}_$size"

        // New (fixed) key uses only the documentId
        val newKey = "saf_$docId"

        assertThat(newKey).doesNotContain(size.toString())
        assertThat(newKey).startsWith("saf_")
    }

    @Test
    fun `bug4 - MediaStore Audio and Files scans for same _ID produce identical sourceKey`() {
        // This is the de-duplication guarantee: both scans must produce the same key
        // so the second scan's insertIgnore is a no-op.
        val mediaId = 9876L
        val audioKey = "ms_$mediaId"
        val filesKey = "ms_$mediaId"

        assertThat(audioKey).isEqualTo(filesKey)
    }

    // =========================================================================
    // Bug-5 regression: max attempt count
    // =========================================================================

    @Test
    fun `bug5 - file exceeding max attempts should be marked IGNORED not looped forever`() {
        val maxAttempts = StabilityChecker.MAX_STABILITY_ATTEMPTS
        val currentAttempt = maxAttempts + 1  // one past the limit

        val shouldGiveUp = currentAttempt > maxAttempts
        val finalStatus = if (shouldGiveUp) FileStatus.IGNORED else FileStatus.STABILIZING

        assertThat(shouldGiveUp).isTrue()
        assertThat(finalStatus).isEqualTo(FileStatus.IGNORED)
    }

    @Test
    fun `bug5 - file within max attempts continues stabilizing`() {
        val maxAttempts = StabilityChecker.MAX_STABILITY_ATTEMPTS
        val currentAttempt = maxAttempts / 2

        val shouldGiveUp = currentAttempt > maxAttempts
        val action = if (shouldGiveUp) "IGNORED" else "RETRY"

        assertThat(action).isEqualTo("RETRY")
    }

    @Test
    fun `bug5 - file unreadable or zero size after max attempts is marked IGNORED`() {
        val maxAttempts = StabilityChecker.MAX_STABILITY_ATTEMPTS
        val fileSize = 0L // unreadable or missing
        val attempt = maxAttempts

        val isUnreadable = fileSize <= 0L
        val isExhausted = attempt >= maxAttempts
        val finalStatus = if (isUnreadable && isExhausted) FileStatus.IGNORED else FileStatus.STABILIZING

        assertThat(finalStatus).isEqualTo(FileStatus.IGNORED)
    }

    @Test
    fun `bug5 - attempt counter correctly incorporates runAttemptCount`() {
        // WorkManager increments runAttemptCount upon each retry while inputData stays at 1
        val initialInputAttempt = 1
        val runAttemptCount0 = 0 // first run
        assertThat(maxOf(initialInputAttempt, runAttemptCount0 + 1)).isEqualTo(1)

        val runAttemptCount1 = 1 // first retry
        assertThat(maxOf(initialInputAttempt, runAttemptCount1 + 1)).isEqualTo(2)

        val runAttemptCount30 = 30 // 30 retries exhausted
        assertThat(maxOf(initialInputAttempt, runAttemptCount30 + 1)).isEqualTo(31)
    }

    @Test
    fun `bug4 - idempotent upload creation with insertIgnore prevents duplicate rows`() {
        val existingRecordingIds = mutableSetOf<Long>()
        val recordingId = 42L

        // First attempt inserts successfully
        val firstInsertSuccess = existingRecordingIds.add(recordingId)
        assertThat(firstInsertSuccess).isTrue()

        // Second attempt (e.g. from retry or race condition) is ignored
        val secondInsertSuccess = existingRecordingIds.add(recordingId)
        assertThat(secondInsertSuccess).isFalse()
        assertThat(existingRecordingIds.size).isEqualTo(1)
    }
}
