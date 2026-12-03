package com.callvault.app.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DashboardCountersTest {

    @Test
    fun `backup percentage returns 100 percent when total is zero`() {
        val counters = DashboardCounters(totalRecordings = 0, uploadedCount = 0)
        assertThat(counters.backupPercentage).isEqualTo(1.0f)
    }

    @Test
    fun `backup percentage calculates accurately for partial uploads`() {
        val counters = DashboardCounters(
            totalRecordings = 10,
            uploadedCount = 7,
            pendingCount = 2,
            failedCount = 1
        )
        assertThat(counters.backupPercentage).isEqualTo(0.7f)
        assertThat(counters.isAllProtected).isFalse()
    }

    @Test
    fun `isAllProtected is true only when pending and failed are zero`() {
        val allProtected = DashboardCounters(
            totalRecordings = 20,
            uploadedCount = 20,
            pendingCount = 0,
            failedCount = 0
        )
        assertThat(allProtected.isAllProtected).isTrue()
        assertThat(allProtected.backupPercentage).isEqualTo(1.0f)
    }

    @Test
    fun `backup percentage computes completed over completed plus pending plus failed regardless of totalRecordings`() {
        val counters = DashboardCounters(
            totalRecordings = 10, // e.g. includes extra ignored rows
            uploadedCount = 3,
            pendingCount = 1,
            failedCount = 0
        )
        assertThat(counters.backupPercentage).isEqualTo(0.75f)
    }

    @Test
    fun `backup percentage handles mixed completed pending and failed with ignored total`() {
        val counters = DashboardCounters(
            totalRecordings = 99,
            uploadedCount = 1,
            pendingCount = 1,
            failedCount = 1
        )
        assertThat(counters.backupPercentage).isWithin(0.0001f).of(1f / 3f)
        assertThat(counters.isAllProtected).isFalse()

        val zeroActive = DashboardCounters(totalRecordings = 5, uploadedCount = 0, pendingCount = 0, failedCount = 0)
        assertThat(zeroActive.backupPercentage).isEqualTo(1.0f)
        assertThat(zeroActive.isAllProtected).isTrue()
    }
}
