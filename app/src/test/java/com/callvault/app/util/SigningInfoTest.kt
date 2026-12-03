package com.callvault.app.util

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SigningInfoTest {

    @Test
    fun `formatColonSeparatedHex formats bytes as uppercase colon separated hex`() {
        val bytes = byteArrayOf(0x00, 0x0A, 0x1B, 0x7F, 0x80.toByte(), 0xAB.toByte(), 0xFF.toByte())
        val formatted = SigningInfo.formatColonSeparatedHex(bytes)

        assertThat(formatted).isEqualTo("00:0A:1B:7F:80:AB:FF")
    }

    @Test
    fun `formatColonSeparatedHex handles empty and single byte arrays`() {
        assertThat(SigningInfo.formatColonSeparatedHex(byteArrayOf())).isEmpty()
        assertThat(SigningInfo.formatColonSeparatedHex(byteArrayOf(0x05))).isEqualTo("05")
    }

    @Test
    fun `computeDigestHex produces expected uppercase colon separated SHA-1`() {
        // Known SHA-1 of "abc": a9993e364706816aba3e25717850c26c9cd0d89d
        val sha1 = SigningInfo.computeDigestHex("abc".toByteArray(Charsets.UTF_8), "SHA-1")

        assertThat(sha1).isEqualTo("A9:99:3E:36:47:06:81:6A:BA:3E:25:71:78:50:C2:6C:9C:D0:D8:9D")
        assertThat(sha1).matches("^([0-9A-F]{2}:){19}[0-9A-F]{2}$")
    }

    @Test
    fun `computeDigestHex produces expected uppercase colon separated SHA-256`() {
        // Known SHA-256 of "abc": ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad
        val sha256 = SigningInfo.computeDigestHex("abc".toByteArray(Charsets.UTF_8), "SHA-256")

        assertThat(sha256).isEqualTo(
            "BA:78:16:BF:8F:01:CF:EA:41:41:40:DE:5D:AE:22:23:B0:03:61:A3:96:17:7A:9C:B4:10:FF:61:F2:00:15:AD"
        )
        assertThat(sha256).matches("^([0-9A-F]{2}:){31}[0-9A-F]{2}$")
    }

    @Test
    fun `getPackageName returns context packageName`() {
        val context = object : ContextWrapper(null) {
            override fun getPackageName(): String = "com.callvault.app"
        }

        assertThat(SigningInfo.getPackageName(context)).isEqualTo("com.callvault.app")
    }

    @Test
    fun `getSigningSha1 and getSha256 return null gracefully when PackageManager fails`() {
        val throwingContext = object : ContextWrapper(null) {
            override fun getPackageName(): String = "com.callvault.app"
            override fun getPackageManager(): PackageManager {
                throw RuntimeException("PackageManager unavailable")
            }
        }

        assertThat(SigningInfo.getSigningSha1(throwingContext)).isNull()
        assertThat(SigningInfo.getSigningSha256(throwingContext)).isNull()
        assertThat(SigningInfo.getSha256(throwingContext)).isNull()

        val nullBaseContext: Context = object : ContextWrapper(null) {
            override fun getPackageName(): String = "com.callvault.app"
        }

        assertThat(SigningInfo.getSigningSha1(nullBaseContext)).isNull()
        assertThat(SigningInfo.getSha256(nullBaseContext)).isNull()
    }
}
