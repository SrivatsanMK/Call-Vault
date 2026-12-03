package com.callvault.app.domain.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThemePreferenceTest {

    @Test
    fun `fromStorageKey resolves exact and case-insensitive keys`() {
        assertThat(ThemePreference.fromStorageKey("SYSTEM")).isEqualTo(ThemePreference.SYSTEM)
        assertThat(ThemePreference.fromStorageKey("light")).isEqualTo(ThemePreference.LIGHT)
        assertThat(ThemePreference.fromStorageKey("DARK")).isEqualTo(ThemePreference.DARK)
    }

    @Test
    fun `fromStorageKey falls back to SYSTEM for null or invalid keys`() {
        assertThat(ThemePreference.fromStorageKey(null)).isEqualTo(ThemePreference.SYSTEM)
        assertThat(ThemePreference.fromStorageKey("INVALID_THEME")).isEqualTo(ThemePreference.SYSTEM)
    }
}
