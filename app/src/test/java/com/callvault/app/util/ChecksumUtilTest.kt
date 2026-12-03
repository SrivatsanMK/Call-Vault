package com.callvault.app.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream

class ChecksumUtilTest {

    @Test
    fun `calculateSha256 produces exact match for known string`() {
        val input = "CallVault Test Audio Payload"
        val expectedSha256 = "dd81c04905294741332ea1fec88e4937510f025b3def9f2b4c3cdeb8f9a77be7"

        val stream = ByteArrayInputStream(input.toByteArray(Charsets.UTF_8))
        val computed = ChecksumUtil.calculateSha256(stream)

        assertThat(computed).isEqualTo(expectedSha256)
    }

    @Test
    fun `calculateSha256 streams multiple chunks accurately`() {
        // Create 20KB test payload exceeding the 8KB buffer size
        val largePayload = ByteArray(20 * 1024) { (it % 256).toByte() }
        val stream = ByteArrayInputStream(largePayload)

        val hash1 = ChecksumUtil.calculateSha256(stream)
        val hash2 = ChecksumUtil.calculateSha256(largePayload)

        assertThat(hash1).isNotEmpty()
        assertThat(hash1).isEqualTo(hash2)
    }

    @Test
    fun `different content produces different checksums`() {
        val streamA = ByteArrayInputStream("audio_packet_1".toByteArray())
        val streamB = ByteArrayInputStream("audio_packet_2".toByteArray())

        val hashA = ChecksumUtil.calculateSha256(streamA)
        val hashB = ChecksumUtil.calculateSha256(streamB)

        assertThat(hashA).isNotEqualTo(hashB)
    }
}
