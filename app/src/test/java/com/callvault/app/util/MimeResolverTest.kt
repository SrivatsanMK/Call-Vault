package com.callvault.app.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MimeResolverTest {

    @Test
    fun `resolveMimeType maps standard audio extensions without wildcard`() {
        val tests = mapOf(
            "test.m4a" to "audio/mp4",
            "test.aac" to "audio/mp4",
            "test.mp3" to "audio/mpeg",
            "test.amr" to "audio/amr",
            "test.wav" to "audio/wav",
            "test.ogg" to "audio/ogg",
            "test.opus" to "audio/ogg",
            "test.3gp" to "video/3gpp"
        )

        for ((filename, expectedMime) in tests) {
            val result = MimeResolver.resolveMimeType(null, null, filename)
            assertThat(result).isEqualTo(expectedMime)
            assertThat(result).isNotEqualTo("audio/*")
        }
    }

    @Test
    fun `resolveMimeType falls back to application octet-stream for unknown extension`() {
        val result = MimeResolver.resolveMimeType(null, null, "unknown_data.xyz")

        assertThat(result).isEqualTo("application/octet-stream")
        assertThat(result).isNotEqualTo("audio/*")
    }

    @Test
    fun `resolveMimeType falls back to application octet-stream for null or extensionless file`() {
        assertThat(MimeResolver.resolveMimeType(null, null, null)).isEqualTo("application/octet-stream")
        assertThat(MimeResolver.resolveMimeType(null, null, "noextension")).isEqualTo("application/octet-stream")
    }
}
