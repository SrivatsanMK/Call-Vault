package com.callvault.app.util

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Launches Android and OEM battery / background-activity settings safely without crashing
 * when an OEM removes or secures a system activity.
 */
object BatterySettingsNavigator {

    /**
     * Opens Android's standard battery optimization settings screen (Play-Store-compliant),
     * falling back to this app's App Info screen if unavailable on the device.
     */
    fun openBatteryOptimizationSettings(context: Context) {
        if (!startActivitySafely(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) {
            openAppDetailsSettings(context)
        }
    }

    fun openAppDetailsSettings(context: Context) {
        val appInfoIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        if (!startActivitySafely(context, appInfoIntent)) {
            startActivitySafely(context, Intent(Settings.ACTION_SETTINGS))
        }
    }

    /**
     * On OxygenOS / ColorOS and similar OEM skins, opens App Info (or OEM battery page when
     * exported) so the user can configure "Allow background activity" and "Allow auto-launch".
     */
    fun openOemBackgroundSettings(context: Context) {
        val mfg = (Build.MANUFACTURER ?: "").lowercase()
        val candidateIntents = when {
            mfg.contains("oneplus") || mfg.contains("oppo") || mfg.contains("realme") -> listOf(
                Intent().setComponent(
                    ComponentName(
                        "com.oplus.battery",
                        "com.oplus.powermanager.fuelgaue.PowerControlActivity"
                    )
                ),
                Intent().setComponent(
                    ComponentName(
                        "com.coloros.oppoguardelf",
                        "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"
                    )
                )
            )
            mfg.contains("xiaomi") || mfg.contains("redmi") || mfg.contains("poco") -> listOf(
                Intent().setComponent(
                    ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"
                    )
                )
            )
            else -> emptyList()
        }

        for (intent in candidateIntents) {
            intent.putExtra("packageName", context.packageName)
            if (startActivitySafely(context, intent)) {
                return
            }
        }
        openAppDetailsSettings(context)
    }

    private fun startActivitySafely(context: Context, intent: Intent): Boolean {
        return try {
            if (context !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
