package com.callvault.app.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BackupStatusTest {

    @Test
    fun `verifies all six required status states exist with display names`() {
        val statuses = BackupStatus.entries.map { it.name }
        assertThat(statuses).containsExactly(
            "DETECTED",
            "WAITING",
            "UPLOADING",
            "COMPLETED",
            "FAILED",
            "RETRY_PENDING"
        )
    }

    @Test
    fun `terminal states correctly identified`() {
        assertThat(BackupStatus.COMPLETED.isTerminal).isTrue()
        assertThat(BackupStatus.FAILED.isTerminal).isTrue()
        assertThat(BackupStatus.UPLOADING.isTerminal).isFalse()
        assertThat(BackupStatus.WAITING.isTerminal).isFalse()
        assertThat(BackupStatus.DETECTED.isTerminal).isFalse()
        assertThat(BackupStatus.RETRY_PENDING.isTerminal).isFalse()
    }

    @Test
    fun `pending or active states correctly identified`() {
        assertThat(BackupStatus.DETECTED.isPendingOrActive).isTrue()
        assertThat(BackupStatus.WAITING.isPendingOrActive).isTrue()
        assertThat(BackupStatus.UPLOADING.isPendingOrActive).isTrue()
        assertThat(BackupStatus.RETRY_PENDING.isPendingOrActive).isTrue()
        assertThat(BackupStatus.COMPLETED.isPendingOrActive).isFalse()
        assertThat(BackupStatus.FAILED.isPendingOrActive).isFalse()
    }
}
