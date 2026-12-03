package com.callvault.app.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.RetryScheduleConfig
import com.callvault.app.domain.model.RetryScheduleValidation
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SettingsRepositoryImplTest {

    @Test
    fun `googleWebClientId defaults to null and persists under google_web_client_id key`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repo = SettingsRepositoryImpl(dataStore)
        val expectedKey = stringPreferencesKey("google_web_client_id")

        assertThat(repo.settings.first().googleWebClientId).isNull()
        assertThat(dataStore.currentPreferences()[expectedKey]).isNull()

        val clientId = "123456789012-abc123def.apps.googleusercontent.com"
        repo.setGoogleWebClientId("  $clientId  ")

        assertThat(repo.settings.first().googleWebClientId).isEqualTo(clientId)
        assertThat(dataStore.currentPreferences()[expectedKey]).isEqualTo(clientId)

        repo.setGoogleWebClientId(null)
        assertThat(repo.settings.first().googleWebClientId).isNull()
        assertThat(dataStore.currentPreferences().asMap()).doesNotContainKey(expectedKey)

        repo.setGoogleWebClientId(clientId)
        repo.setGoogleWebClientId("   ")
        assertThat(repo.settings.first().googleWebClientId).isNull()
        assertThat(dataStore.currentPreferences().asMap()).doesNotContainKey(expectedKey)
    }

    @Test
    fun `driveFolderId defaults to null until a real Drive folder ID is stored`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repo = SettingsRepositoryImpl(dataStore)
        val expectedKey = stringPreferencesKey("drive_folder_id")

        assertThat(repo.settings.first().driveFolderId).isNull()
        assertThat(dataStore.currentPreferences()[expectedKey]).isNull()

        repo.setDriveFolderId("1AbCdEfGhIjK")
        assertThat(repo.settings.first().driveFolderId).isEqualTo("1AbCdEfGhIjK")
        assertThat(dataStore.currentPreferences()[expectedKey]).isEqualTo("1AbCdEfGhIjK")

        repo.setDriveFolderId(null)
        assertThat(repo.settings.first().driveFolderId).isNull()
        assertThat(dataStore.currentPreferences().asMap()).doesNotContainKey(expectedKey)
    }

    @Test
    fun `lastContentTriggerTimestamp defaults to zero and persists`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repo = SettingsRepositoryImpl(dataStore)

        assertThat(repo.settings.first().lastContentTriggerTimestamp).isEqualTo(0L)

        repo.setLastContentTriggerTimestamp(1_700_000_123_456L)
        assertThat(repo.settings.first().lastContentTriggerTimestamp).isEqualTo(1_700_000_123_456L)
    }

    @Test
    fun `fresh install defaults wifiOnly to false while preserving explicit saved value`() = runTest {
        assertThat(AppSettings().wifiOnly).isFalse()

        val freshDataStore = InMemoryPreferencesDataStore()
        val freshRepo = SettingsRepositoryImpl(freshDataStore)
        val wifiOnlyKey = booleanPreferencesKey("wifi_only")

        // Fresh install: no saved key -> defaults to false (Mobile data & Wi-Fi ON, Wi-Fi only OFF)
        assertThat(freshRepo.settings.first().wifiOnly).isFalse()
        assertThat(freshDataStore.currentPreferences()[wifiOnlyKey]).isNull()

        // Explicit saved true from an existing user is preserved
        val existingWifiOnlyStore = InMemoryPreferencesDataStore(preferencesOf(wifiOnlyKey to true))
        val existingWifiOnlyRepo = SettingsRepositoryImpl(existingWifiOnlyStore)
        assertThat(existingWifiOnlyRepo.settings.first().wifiOnly).isTrue()

        // Explicit saved false is preserved
        val existingMobileStore = InMemoryPreferencesDataStore(preferencesOf(wifiOnlyKey to false))
        val existingMobileRepo = SettingsRepositoryImpl(existingMobileStore)
        assertThat(existingMobileRepo.settings.first().wifiOnly).isFalse()

        // Toggling stores only under existing wifi_only key with no extra key
        freshRepo.setWifiOnly(true)
        assertThat(freshRepo.settings.first().wifiOnly).isTrue()
        assertThat(freshDataStore.currentPreferences().asMap().keys).containsExactly(wifiOnlyKey)

        freshRepo.setWifiOnly(false)
        assertThat(freshRepo.settings.first().wifiOnly).isFalse()
        assertThat(freshDataStore.currentPreferences().asMap().keys).containsExactly(wifiOnlyKey)
    }

    @Test
    fun `retry settings default properly, persist comma separated schedule, and validate bounds`() = runTest {
        val defaults = AppSettings()
        assertThat(defaults.retryEnabled).isTrue()
        assertThat(defaults.retryScheduleMinutes).containsExactly(2, 15, 60).inOrder()

        val dataStore = InMemoryPreferencesDataStore()
        val repo = SettingsRepositoryImpl(dataStore)
        val enabledKey = booleanPreferencesKey("retry_enabled")
        val scheduleKey = stringPreferencesKey("retry_schedule_minutes")

        assertThat(repo.settings.first().retryEnabled).isTrue()
        assertThat(repo.settings.first().retryScheduleMinutes).containsExactly(2, 15, 60).inOrder()

        repo.setRetryEnabled(false)
        assertThat(repo.settings.first().retryEnabled).isFalse()
        assertThat(dataStore.currentPreferences()[enabledKey]).isFalse()

        repo.setRetryScheduleMinutes(listOf(1, 5, 43_200))
        assertThat(dataStore.currentPreferences()[scheduleKey]).isEqualTo("1,5,43200")
        assertThat(repo.settings.first().retryScheduleMinutes).containsExactly(1, 5, 43_200).inOrder()

        // Validation helpers
        assertThat(RetryScheduleConfig.parseUserInput("")).isInstanceOf(RetryScheduleValidation.Invalid::class.java)
        assertThat(RetryScheduleConfig.parseUserInput("0, 5")).isInstanceOf(RetryScheduleValidation.Invalid::class.java)
        assertThat(RetryScheduleConfig.parseUserInput("1, 43201")).isInstanceOf(RetryScheduleValidation.Invalid::class.java)
        assertThat(RetryScheduleConfig.parseUserInput("1, 2, 3, 4")).isInstanceOf(RetryScheduleValidation.Invalid::class.java)
        assertThat(RetryScheduleConfig.parseUserInput("1, abc")).isInstanceOf(RetryScheduleValidation.Invalid::class.java)
        assertThat(RetryScheduleConfig.parseUserInput("1, , 3")).isInstanceOf(RetryScheduleValidation.Invalid::class.java)

        val valid = RetryScheduleConfig.parseUserInput(" 1, 15, 43200 ")
        assertThat(valid).isEqualTo(RetryScheduleValidation.Valid(listOf(1, 15, 43_200)))
        assertThat(RetryScheduleConfig.formatScheduleSummary(listOf(2, 10, 60, 360, 1440, 4320)))
            .isEqualTo("2m, 10m, 1h, 6h, 1d, 3d")

        // Corrupt stored string falls back cleanly to default schedule
        val corruptStore = InMemoryPreferencesDataStore(preferencesOf(scheduleKey to "bad,0,999999"))
        val corruptRepo = SettingsRepositoryImpl(corruptStore)
        assertThat(corruptRepo.settings.first().retryScheduleMinutes)
            .containsExactly(2, 15, 60)
            .inOrder()

        // Legacy 6-entry stored string migrates cleanly to max 3 entries
        val legacyStore = InMemoryPreferencesDataStore(preferencesOf(scheduleKey to "2,10,60,360,1440,4320"))
        val legacyRepo = SettingsRepositoryImpl(legacyStore)
        assertThat(legacyRepo.settings.first().retryScheduleMinutes)
            .containsExactly(2, 10, 60)
            .inOrder()
    }

    @Test
    fun `backupExistingRecordings and existingBackfillPending default false and persist roundtrip`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repo = SettingsRepositoryImpl(dataStore)
        val existingKey = booleanPreferencesKey("backup_existing_recordings")
        val backfillPendingKey = booleanPreferencesKey("existing_backfill_pending")

        val initial = repo.settings.first()
        assertThat(initial.backupExistingRecordings).isFalse()
        assertThat(initial.existingBackfillPending).isFalse()
        assertThat(dataStore.currentPreferences()[existingKey]).isNull()
        assertThat(dataStore.currentPreferences()[backfillPendingKey]).isNull()

        repo.setBackupExistingRecordings(true)
        repo.setExistingBackfillPending(true)
        val enabled = repo.settings.first()
        assertThat(enabled.backupExistingRecordings).isTrue()
        assertThat(enabled.existingBackfillPending).isTrue()

        repo.setExistingBackfillPending(false)
        repo.setBackupExistingRecordings(false)
        val disabled = repo.settings.first()
        assertThat(disabled.backupExistingRecordings).isFalse()
        assertThat(disabled.existingBackfillPending).isFalse()
    }

    private class InMemoryPreferencesDataStore(
        initial: Preferences = emptyPreferences()
    ) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val updated = transform(state.value)
            state.value = updated
            return updated
        }

        fun currentPreferences(): Preferences = state.value
    }
}
