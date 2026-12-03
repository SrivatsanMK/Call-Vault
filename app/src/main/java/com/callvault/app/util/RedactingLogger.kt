package com.callvault.app.util

import java.io.PrintWriter
import java.io.StringWriter
import java.util.regex.Pattern

/**
 * A privacy-first logging wrapper that ensures no sensitive information is leaked into Logcat.
 * In accordance with CallVault project rules:
 * "Never log filenames, phone numbers, URIs, emails, Drive IDs, or tokens."
 */
object RedactingLogger {

    private const val DEFAULT_TAG = "CallVault"

    // Sensitive patterns to redact (ordered from most specific URI/filename/token to broader patterns)
    private val URI_PATTERN = Pattern.compile(
        """(?i)(?:content|file|https?|android\.resource)://[^\s'"<>]+"""
    )
    private val FILENAME_PATTERN = Pattern.compile(
        """(?i)[\w+\-.()\[\]]+\.(m4a|mp3|wav|amr|awb|aac|ogg|oga|spx|3gp|3gpp|flac|opus|wma|mp4|mkv|csv|json|txt|dat|tmp|part|log)\b"""
    )
    private val FILE_PATH_PATTERN = Pattern.compile(
        """(?i)(?:(?<=^|[\s:="'(])(?:/[a-zA-Z0-9_.@%\-()]+)+|\b[a-zA-Z]:\\[a-zA-Z0-9_\.\-\\ ]+|\b(?:storage/emulated/\d+|Recordings?|MIUI/sound_recorder)/[^\s'"<>]+)"""
    )
    private val TOKEN_PATTERN = Pattern.compile(
        """(?i)(ya29\.[a-zA-Z0-9_\.\-]+|1//[a-zA-Z0-9_\-]+|eyJ[a-zA-Z0-9_\-]+\.[a-zA-Z0-9_\-]+\.[a-zA-Z0-9_\-]+|bearer\s+[a-zA-Z0-9_\.\-]+|[a-f0-9]{32,64}|(?:access_token|refresh_token|token|secret|driveId|driveFileId|folderId|sessionUri)[=:\s]+[^\s,)]+)"""
    )
    private val CLIENT_ID_PATTERN = Pattern.compile(
        """\b[0-9]+-[a-zA-Z0-9_-]+\.apps\.googleusercontent\.com\b"""
    )
    private val CLIENT_SECRET_PATTERN = Pattern.compile(
        """(?i)\bGOCSPX-[a-zA-Z0-9_-]+"""
    )
    private val EMAIL_PATTERN = Pattern.compile(
        """[a-zA-Z0-9_.+-]+@[a-zA-Z0-9-]+\.[a-zA-Z0-9-.]+"""
    )
    private val PHONE_PATTERN = Pattern.compile(
        """(\+?\d{1,3}[-.\s]?)?(\(?\d{3}\)?[-.\s]?)?\d{3}[-.\s]?\d{4}|\b\d{7,15}\b"""
    )

    // Delegate interface for testability without Android Log stub failures
    interface LogPrinter {
        fun print(priority: Int, tag: String, message: String, throwable: Throwable?)
    }

    private class AndroidLogPrinter : LogPrinter {
        override fun print(priority: Int, tag: String, message: String, throwable: Throwable?) {
            try {
                when (priority) {
                    2 -> android.util.Log.v(tag, message)
                    3 -> android.util.Log.d(tag, message)
                    4 -> android.util.Log.i(tag, message)
                    5 -> android.util.Log.w(tag, message)
                    6 -> android.util.Log.e(tag, message)
                }
            } catch (e: RuntimeException) {
                // In local unit tests where android.util.Log is not mocked
                println("[$priority][$tag] $message")
            }
        }
    }

    var printer: LogPrinter = AndroidLogPrinter()

    fun redact(message: String): String {
        var sanitized = message
        // Redact URIs first so content:// / file:// / https:// never leak path or query params
        sanitized = URI_PATTERN.matcher(sanitized).replaceAll("[REDACTED_URI]")
        // Redact filenames before file paths
        sanitized = FILENAME_PATTERN.matcher(sanitized).replaceAll("[REDACTED_FILENAME]")
        // Redact file paths
        sanitized = FILE_PATH_PATTERN.matcher(sanitized).replaceAll("[REDACTED_PATH]")
        // Redact tokens, secrets & Drive IDs
        sanitized = TOKEN_PATTERN.matcher(sanitized).replaceAll("[REDACTED_TOKEN]")
        // Redact OAuth Web Client IDs and Client Secrets before phone/digit patterns
        sanitized = CLIENT_ID_PATTERN.matcher(sanitized).replaceAll("[REDACTED_CLIENT_ID]")
        sanitized = CLIENT_SECRET_PATTERN.matcher(sanitized).replaceAll("[REDACTED_SECRET]")
        // Redact email addresses
        sanitized = EMAIL_PATTERN.matcher(sanitized).replaceAll("[REDACTED_EMAIL]")
        // Redact phone numbers
        sanitized = PHONE_PATTERN.matcher(sanitized).replaceAll("[REDACTED_PHONE]")
        return sanitized
    }

    private fun formatFullMessage(message: String, throwable: Throwable?): String {
        val redactedMsg = redact(message)
        if (throwable == null) return redactedMsg
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        return "$redactedMsg\n${redact(sw.toString()).trimEnd()}"
    }

    fun v(tag: String = DEFAULT_TAG, message: String, throwable: Throwable? = null) {
        if (!com.callvault.app.BuildConfig.DEBUG) return
        printer.print(2, tag, formatFullMessage(message, throwable), null)
    }

    fun d(tag: String = DEFAULT_TAG, message: String, throwable: Throwable? = null) {
        if (!com.callvault.app.BuildConfig.DEBUG) return
        printer.print(3, tag, formatFullMessage(message, throwable), null)
    }

    fun i(tag: String = DEFAULT_TAG, message: String, throwable: Throwable? = null) {
        printer.print(4, tag, formatFullMessage(message, throwable), null)
    }

    fun w(tag: String = DEFAULT_TAG, message: String, throwable: Throwable? = null) {
        printer.print(5, tag, formatFullMessage(message, throwable), null)
    }

    fun e(tag: String = DEFAULT_TAG, message: String, throwable: Throwable? = null) {
        printer.print(6, tag, formatFullMessage(message, throwable), null)
    }
}
