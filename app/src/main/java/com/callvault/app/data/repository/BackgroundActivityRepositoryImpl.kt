package com.callvault.app.data.repository

import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.callvault.app.domain.model.BackgroundActivitySummary
import com.callvault.app.domain.model.DailyWorkerRunCounts
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.util.RedactingLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BackgroundActivityRepositoryImpl @Inject constructor(
    private val dataStore: DataStore<Preferences>
) : BackgroundActivityRepository {

    companion object {
        private const val TAG = "BackgroundActivityRepo"
        const val RETENTION_DAYS = 7L
        internal val KEY_BACKGROUND_ACTIVITY_DAILY_COUNTS =
            stringPreferencesKey("background_activity_daily_counts_v1")
        internal val KEY_LAST_WORKER_RUN_TIMESTAMP =
            longPreferencesKey("last_worker_run_timestamp_v1")
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @VisibleForTesting
    internal var dateProvider: () -> LocalDate = { LocalDate.now() }

    @VisibleForTesting
    internal var currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }

    override fun observeLast7Days(): Flow<BackgroundActivitySummary> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                RedactingLogger.e(TAG, "Failed to read background activity stats from DataStore", exception)
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val raw = prefs[KEY_BACKGROUND_ACTIVITY_DAILY_COUNTS]
            val today = dateProvider()
            val filtered = pruneToLast7Days(decodeEntries(raw).values, today)
            val lastWorkerRun = prefs[KEY_LAST_WORKER_RUN_TIMESTAMP] ?: 0L
            buildSummary(filtered, lastWorkerRun)
        }

    override suspend fun getLastWorkerRunTimestamp(): Long {
        return try {
            dataStore.data.first()[KEY_LAST_WORKER_RUN_TIMESTAMP] ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    override suspend fun recordWorkerRun(type: WorkerRunType) {
        val today = dateProvider()
        val now = currentTimeMillisProvider()
        val todayKey = today.toString()
        dataStore.edit { prefs ->
            val current = decodeEntries(prefs[KEY_BACKGROUND_ACTIVITY_DAILY_COUNTS]).toMutableMap()
            val existing = current[todayKey] ?: DailyWorkerRunCounts(date = todayKey)
            val updated = when (type) {
                WorkerRunType.CONTENT_TRIGGER ->
                    existing.copy(contentTrigger = existing.contentTrigger + 1)
                WorkerRunType.CONTENT_TRIGGER_SKIPPED_UNRELATED ->
                    existing.copy(contentTriggerSkippedUnrelated = existing.contentTriggerSkippedUnrelated + 1)
                WorkerRunType.RECONCILIATION ->
                    existing.copy(reconciliation = existing.reconciliation + 1)
                WorkerRunType.STABILITY_CHECK ->
                    existing.copy(stabilityCheck = existing.stabilityCheck + 1)
                WorkerRunType.UPLOAD ->
                    existing.copy(upload = existing.upload + 1)
            }
            current[todayKey] = updated
            val pruned = pruneToLast7Days(current.values.toList(), today)
            prefs[KEY_BACKGROUND_ACTIVITY_DAILY_COUNTS] = json.encodeToString(pruned)
            val prevTs = prefs[KEY_LAST_WORKER_RUN_TIMESTAMP] ?: 0L
            if (now > prevTs) {
                prefs[KEY_LAST_WORKER_RUN_TIMESTAMP] = now
            }
        }
    }

    private fun decodeEntries(raw: String?): Map<String, DailyWorkerRunCounts> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            json.decodeFromString<List<DailyWorkerRunCounts>>(raw)
                .associateBy { it.date }
        } catch (e: Exception) {
            RedactingLogger.w(TAG, "Resetting corrupt background activity stats payload", e)
            emptyMap()
        }
    }

    private fun pruneToLast7Days(
        entries: Collection<DailyWorkerRunCounts>,
        today: LocalDate
    ): List<DailyWorkerRunCounts> {
        val cutoff = today.minusDays(RETENTION_DAYS - 1L)
        return entries.mapNotNull { entry ->
            val parsedDate = try {
                LocalDate.parse(entry.date)
            } catch (_: Exception) {
                null
            }
            if (parsedDate != null && !parsedDate.isBefore(cutoff) && !parsedDate.isAfter(today)) {
                entry
            } else {
                null
            }
        }.sortedByDescending { it.date }
    }

    private fun buildSummary(
        days: List<DailyWorkerRunCounts>,
        lastWorkerRunTimestamp: Long = 0L
    ): BackgroundActivitySummary {
        var contentTrigger = 0
        var skippedUnrelated = 0
        var reconciliation = 0
        var stabilityCheck = 0
        var upload = 0
        for (day in days) {
            contentTrigger += day.contentTrigger
            skippedUnrelated += day.contentTriggerSkippedUnrelated
            reconciliation += day.reconciliation
            stabilityCheck += day.stabilityCheck
            upload += day.upload
        }
        return BackgroundActivitySummary(
            days = days,
            totalContentTrigger = contentTrigger,
            totalContentTriggerSkippedUnrelated = skippedUnrelated,
            totalReconciliation = reconciliation,
            totalStabilityCheck = stabilityCheck,
            totalUpload = upload,
            lastWorkerRunTimestamp = lastWorkerRunTimestamp
        )
    }
}
