package com.callvault.app.util

import android.content.ContentResolver
import android.net.Uri
import android.webkit.MimeTypeMap

object MimeResolver {

    const val FALLBACK_MIME_TYPE = "application/octet-stream"

    /**
     * Resolves the MIME type for an audio file reference/URI:
     * 1. Checks contentResolver.getType(uri)
     * 2. Checks MimeTypeMap by file extension
     * 3. Falls back to application/octet-stream
     *
     * In accordance with requirements: NEVER returns wildcard "audio/*" or "*/*".
     */
    fun resolveMimeType(
        contentResolver: ContentResolver?,
        uri: Uri?,
        filename: String? = null
    ): String {
        // 1. Try contentResolver.getType(uri)
        if (contentResolver != null && uri != null) {
            try {
                val resolvedType = contentResolver.getType(uri)
                if (!resolvedType.isNullOrBlank() &&
                    !resolvedType.equals("audio/*", ignoreCase = true) &&
                    !resolvedType.equals("*/*", ignoreCase = true)
                ) {
                    return resolvedType
                }
            } catch (_: Exception) {
                // Resolution exception ignored; fall back to extension lookup
            }
        }

        // 2. Try MimeTypeMap by file extension
        val extension = getFileExtension(uri, filename)
        if (!extension.isNullOrBlank()) {
            val mimeFromMap = try {
                MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(extension.lowercase())
            } catch (_: Throwable) {
                null
            }
            if (!mimeFromMap.isNullOrBlank() &&
                !mimeFromMap.equals("audio/*", ignoreCase = true) &&
                !mimeFromMap.equals("*/*", ignoreCase = true)
            ) {
                return mimeFromMap
            }

            // Standard audio container mappings for Android where MimeTypeMap may be empty or inaccurate
            when (extension.lowercase()) {
                "m4a", "aac" -> return "audio/mp4"
                "mp3" -> return "audio/mpeg"
                "amr" -> return "audio/amr"
                "wav" -> return "audio/wav"
                "ogg", "opus" -> return "audio/ogg"
                "3gp" -> return "video/3gpp"
                "flac" -> return "audio/flac"
            }
        }

        // 3. Fallback: application/octet-stream (never audio/*)
        return FALLBACK_MIME_TYPE
    }

    private fun getFileExtension(uri: Uri?, filename: String?): String? {
        val name = filename ?: uri?.lastPathSegment ?: return null
        val dotIndex = name.lastIndexOf('.')
        return if (dotIndex != -1 && dotIndex < name.length - 1) {
            name.substring(dotIndex + 1)
        } else {
            null
        }
    }
}
