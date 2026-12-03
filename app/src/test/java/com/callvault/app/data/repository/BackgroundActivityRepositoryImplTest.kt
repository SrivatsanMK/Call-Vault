package com.callvault.app.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.callvault.app.domain.model.WorkerRunType
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.LocalDate

class BackgroundActivityRepositoryImplTest {

    @Test
    fun `records all 5 worker run types per day and aggregates 7-day totals`() = runTest {
        val dataStore = InMemoryDataStore()
        var currentDay = LocalDate.of(2026, 11, 20)
        val repo = BackgroundActivityRepositoryImpl(dataStore).apply {
            dateProvider = { currentDay }
        }

        repo.recordWorkerRun(WorkerRunType.CONTENT_TRIGGER)
        repo.recordWorkerRun(WorkerRunType.CONTENT_TRIGGER)
        repo.recordWorkerRun(WorkerRunType.CONTENT_TRIGGER_SKIPPED_UNRELATED)
        repo.recordWorkerRun(WorkerRunType.RECONCILIATION)

        currentDay = LocalDate.of(2026, 11, 26)
        repo.recordWorkerRun(WorkerRunType.CONTENT_TRIGGER)
        repo.recordWorkerRun(WorkerRunType.STABILITY_CHECK)
        repo.recordWorkerRun(WorkerRunType.UPLOAD)
        repo.recordWorkerRun(WorkerRunType.UPLOAD)

        val summary = repo.observeLast7Days().first()
        assertThat(summary.days).hasSize(2)
        assertThat(summary.days[0].date).isEqualTo("2026-11-26")
        assertThat(summary.days[1].date).isEqualTo("2026-11-20")
        assertThat(summary.totalContentTrigger).isEqualTo(3)
        assertThat(summary.totalContentTriggerSkippedUnrelated).isEqualTo(1)
        assertThat(summary.totalReconciliation).isEqualTo(1)
        assertThat(summary.totalStabilityCheck).isEqualTo(1)
        assertThat(summary.totalUpload).isEqualTo(2)
    }

    @Test
    fun `prunes entries older than 7 days from DataStore`() = runTest {
        val dataStore = InMemoryDataStore()
        var currentDay = LocalDate.of(2026, 11, 10)
        val repo = BackgroundActivityRepositoryImpl(dataStore).apply {
            dateProvider = { currentDay }
        }

        // Day 0 (Nov 10)
        repo.recordWorkerRun(WorkerRunType.RECONCILIATION)
        // Day +6 (Nov 16 -> still within 7-day window [Nov 10..Nov 16])
        currentDay = LocalDate.of(2026, 11, 16)
        repo.recordWorkerRun(WorkerRunType.UPLOAD)
        assertThat(repo.observeLast7Days().first().days.map { it.date })
            .containsExactly("2026-11-16", "2026-11-10")

        // Day +7 (Nov 17 -> Nov 10 is now 8th day -> pruned)
        currentDay = LocalDate.of(2026, 11, 17)
        repo.recordWorkerRun(WorkerRunType.CONTENT_TRIGGER)

        val summary = repo.observeLast7Days().first()
        assertThat(summary.days.map { it.date }).containsExactly("2026-11-17", "2026-11-16")
        assertThat(summary.totalReconciliation).isEqualTo(0)
        assertThat(summary.totalUpload).isEqualTo(1)
        assertThat(summary.totalContentTrigger).isEqualTo(1)
    }

    private class InMemoryDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val updated = transform(state.value)
            state.value = updated
            return updated
        }
    }
}
