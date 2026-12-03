package com.callvault.app.domain.source

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FolderMatcherTest {

    @Test
    fun `isPathMatching matches exact and nested relative paths`() {
        assertThat(FolderMatcher.isPathMatching("Recordings/Call/", "Recordings/Call")).isTrue()
        assertThat(FolderMatcher.isPathMatching("/Recordings/Call/2026/", "Recordings/Call")).isTrue()
        assertThat(FolderMatcher.isPathMatching("Recordings/Call", "Recordings/Call")).isTrue()
    }

    @Test
    fun `isPathMatching normalizes storage prefixes and slashes`() {
        assertThat(FolderMatcher.isPathMatching("primary:Recordings/Call/", "/Recordings/Call")).isTrue()
        assertThat(FolderMatcher.isPathMatching("storage/emulated/0/Recordings/Call", "Recordings/Call/")).isTrue()
        assertThat(FolderMatcher.isPathMatching("RECORDINGS/CALL", "recordings/call")).isTrue()
    }

    @Test
    fun `isPathMatching rejects unrelated directories`() {
        assertThat(FolderMatcher.isPathMatching("Download/Audio/", "Recordings/Call")).isFalse()
        assertThat(FolderMatcher.isPathMatching("DCIM/Camera/", "Recordings/Call")).isFalse()
        assertThat(FolderMatcher.isPathMatching("", "Recordings/Call")).isFalse()
    }

    @Test
    fun `isPathMatching returns false when the target is empty`() {
        assertThat(FolderMatcher.isPathMatching("Recordings/Call/rec.m4a", "")).isFalse()
        assertThat(FolderMatcher.isPathMatching("", "")).isFalse()
        assertThat(FolderMatcher.isPathMatching(null, "")).isFalse()
    }

    /**
     * Bug-3 regression: when no folder is selected (target is null/blank),
     * isPathMatching must return FALSE — not TRUE.
     * The old code returned true for an empty target ("match everything"),
     * which caused files to be picked up before the user selected a folder.
     */
    @Test
    fun `isPathMatching returns false when target folder is null or blank`() {
        // null target → no folder selected → nothing should match
        assertThat(FolderMatcher.isPathMatching("Recordings/Call/file.m4a", null)).isFalse()
        // blank string target
        assertThat(FolderMatcher.isPathMatching("Recordings/Call/file.m4a", "")).isFalse()
        // whitespace-only target normalizes to empty
        assertThat(FolderMatcher.isPathMatching("Recordings/Call/file.m4a", "   ")).isFalse()
        // Even primary: prefix resolves to empty
        assertThat(FolderMatcher.isPathMatching("Recordings/Call/file.m4a", "primary:")).isFalse()
    }

    @Test
    fun `isAudioExtensionSupported recognizes all 9 standard call audio formats`() {
        val formats = listOf("m4a", "mp3", "amr", "3gp", "aac", "wav", "ogg", "opus", "awb")
        for (ext in formats) {
            assertThat(FolderMatcher.isAudioExtensionSupported(ext)).isTrue()
            assertThat(FolderMatcher.isAudioExtensionSupported(ext.uppercase())).isTrue()
        }
    }

    @Test
    fun `isAudioExtensionSupported rejects non-audio formats`() {
        val nonAudio = listOf("mp4", "jpg", "pdf", "txt", "apk", "doc", "")
        for (ext in nonAudio) {
            assertThat(FolderMatcher.isAudioExtensionSupported(ext)).isFalse()
        }
    }

    @Test
    fun `scoreFolderLikelihood awards high scores to call recording paths`() {
        val callScore = FolderMatcher.scoreFolderLikelihood("Recordings/Call", hasAudioFiles = true)
        val genericScore = FolderMatcher.scoreFolderLikelihood("Downloads", hasAudioFiles = true)
        val emptyScore = FolderMatcher.scoreFolderLikelihood("DCIM", hasAudioFiles = false)

        assertThat(callScore).isGreaterThan(genericScore)
        assertThat(genericScore).isGreaterThan(emptyScore)
    }

    @Test
    fun `extractRelativePathFromSafUri decodes standard document tree uris`() {
        val uriStr = "content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall"
        val extracted = FolderMatcher.extractRelativePathFromSafUri(uriStr)
        assertThat(extracted).isEqualTo("Recordings/Call")
    }

    @Test
    fun `extractRelativePathFromSafUri handles document id segment and raw paths`() {
        val uriDoc = "content://com.android.externalstorage.documents/document/primary%3ARecord%2FCall"
        assertThat(FolderMatcher.extractRelativePathFromSafUri(uriDoc)).isEqualTo("Record/Call")

        val rawPath = "Recordings/Call"
        assertThat(FolderMatcher.extractRelativePathFromSafUri(rawPath)).isEqualTo("Recordings/Call")

        assertThat(FolderMatcher.extractRelativePathFromSafUri(null)).isNull()
        assertThat(FolderMatcher.extractRelativePathFromSafUri("")).isNull()
    }

    @Test
    fun `isPathMatching enforces segment boundaries so Call does not match Calling`() {
        assertThat(FolderMatcher.isPathMatching("Call/rec.m4a", "Call")).isTrue()
        assertThat(FolderMatcher.isPathMatching("Call/2026/rec.m4a", "Call")).isTrue()
        assertThat(FolderMatcher.isPathMatching("Music/Calling", "Call")).isFalse()
        assertThat(FolderMatcher.isPathMatching("Download/CallOfDuty", "Call")).isFalse()
    }

    @Test
    fun `scoreFolderLikelihood never awards points for empty folders and avoids overlap inflation`() {
        assertThat(FolderMatcher.scoreFolderLikelihood("Music/Recordings/Call Recordings", hasAudioFiles = false)).isEqualTo(0)
        assertThat(FolderMatcher.scoreFolderLikelihood("Recordings/Call", hasAudioFiles = false)).isEqualTo(0)

        val realFolderScore = FolderMatcher.scoreFolderLikelihood("Record/Call", hasAudioFiles = true)
        val emptyCompoundScore = FolderMatcher.scoreFolderLikelihood("Music/Recordings/Call Recordings", hasAudioFiles = false)
        assertThat(realFolderScore).isGreaterThan(emptyCompoundScore)
    }

    @Test
    fun `isExcludedNonCallPath rejects music, downloads, messaging, and system paths while keeping OEM call paths`() {
        assertThat(FolderMatcher.isExcludedNonCallPath("Music")).isTrue()
        assertThat(FolderMatcher.isExcludedNonCallPath("Music/Favorites")).isTrue()
        assertThat(FolderMatcher.isExcludedNonCallPath("Download")).isTrue()
        assertThat(FolderMatcher.isExcludedNonCallPath("Downloads")).isTrue()
        assertThat(FolderMatcher.isExcludedNonCallPath("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes")).isTrue()
        assertThat(FolderMatcher.isExcludedNonCallPath("Telegram/Telegram Audio")).isTrue()
        assertThat(FolderMatcher.isExcludedNonCallPath("Ringtones")).isTrue()
        assertThat(FolderMatcher.isExcludedNonCallPath("Notifications")).isTrue()

        assertThat(FolderMatcher.isExcludedNonCallPath("Music/Recordings/Call Recordings")).isFalse()
        assertThat(FolderMatcher.isExcludedNonCallPath("Music/BCR")).isFalse()
        assertThat(FolderMatcher.isExcludedNonCallPath("Recordings/Call")).isFalse()
        assertThat(FolderMatcher.isExcludedNonCallPath("MIUI/sound_recorder/call_rec")).isFalse()
        assertThat(FolderMatcher.isExcludedNonCallPath("PhoneRecord")).isFalse()
    }

    @Test
    fun `resolveCallRecordingRoot collapses nested date and SIM folders without collapsing Recordings Call to Recordings`() {
        assertThat(FolderMatcher.resolveCallRecordingRoot("Record/Call/2026-11")).isEqualTo("Record/Call")
        assertThat(FolderMatcher.resolveCallRecordingRoot("Record/Call/SIM1/2026")).isEqualTo("Record/Call")
        assertThat(FolderMatcher.resolveCallRecordingRoot("MIUI/sound_recorder/call_rec/202611")).isEqualTo("MIUI/sound_recorder/call_rec")
        assertThat(FolderMatcher.resolveCallRecordingRoot("CubeCallRecorder/All/2026-11-28")).isEqualTo("CubeCallRecorder/All")
        assertThat(FolderMatcher.resolveCallRecordingRoot("CustomApp/CallRecordings/2026/11")).isEqualTo("CustomApp/CallRecordings")

        // Critical: Recordings/Call must stay Recordings/Call, never collapse into generic Recordings
        assertThat(FolderMatcher.resolveCallRecordingRoot("Recordings/Call")).isEqualTo("Recordings/Call")
    }

    @Test
    fun `scoreCallRecordingFilename detects real call recording names and rejects songs`() {
        assertThat(FolderMatcher.isCallLikeFilename("Call recording +919876543210_261128_143022.m4a")).isTrue()
        assertThat(FolderMatcher.isCallLikeFilename("Call@10086(10086)_20261128143022.mp3")).isTrue()
        assertThat(FolderMatcher.isCallLikeFilename("Record-20261128-143022.amr")).isTrue()
        assertThat(FolderMatcher.isCallLikeFilename("20261128_143022_+15551234567.ogg")).isTrue()

        assertThat(FolderMatcher.isCallLikeFilename("Coldplay - Yellow.mp3")).isFalse()
        assertThat(FolderMatcher.isCallLikeFilename("notification_chime.ogg")).isFalse()
        assertThat(FolderMatcher.isCallLikeFilename("call_temp_123.tmp")).isFalse()
    }

    @Test
    fun `normalizePath strips primary and emulated prefixes regardless of case`() {
        assertThat(FolderMatcher.normalizePath("Primary:Recordings/Call")).isEqualTo("recordings/call")
        assertThat(FolderMatcher.normalizePath("/STORAGE/EMULATED/0/Recordings/Call/")).isEqualTo("recordings/call")
        assertThat(FolderMatcher.normalizePath("PRIMARY:Music\\BCR")).isEqualTo("music/bcr")
    }
}
