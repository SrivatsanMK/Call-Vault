package com.callvault.app.domain.diagnostics

import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.profile.DeviceProfile
import com.callvault.app.domain.profile.DeviceQuirk
import java.util.concurrent.TimeUnit

/**
 * Unified assessment of whether Android and/or OEM battery management allows Call Vault
 * background workers to execute reliably.
 *
 * On OEM skins such as OnePlus OxygenOS 15/16 and ColorOS, the proprietary "Allow background
 * activity" control does not always flip Android's [android.os.PowerManager.isIgnoringBatteryOptimizations]
 * boolean to true. Separating true OS restriction ([RESTRICTED_BY_OS]) from OEM-verified states
 * ([OEM_ALLOWED]) prevents infinite false-positive restriction alerts while preserving strict
 * detection when the OS actually restricts the app or uploads stall.
 */
enum class BackgroundPowerStatus {
    /** Native Android Doze exemption granted and OS does not restrict background execution. */
    UNRESTRICTED,

    /** OEM dual-layer device where OS restriction is off and background allowance is confirmed or proven by recent worker runs. */
    OEM_ALLOWED,

    /** Native Doze exemption is false and OEM allowance is not yet confirmed/proven. */
    OPTIMIZED_UNEXEMPTED,

    /** OS explicitly restricted background activity or placed the app in the RESTRICTED standby bucket. */
    RESTRICTED_BY_OS;

    val isHealthyForBackground: Boolean
        get() = this == UNRESTRICTED || this == OEM_ALLOWED
}

data class BackgroundPowerAssessment(
    val status: BackgroundPowerStatus = BackgroundPowerStatus.OPTIMIZED_UNEXEMPTED,
    val isBatteryOptimizationExempt: Boolean = false,
    val isAppBackgroundRestricted: Boolean = false,
    val isStandbyRestricted: Boolean = false,
    val appStandbyBucket: Int? = null,
    val isAggressiveOem: Boolean = false,
    val oemGuidanceConfirmed: Boolean = false,
    val hasRecentHealthyWorkerRun: Boolean = false
) {
    val isHealthyForBackground: Boolean
        get() = status.isHealthyForBackground

    val isHardRestricted: Boolean
        get() = status == BackgroundPowerStatus.RESTRICTED_BY_OS

    companion object {
        val RECENT_WORKER_HEALTH_WINDOW_MS = TimeUnit.HOURS.toMillis(24)

        fun assess(
            isBatteryOptimizationExempt: Boolean,
            isAppBackgroundRestricted: Boolean,
            appStandbyBucket: Int? = null,
            isAggressiveOem: Boolean = false,
            oemGuidanceConfirmed: Boolean = false,
            lastWorkerRunTimestamp: Long = 0L,
            nowMillis: Long = System.currentTimeMillis(),
            allowWorkerRunInference: Boolean = true
        ): BackgroundPowerAssessment {
            val standbyRestricted = appStandbyBucket != null &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                appStandbyBucket >= UsageStatsManager.STANDBY_BUCKET_RESTRICTED

            val recentWorkerRun = lastWorkerRunTimestamp > 0L &&
                nowMillis >= lastWorkerRunTimestamp &&
                (nowMillis - lastWorkerRunTimestamp) <= RECENT_WORKER_HEALTH_WINDOW_MS

            val status = when {
                isAppBackgroundRestricted || standbyRestricted ->
                    BackgroundPowerStatus.RESTRICTED_BY_OS
                isBatteryOptimizationExempt ->
                    BackgroundPowerStatus.UNRESTRICTED
                isAggressiveOem && (oemGuidanceConfirmed || (allowWorkerRunInference && recentWorkerRun)) ->
                    BackgroundPowerStatus.OEM_ALLOWED
                else ->
                    BackgroundPowerStatus.OPTIMIZED_UNEXEMPTED
            }

            return BackgroundPowerAssessment(
                status = status,
                isBatteryOptimizationExempt = isBatteryOptimizationExempt,
                isAppBackgroundRestricted = isAppBackgroundRestricted,
                isStandbyRestricted = standbyRestricted,
                appStandbyBucket = appStandbyBucket,
                isAggressiveOem = isAggressiveOem,
                oemGuidanceConfirmed = oemGuidanceConfirmed,
                hasRecentHealthyWorkerRun = recentWorkerRun
            )
        }

        fun assessFromDevice(
            isBatteryOptimizationExempt: Boolean,
            isAppBackgroundRestricted: Boolean,
            appStandbyBucket: Int?,
            deviceProfile: DeviceProfile,
            settings: AppSettings,
            lastWorkerRunTimestamp: Long = 0L,
            nowMillis: Long = System.currentTimeMillis(),
            allowWorkerRunInference: Boolean = settings.isFirstRunSetupCompleted
        ): BackgroundPowerAssessment {
            val isAggressiveOem = deviceProfile.quirks.contains(DeviceQuirk.AGGRESSIVE_BATTERY_FREEZER)
            return assess(
                isBatteryOptimizationExempt = isBatteryOptimizationExempt,
                isAppBackgroundRestricted = isAppBackgroundRestricted,
                appStandbyBucket = appStandbyBucket,
                isAggressiveOem = isAggressiveOem,
                oemGuidanceConfirmed = settings.oemBatteryGuidanceConfirmed,
                lastWorkerRunTimestamp = lastWorkerRunTimestamp,
                nowMillis = nowMillis,
                allowWorkerRunInference = allowWorkerRunInference
            )
        }

        fun readAppStandbyBucket(context: Context): Int? {
            return try {
                val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                usm?.appStandbyBucket
            } catch (_: Throwable) {
                null
            }
        }

        fun formatStandbyBucketLabel(bucket: Int?): String = when (bucket) {
            null -> "UNKNOWN"
            5 -> "EXEMPTED" // UsageStatsManager.STANDBY_BUCKET_EXEMPTED
            UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "ACTIVE"
            UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "WORKING_SET"
            UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "FREQUENT"
            UsageStatsManager.STANDBY_BUCKET_RARE -> "RARE"
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "RESTRICTED"
            else -> "BUCKET_$bucket"
        }
    }
}
