package com.callvault.app.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * Helper for inspecting the app's package name and APK signing certificate fingerprints.
 */
object SigningInfo {

    private val HEX_CHARS = "0123456789ABCDEF".toCharArray()

    fun getPackageName(context: Context): String = context.packageName

    fun getSigningSha1(context: Context): String? =
        getSigningDigest(context, "SHA-1")

    fun getSigningSha256(context: Context): String? =
        getSigningDigest(context, "SHA-256")

    fun getSha256(context: Context): String? =
        getSigningSha256(context)

    internal fun computeDigestHex(certBytes: ByteArray, algorithm: String): String {
        val digestBytes = MessageDigest.getInstance(algorithm).digest(certBytes)
        return formatColonSeparatedHex(digestBytes)
    }

    internal fun formatColonSeparatedHex(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder(bytes.size * 3 - 1)
        for (i in bytes.indices) {
            if (i > 0) sb.append(':')
            val value = bytes[i].toInt() and 0xFF
            sb.append(HEX_CHARS[value ushr 4])
            sb.append(HEX_CHARS[value and 0x0F])
        }
        return sb.toString()
    }

    private fun getSigningDigest(context: Context, algorithm: String): String? {
        return try {
            val packageManager = context.packageManager ?: return null
            val packageName = context.packageName ?: return null
            val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
            val signingInfo = packageInfo?.signingInfo ?: return null
            val signature = if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners?.firstOrNull()
            } else {
                signingInfo.signingCertificateHistory?.lastOrNull()
                    ?: signingInfo.apkContentsSigners?.firstOrNull()
            } ?: return null
            computeDigestHex(signature.toByteArray(), algorithm)
        } catch (_: Exception) {
            null
        }
    }
}
