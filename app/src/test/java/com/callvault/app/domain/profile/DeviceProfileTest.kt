package com.callvault.app.domain.profile

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceProfileTest {

    private val profiles: List<DeviceProfile>
        get() = DeviceProfileManager.fallbackProfiles(ApplicationProvider.getApplicationContext())

    private fun findProfile(mfg: String, brand: String = "", model: String = ""): DeviceProfile {
        val mfgLower = mfg.lowercase()
        val brandLower = brand.lowercase()
        val modelLower = model.lowercase()

        return profiles.firstOrNull { profile ->
            profile.manufacturerKey.any { key ->
                val k = key.lowercase()
                k != "generic" && k != "fallback" &&
                        (mfgLower.contains(k) || brandLower.contains(k) || modelLower.contains(k))
            }
        } ?: profiles.last()
    }

    @Test
    fun `Samsung profile resolves with One UI paths and quirks`() {
        val profile = findProfile("samsung", "samsung", "SM-S918B")
        assertEquals("Samsung (One UI)", profile.displayName)
        assertTrue(profile.suggestedFolderCandidates.contains("Recordings/Call"))
        assertTrue(profile.quirks.contains(DeviceQuirk.AGGRESSIVE_BATTERY_FREEZER))
        assertTrue(profile.quirks.contains(DeviceQuirk.ASYNC_RENAME_TMP))
    }

    @Test
    fun `Xiaomi profile resolves with MIUI paths and quirks`() {
        val profile = findProfile("Xiaomi", "Redmi", "Redmi Note 12")
        assertEquals("Xiaomi / Redmi / POCO (HyperOS / MIUI)", profile.displayName)
        assertTrue(profile.suggestedFolderCandidates.contains("MIUI/sound_recorder/call_rec"))
        assertTrue(profile.quirks.contains(DeviceQuirk.DELAYED_MEDIA_INDEX))
    }

    @Test
    fun `OnePlus profile resolves with OxygenOS paths`() {
        val profile = findProfile("OnePlus", "OnePlus", "CPH2449")
        assertEquals("OnePlus (OxygenOS)", profile.displayName)
        assertTrue(profile.suggestedFolderCandidates.contains("Recordings/Call Recordings"))
    }

    @Test
    fun `Google Pixel profile flags protected dialer sandbox quirk`() {
        val profile = findProfile("Google", "google", "Pixel 8 Pro")
        assertEquals("Google Pixel (Stock Android)", profile.displayName)
        assertTrue(profile.quirks.contains(DeviceQuirk.PROTECTED_APP_DIALER))
    }

    @Test
    fun `Unknown device resolves to standard Android fallback profile`() {
        val profile = findProfile("Fairphone", "Fairphone", "FP5")
        assertEquals("Standard Android Device", profile.displayName)
        assertNotNull(profile.suggestedFolderCandidates)
        assertTrue(profile.suggestedFolderCandidates.isNotEmpty())
        assertTrue(profile.batteryGuide.steps.contains("Call Vault"))
        assertFalse(profile.batteryGuide.steps.contains("CallVault"))
    }
}
