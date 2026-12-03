package com.callvault.app.domain.source

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderMatcherEdgeCasesTest {

    @Test
    fun `unusual audio extensions are recognized as valid audio`() {
        val extensions = listOf("flac", "caf", "wma", "m4b", "opus", "awb", "oga", "webm")
        for (ext in extensions) {
            assertTrue("Expected extension .$ext to be supported", FolderMatcher.isAudioExtensionSupported(ext))
            assertTrue("Expected filename call.$ext to be audio", FolderMatcher.isFilenameAudio("call.$ext"))
        }
    }

    @Test
    fun `temporary and incomplete files are correctly detected and rejected as audio`() {
        val tempFiles = listOf(
            "call_recording_123.tmp",
            "voice_call.temp",
            "recording.part",
            "call_audio.filepart",
            "audio_track.crdownload",
            "ongoing_call.recording",
            ".pending_1700000000_call.m4a"
        )
        for (name in tempFiles) {
            assertTrue("Expected $name to be identified as temporary", FolderMatcher.isTemporaryFile(name))
            assertFalse("Temporary file $name must not be identified as ready audio", FolderMatcher.isFilenameAudio(name))
        }
    }

    @Test
    fun `filenames with non-ASCII and Unicode characters are handled safely`() {
        val unicodeNames = listOf(
            "تسجيل_مكالمة_2026.m4a", // Arabic
            "Запись_звонка_12.mp3",  // Cyrillic
            "通话录音_20260520.aac",  // Chinese
            "कॉल_रिकॉर्डिंग_१.wav",    // Hindi
            "Enregistrement_appel_café.opus", // Accents
            "Call_📞_Secure.m4a"     // Emoji
        )
        for (name in unicodeNames) {
            assertFalse("Unicode name $name should not be marked temporary", FolderMatcher.isTemporaryFile(name))
            assertTrue("Unicode name $name should be recognized as valid audio", FolderMatcher.isFilenameAudio(name))
        }
    }

    @Test
    fun `subfolder path matching correctly matches deeply nested recording paths`() {
        val target = "Recordings/Call"
        val nestedFiles = listOf(
            "Recordings/Call/recording.m4a",
            "Recordings/Call/2026/05/call_12.m4a",
            "Recordings/Call/sim1/voice.mp3",
            "primary:Recordings/Call/sub/deep/recording.aac"
        )
        for (path in nestedFiles) {
            assertTrue("Expected path $path to match target $target", FolderMatcher.isPathMatching(path, target))
        }

        assertFalse(FolderMatcher.isPathMatching("Music/Rock/song.mp3", target))
    }
}
