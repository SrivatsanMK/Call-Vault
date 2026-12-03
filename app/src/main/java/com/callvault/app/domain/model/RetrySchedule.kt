package com.callvault.app.domain.model

enum class RetryDelayUnit(
    val minutesMultiplier: Int
) {
    MINUTES(1),
    HOURS(60),
    DAYS(1440)
}

sealed interface RetryScheduleValidation {
    data class Valid(val entriesMinutes: List<Int>) : RetryScheduleValidation
    data class Invalid(val errorMessage: String) : RetryScheduleValidation
}

sealed interface RetryRowValidation {
    data class Valid(
        val totalMinutes: Int,
        val numericValue: Int,
        val unit: RetryDelayUnit
    ) : RetryRowValidation
    data class Invalid(val errorMessage: String) : RetryRowValidation
}

/**
 * Configuration and validation helpers for user-configurable upload retries.
 * Entry N (0-based index N - 1) is the delay after failed attempt N before retry N.
 */
object RetryScheduleConfig {
    const val MIN_ENTRIES = 1
    const val MAX_ENTRIES = 3
    const val MIN_DELAY_MINUTES = 1
    const val MAX_DELAY_MINUTES = 43_200 // 30 days
    const val SAVE_DEBOUNCE_MS = 450L

    val DEFAULT_SCHEDULE_MINUTES: List<Int> = listOf(2, 15, 60)
    const val DEFAULT_SCHEDULE_STORAGE = "2,15,60"

    val QUICK_PRESET_MINUTES: List<Int> = listOf(1, 5, 15)
    val BALANCED_PRESET_MINUTES: List<Int> = DEFAULT_SCHEDULE_MINUTES
    val PATIENT_PRESET_MINUTES: List<Int> = listOf(60, 360, 1440)

    fun fromMinutes(minutes: Int): Pair<Int, RetryDelayUnit> {
        val safe = minutes.coerceAtLeast(MIN_DELAY_MINUTES)
        return when {
            safe % RetryDelayUnit.DAYS.minutesMultiplier == 0 ->
                (safe / RetryDelayUnit.DAYS.minutesMultiplier) to RetryDelayUnit.DAYS
            safe % RetryDelayUnit.HOURS.minutesMultiplier == 0 ->
                (safe / RetryDelayUnit.HOURS.minutesMultiplier) to RetryDelayUnit.HOURS
            else -> safe to RetryDelayUnit.MINUTES
        }
    }

    fun convertToMinutes(value: Int, unit: RetryDelayUnit): Long =
        value.toLong() * unit.minutesMultiplier.toLong()

    fun parseRow(rawValue: String, unit: RetryDelayUnit): RetryRowValidation {
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty()) {
            return RetryRowValidation.Invalid("Enter a whole number")
        }
        if (!trimmed.all { it.isDigit() }) {
            return RetryRowValidation.Invalid("Use whole numbers only")
        }
        val parsed = trimmed.toLongOrNull()
            ?: return RetryRowValidation.Invalid("Value cannot exceed 30 days")
        val totalMinutes = parsed * unit.minutesMultiplier.toLong()
        if (totalMinutes < MIN_DELAY_MINUTES) {
            return RetryRowValidation.Invalid("Wait time must be at least 1 minute")
        }
        if (totalMinutes > MAX_DELAY_MINUTES) {
            return RetryRowValidation.Invalid("Wait time cannot exceed 30 days (43,200 min)")
        }
        return RetryRowValidation.Valid(
            totalMinutes = totalMinutes.toInt(),
            numericValue = parsed.toInt(),
            unit = unit
        )
    }

    fun validateEntries(entries: List<Int>): RetryScheduleValidation {
        if (entries.size < MIN_ENTRIES || entries.size > MAX_ENTRIES) {
            return RetryScheduleValidation.Invalid(
                "Enter between $MIN_ENTRIES and $MAX_ENTRIES retry delays."
            )
        }
        val outOfBounds = entries.firstOrNull { it < MIN_DELAY_MINUTES || it > MAX_DELAY_MINUTES }
        if (outOfBounds != null) {
            return RetryScheduleValidation.Invalid(
                "Each delay must be between $MIN_DELAY_MINUTES min and $MAX_DELAY_MINUTES min (30 days)."
            )
        }
        return RetryScheduleValidation.Valid(entries.toList())
    }

    fun parseUserInput(raw: String): RetryScheduleValidation {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return RetryScheduleValidation.Invalid(
                "Enter at least $MIN_ENTRIES delay in minutes."
            )
        }
        val tokens = trimmed.split(',').map { it.trim() }
        if (tokens.any { it.isEmpty() }) {
            return RetryScheduleValidation.Invalid(
                "Remove empty entries between commas."
            )
        }
        val parsed = ArrayList<Int>(tokens.size)
        for (token in tokens) {
            val value = token.toIntOrNull()
                ?: return RetryScheduleValidation.Invalid("\"$token\" is not a valid whole number of minutes.")
            parsed.add(value)
        }
        return validateEntries(parsed)
    }

    fun fromStorageString(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return DEFAULT_SCHEDULE_MINUTES
        return when (val result = parseUserInput(raw)) {
            is RetryScheduleValidation.Valid -> result.entriesMinutes
            is RetryScheduleValidation.Invalid -> {
                // Gracefully migrate legacy schedules with > MAX_ENTRIES (e.g. 6 -> 3)
                val tokens = raw.trim().split(',').mapNotNull { it.trim().toIntOrNull() }
                if (tokens.size > MAX_ENTRIES) {
                    val truncated = tokens.take(MAX_ENTRIES)
                    if (validateEntries(truncated) is RetryScheduleValidation.Valid) {
                        return truncated
                    }
                }
                DEFAULT_SCHEDULE_MINUTES
            }
        }
    }

    fun toStorageString(entries: List<Int>): String {
        val result = validateEntries(entries)
        require(result is RetryScheduleValidation.Valid) {
            (result as RetryScheduleValidation.Invalid).errorMessage
        }
        return result.entriesMinutes.joinToString(",")
    }

    fun ordinalAttemptWord(attemptNumber: Int): String = when (attemptNumber) {
        1 -> "first"
        2 -> "second"
        3 -> "third"
        4 -> "fourth"
        5 -> "fifth"
        6 -> "sixth"
        else -> "${attemptNumber}th"
    }

    fun formatDelayPhrase(value: Int, unit: RetryDelayUnit): String = when (unit) {
        RetryDelayUnit.MINUTES -> if (value == 1) "1 minute" else "$value minutes"
        RetryDelayUnit.HOURS -> if (value == 1) "1 hour" else "$value hours"
        RetryDelayUnit.DAYS -> if (value == 1) "1 day" else "$value days"
    }

    fun formatRowExplanation(attemptNumber: Int, value: Int, unit: RetryDelayUnit): String =
        "Wait ${formatDelayPhrase(value, unit)} after the ${ordinalAttemptWord(attemptNumber)} failed attempt"

    fun formatTotalSummaryPhrase(entries: List<Int>): String {
        if (entries.isEmpty()) return "No retries configured"
        val count = entries.size
        val retriesWord = if (count == 1) "retry" else "retries"
        val totalMinutes = entries.sum()
        val spanPhrase = when {
            totalMinutes < 60 -> {
                val unit = if (totalMinutes == 1) "minute" else "minutes"
                "about $totalMinutes $unit"
            }
            totalMinutes < 24 * 60 -> {
                val hours = maxOf(1, (totalMinutes + 30) / 60)
                val unit = if (hours == 1) "hour" else "hours"
                "about $hours $unit"
            }
            else -> {
                val days = maxOf(1, (totalMinutes + 720) / 1440)
                val unit = if (days == 1) "day" else "days"
                "about $days $unit"
            }
        }
        return "Up to $count $retriesWord over $spanPhrase"
    }

    fun formatCountdownDuration(remainingMillis: Long): String {
        if (remainingMillis <= 0L) return "0 min"
        val totalMinutes = (remainingMillis + 59_999L) / 60_000L
        val days = totalMinutes / 1440L
        val hours = (totalMinutes % 1440L) / 60L
        val minutes = totalMinutes % 60L
        return when {
            days > 0L && hours > 0L -> "$days d $hours h"
            days > 0L -> if (days == 1L) "1 day" else "$days days"
            hours > 0L && minutes > 0L -> "$hours h $minutes min"
            hours > 0L -> "$hours h"
            else -> "$minutes min"
        }
    }

    fun extractCleanErrorReason(errorMessage: String?): String? {
        if (errorMessage.isNullOrBlank()) return null
        val prefixRegex = Regex("""^Gave up after \d+ retr(?:y|ies):\s*""")
        return errorMessage.replaceFirst(prefixRegex, "").trim().takeIf { it.isNotEmpty() }
    }

    fun formatDurationShort(minutes: Int): String {
        return when {
            minutes % 1440 == 0 -> "${minutes / 1440}d"
            minutes % 60 == 0 -> "${minutes / 60}h"
            else -> "${minutes}m"
        }
    }

    fun formatScheduleSummary(entries: List<Int>): String =
        entries.joinToString(", ") { formatDurationShort(it) }
}
