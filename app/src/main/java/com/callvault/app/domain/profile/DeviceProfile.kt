package com.callvault.app.domain.profile

import android.content.Context
import android.os.Build
import com.callvault.app.R
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class DeviceQuirk(val id: String, val title: String, val description: String) {
    AGGRESSIVE_BATTERY_FREEZER(
        "aggressive_battery_freezer",
        "Aggressive Background Task Termination",
        "OEM kills background workers shortly after screen turns off unless autostart is granted."
    ),
    PROTECTED_APP_DIALER(
        "protected_app_dialer",
        "Dialer Uses Private App Sandboxing",
        "Built-in dialer saves call recordings in internal private storage not directly accessible to third-party apps."
    ),
    ASYNC_RENAME_TMP(
        "async_rename_tmp",
        "Writes Temporary Files Before Renaming",
        "Recorder initially writes to .tmp or .recording and asynchronously renames once audio flush completes."
    ),
    NON_STANDARD_MIME(
        "non_standard_mime",
        "Unregistered Audio MIME Types",
        "Audio files may be saved with application/octet-stream or generic binary MIME type in MediaStore."
    ),
    DELAYED_MEDIA_INDEX(
        "delayed_media_index",
        "Delayed MediaStore Indexing",
        "MediaStore index is not updated immediately after recording finishes; requires SAF reconciliation or manual scan."
    ),
    SUBDIRECTORY_NESTING(
        "subdirectory_nesting",
        "Nested Date/SIM Subfolders",
        "Audio recordings are stored in nested subdirectories by date or SIM card slot."
    )
}

@Serializable
data class OemBatteryGuideData(
    val brandName: String,
    val tag: String,
    val steps: String
)

@Serializable
data class DeviceProfile(
    val manufacturerKey: List<String> = emptyList(),
    val displayName: String,
    val suggestedFolderCandidates: List<String>,
    val batteryGuide: OemBatteryGuideData,
    val quirks: List<DeviceQuirk> = emptyList()
)

@Singleton
class DeviceProfileManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var cachedProfiles: List<DeviceProfile>? = null

    /**
     * Loads profiles from assets/device_profiles.json with built-in in-memory fallback.
     */
    fun getProfiles(): List<DeviceProfile> {
        cachedProfiles?.let { return it }

        val loaded = try {
            context.assets.open("device_profiles.json").use { stream ->
                val content = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                json.decodeFromString<List<DeviceProfile>>(content)
            }
        } catch (e: Exception) {
            RedactingLogger.e("DeviceProfileManager", "Failed to load device_profiles.json from assets; using fallback", e)
            fallbackProfiles(context)
        }

        cachedProfiles = loaded
        return loaded
    }

    /**
     * Returns the best matching profile for the current device based on Build properties.
     */
    fun getProfileForCurrentDevice(): DeviceProfile {
        return getProfileFor(
            manufacturer = Build.MANUFACTURER ?: "Generic",
            brand = Build.BRAND ?: "generic",
            model = Build.MODEL ?: "Device",
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    /**
     * Pure matching function for testing and runtime resolution.
     */
    fun getProfileFor(
        manufacturer: String,
        brand: String,
        model: String,
        sdkInt: Int
    ): DeviceProfile {
        val profiles = getProfiles()
        val mfgLower = manufacturer.lowercase(Locale.ROOT)
        val brandLower = brand.lowercase(Locale.ROOT)
        val modelLower = model.lowercase(Locale.ROOT)

        // 1. Direct match on manufacturerKey list
        val match = profiles.firstOrNull { profile ->
            profile.manufacturerKey.any { key ->
                val k = key.lowercase(Locale.ROOT)
                k != "generic" && k != "fallback" &&
                        (mfgLower.contains(k) || brandLower.contains(k) || modelLower.contains(k))
            }
        }

        if (match != null) {
            return match
        }

        // 2. Generic fallback profile
        return profiles.firstOrNull { profile ->
            profile.manufacturerKey.any { it.equals("generic", ignoreCase = true) || it.equals("fallback", ignoreCase = true) }
        } ?: fallbackProfiles(context).last()
    }

    companion object {
        private fun safeString(
            context: Context,
            resId: Int,
            fallback: String,
            vararg formatArgs: Any
        ): String = try {
            if (formatArgs.isEmpty()) context.getString(resId)
            else context.getString(resId, *formatArgs)
        } catch (_: Exception) {
            fallback
        }

        fun fallbackProfiles(context: Context): List<DeviceProfile> {
            val appName = safeString(context, R.string.app_name, "Call Vault")
            return listOf(
                DeviceProfile(
                    manufacturerKey = listOf("samsung"),
                    displayName = "Samsung (One UI)",
                    suggestedFolderCandidates = listOf(
                        "Recordings/Call",
                        "Voice Recorder/Call",
                        "Sounds/CallRecordings",
                        "Call",
                        "Recordings/Phone",
                        "Music/Recordings/Call"
                    ),
                    batteryGuide = OemBatteryGuideData(
                        brandName = "Samsung (One UI)",
                        tag = "Samsung One UI",
                        steps = safeString(
                            context,
                            R.string.oem_fallback_samsung_steps,
                            "Open Settings -> Apps -> $appName -> Battery -> Unrestricted.",
                            appName
                        )
                    ),
                    quirks = listOf(DeviceQuirk.AGGRESSIVE_BATTERY_FREEZER, DeviceQuirk.ASYNC_RENAME_TMP)
                ),
                DeviceProfile(
                    manufacturerKey = listOf("xiaomi", "redmi", "poco"),
                    displayName = "Xiaomi / Redmi / POCO (HyperOS / MIUI)",
                    suggestedFolderCandidates = listOf(
                        "MIUI/sound_recorder/call_rec",
                        "sound_recorder/call_rec",
                        "Recordings/Call",
                        "Recordings/call_rec"
                    ),
                    batteryGuide = OemBatteryGuideData(
                        brandName = "Xiaomi / Redmi / POCO (HyperOS / MIUI)",
                        tag = "HyperOS / MIUI",
                        steps = safeString(
                            context,
                            R.string.oem_fallback_xiaomi_steps,
                            "Open Settings -> Apps -> Manage apps -> $appName -> Battery saver -> No restrictions.",
                            appName
                        )
                    ),
                    quirks = listOf(DeviceQuirk.AGGRESSIVE_BATTERY_FREEZER, DeviceQuirk.ASYNC_RENAME_TMP, DeviceQuirk.DELAYED_MEDIA_INDEX)
                ),
                DeviceProfile(
                    manufacturerKey = listOf("oneplus"),
                    displayName = "OnePlus (OxygenOS)",
                    suggestedFolderCandidates = listOf(
                        "Recordings/Call Recordings",
                        "Music/Recordings/Call Recordings",
                        "Recordings/Phone",
                        "Record/Call",
                        "Recordings/Call",
                        "PhoneRecord"
                    ),
                    batteryGuide = OemBatteryGuideData(
                        brandName = "OnePlus (OxygenOS)",
                        tag = "OxygenOS / ColorOS",
                        steps = safeString(
                            context,
                            R.string.oem_fallback_oneplus_steps,
                            "Open Settings -> Apps -> App management -> $appName -> Battery usage -> Allow background activity.",
                            appName
                        )
                    ),
                    quirks = listOf(DeviceQuirk.AGGRESSIVE_BATTERY_FREEZER, DeviceQuirk.DELAYED_MEDIA_INDEX)
                ),
                DeviceProfile(
                    manufacturerKey = listOf("google"),
                    displayName = "Google Pixel (Stock Android)",
                    suggestedFolderCandidates = listOf(
                        "Recordings/Call",
                        "Recordings/Phone",
                        "CallRecordings"
                    ),
                    batteryGuide = OemBatteryGuideData(
                        brandName = "Google Pixel (Stock Android)",
                        tag = "Stock Android",
                        steps = safeString(
                            context,
                            R.string.oem_fallback_google_steps,
                            "Open Settings -> Apps -> $appName -> App battery usage -> Unrestricted.",
                            appName
                        )
                    ),
                    quirks = listOf(DeviceQuirk.PROTECTED_APP_DIALER)
                ),
                DeviceProfile(
                    manufacturerKey = listOf("generic", "fallback"),
                    displayName = "Standard Android Device",
                    suggestedFolderCandidates = listOf(
                        "Recordings/Call",
                        "Recordings/Call Recordings",
                        "Recordings/Phone",
                        "Music/Recordings/Call Recordings",
                        "Music/Recordings/Call",
                        "MIUI/sound_recorder/call_rec",
                        "Call",
                        "CallRecordings",
                        "Record/Call",
                        "Sounds/CallRecordings",
                        "Sounds/CallRecord",
                        "Voice Recorder/Call",
                        "PhoneRecord"
                    ),
                    batteryGuide = OemBatteryGuideData(
                        brandName = "Android Device",
                        tag = "Stock Android",
                        steps = safeString(
                            context,
                            R.string.oem_fallback_generic_steps,
                            "Open Settings -> Apps -> $appName -> Battery -> Unrestricted.",
                            appName
                        )
                    ),
                    quirks = emptyList()
                )
            )
        }
    }
}
