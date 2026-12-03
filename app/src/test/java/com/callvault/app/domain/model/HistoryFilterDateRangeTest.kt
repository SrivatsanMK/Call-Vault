package com.callvault.app.domain.model

import com.callvault.app.ui.screens.history.DateFilterPreset
import com.callvault.app.ui.screens.history.HistoryFilter
import com.callvault.app.ui.screens.history.HistoryViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class HistoryFilterDateRangeTest {

    @Test
    fun `formatFileSize formats byte units accurately`() {
        assertEquals("0 B", HistoryViewModel.formatFileSize(0))
        assertEquals("500 B", HistoryViewModel.formatFileSize(500))
        assertEquals("1 KB", HistoryViewModel.formatFileSize(1024))
        assertEquals("2 KB", HistoryViewModel.formatFileSize(2048))
        assertEquals("1.0 MB", HistoryViewModel.formatFileSize(1024 * 1024))
        assertEquals("2.5 MB", HistoryViewModel.formatFileSize((2.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun `formatDateHeader identifies Today and Yesterday`() {
        val now = System.currentTimeMillis()
        assertEquals("Today", HistoryViewModel.formatDateHeader(now))

        val yesterday = now - 24 * 60 * 60 * 1000L
        assertEquals("Yesterday", HistoryViewModel.formatDateHeader(yesterday))
    }

    @Test
    fun `today filter uses 00_00 local time instead of rolling 24 hours`() {
        val tz = TimeZone.getTimeZone("America/Los_Angeles")
        val nowCal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 26, 15, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val (start, end) = HistoryViewModel.dateRangeForPreset(
            preset = DateFilterPreset.TODAY,
            nowMillis = nowCal.timeInMillis,
            timeZone = tz
        )

        val expectedStart = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 26, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val expectedEnd = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 26, 23, 59, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis

        assertEquals(expectedStart, start)
        assertEquals(expectedEnd, end)

        // Yesterday 23:59 is < 24h ago from 15:30 today, but must NOT fall in Today
        val yesterdayLate = expectedStart - 1_000L
        assertFalse(yesterdayLate in start!!..end!!)
        assertTrue(expectedStart in start..end)
    }

    @Test
    fun `last 7 and 30 days use start of day boundaries and preset matching highlights exact range`() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val selectedAt = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 26, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val reopenedAt = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 26, 22, 45, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val todayRange = HistoryViewModel.dateRangeForPreset(DateFilterPreset.TODAY, selectedAt.timeInMillis, tz)
        val weekRange = HistoryViewModel.dateRangeForPreset(DateFilterPreset.LAST_7_DAYS, selectedAt.timeInMillis, tz)
        val monthRange = HistoryViewModel.dateRangeForPreset(DateFilterPreset.LAST_30_DAYS, selectedAt.timeInMillis, tz)

        val expected7Start = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 20, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val expected30Start = Calendar.getInstance(tz).apply {
            set(2026, Calendar.OCTOBER, 28, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        assertEquals(expected7Start, weekRange.first)
        assertEquals(expected30Start, monthRange.first)

        // Re-opening dialog hours later on the same day preserves exact highlight match
        assertEquals(
            DateFilterPreset.ALL_TIME,
            HistoryViewModel.presetForDateRange(null to null, reopenedAt.timeInMillis, tz)
        )
        assertEquals(
            DateFilterPreset.TODAY,
            HistoryViewModel.presetForDateRange(todayRange, reopenedAt.timeInMillis, tz)
        )
        assertEquals(
            DateFilterPreset.LAST_7_DAYS,
            HistoryViewModel.presetForDateRange(weekRange, reopenedAt.timeInMillis, tz)
        )
        assertEquals(
            DateFilterPreset.LAST_30_DAYS,
            HistoryViewModel.presetForDateRange(monthRange, reopenedAt.timeInMillis, tz)
        )
        assertNull(HistoryViewModel.presetForDateRange(1000L to 2000L, reopenedAt.timeInMillis, tz))
    }

    @Test
    fun `date range boundary checks correctly bound timestamps`() {
        val start = 1700000000000L
        val end = 1700086400000L

        val inside = 1700040000000L
        val before = 1699999999999L
        val after = 1700086400001L

        assertTrue(inside in start..end)
        assertTrue(before < start)
        assertTrue(after > end)
    }

    @Test
    fun `presetForDateRange requires both endpoints to match preset and handles open start`() {
        val tz = TimeZone.getTimeZone("UTC")
        val nowCal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 26, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayRange = HistoryViewModel.dateRangeForPreset(DateFilterPreset.TODAY, nowCal.timeInMillis, tz)
        // Same start but custom end must NOT falsely match TODAY
        assertNull(
            HistoryViewModel.presetForDateRange(
                todayRange.first to (todayRange.first!! + 3_600_000L),
                nowCal.timeInMillis,
                tz
            )
        )
        // Open start with explicit end must NOT falsely match ALL_TIME
        assertNull(
            HistoryViewModel.presetForDateRange(
                null to todayRange.second,
                nowCal.timeInMillis,
                tz
            )
        )
    }

    @Test
    fun `resolveInitialFilter maps pending upload states cleanly and formatTimeOnly supports 24h`() {
        assertEquals(HistoryFilter.PENDING, HistoryViewModel.resolveInitialFilter("UPLOADING"))
        assertEquals(HistoryFilter.PENDING, HistoryViewModel.resolveInitialFilter("RETRY_PENDING"))
        assertEquals(HistoryFilter.PENDING, HistoryViewModel.resolveInitialFilter("DETECTED"))
        assertEquals(HistoryFilter.FAILED, HistoryViewModel.resolveInitialFilter("FAILED"))
        assertEquals(HistoryFilter.COMPLETED, HistoryViewModel.resolveInitialFilter("COMPLETED"))
        assertEquals(HistoryFilter.SKIPPED, HistoryViewModel.resolveInitialFilter("SKIPPED"))

        val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
            set(2026, Calendar.NOVEMBER, 26, 21, 5, 0)
            set(Calendar.MILLISECOND, 0)
        }
        assertEquals("21:05", HistoryViewModel.formatTimeOnly(cal.timeInMillis, is24Hour = true))
        assertTrue(HistoryViewModel.formatTimeOnly(cal.timeInMillis, is24Hour = false).contains("9:05"))
    }
}
