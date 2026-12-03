package com.callvault.app.domain.model

/**
 * User preference for the application theme.
 */
enum class ThemePreference(val title: String) {
    SYSTEM("Follow system"),
    LIGHT("Light"),
    DARK("Dark");

    companion object {
        fun fromStorageKey(key: String?): ThemePreference {
            return entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: SYSTEM
        }
    }
}
