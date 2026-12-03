package com.callvault.app.util

import com.callvault.app.BuildConfig
import com.callvault.app.domain.repository.SettingsRepository
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Debug-only helper that records and formats when a MediaStore.Audio content trigger
 * (WorkManager ContentUriTriggerWorker or in-process ContentObserver) last fired.
 * Strictly zero-PII: stores only epoch millis and formats local HH:mm:ss time.
 */
object ContentTriggerTracker {

    private const val TAG = "ContentTrigger"
    private val TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)

    fun formatTimeHHmmss(
        timestampMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        return TIME_FORMATTER.format(Instant.ofEpochMilli(timestampMillis).atZone(zoneId))
    }

    fun formatDebugStatus(
        timestampMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        return if (timestampMillis > 0L) {
            "last content-trigger fired at ${formatTimeHHmmss(timestampMillis, zoneId)}"
        } else {
            "last content-trigger fired at --:--:-- (none yet)"
        }
    }

    suspend fun recordTriggerFired(
        settingsRepository: SettingsRepository,
        source: String,
        timestampMillis: Long = System.currentTimeMillis()
    ) {
        if (BuildConfig.DEBUG) {
            settingsRepository.setLastContentTriggerTimestamp(timestampMillis)
            val timeStr = formatTimeHHmmss(timestampMillis)
            RedactingLogger.d(TAG, "last content-trigger fired at $timeStr (source=$source)")
        }
    }
}
