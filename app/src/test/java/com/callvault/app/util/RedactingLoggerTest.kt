package com.callvault.app.util

import com.callvault.app.BuildConfig
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test

class RedactingLoggerTest {

    @After
    fun restorePrinter() {
        RedactingLogger.printer = object : RedactingLogger.LogPrinter {
            override fun print(priority: Int, tag: String, message: String, throwable: Throwable?) {
                println("[$priority][$tag] $message")
            }
        }
    }

    @Test
    fun `redacts call recording filenames`() {
        val input = "Processing file call_recording_20261124_0915.m4a for backup"
        val output = RedactingLogger.redact(input)
        assertThat(output).doesNotContain("call_recording_20261124_0915.m4a")
        assertThat(output).contains("[REDACTED_FILENAME]")
    }

    @Test
    fun `redacts various audio file extensions`() {
        val extensions = listOf("mp3", "wav", "amr", "aac", "ogg", "3gp", "flac", "opus")
        for (ext in extensions) {
            val input = "Found recording audio_track.$ext in directory"
            val output = RedactingLogger.redact(input)
            assertThat(output).doesNotContain("audio_track.$ext")
            assertThat(output).contains("[REDACTED_FILENAME]")
        }
    }

    @Test
    fun `redacts phone numbers in various formats`() {
        val numbers = listOf(
            "+1-800-555-0199",
            "+919876543210",
            "(555) 234-5678",
            "555-345-6789",
            "9876543210"
        )
        for (num in numbers) {
            val input = "Call from $num completed"
            val output = RedactingLogger.redact(input)
            assertThat(output).doesNotContain(num)
            assertThat(output).contains("[REDACTED_PHONE]")
        }
    }

    @Test
    fun `redacts OAuth tokens and authorization headers`() {
        val input1 = "Authenticated with token ya29.a0AfH6SMBabc123xyz"
        val output1 = RedactingLogger.redact(input1)
        assertThat(output1).doesNotContain("ya29.a0AfH6SMBabc123xyz")
        assertThat(output1).contains("[REDACTED_TOKEN]")

        val input2 = "Header: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"
        val output2 = RedactingLogger.redact(input2)
        assertThat(output2).doesNotContain("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9")
        assertThat(output2).contains("[REDACTED_TOKEN]")
    }

    @Test
    fun `redacts email addresses`() {
        val input = "User account vault.user@example.com connected to Drive"
        val output = RedactingLogger.redact(input)
        assertThat(output).doesNotContain("vault.user@example.com")
        assertThat(output).contains("[REDACTED_EMAIL]")
    }

    @Test
    fun `preserves normal non-sensitive log messages`() {
        val input = "WorkManager periodic sync worker scheduled successfully"
        val output = RedactingLogger.redact(input)
        assertThat(output).isEqualTo(input)
    }

    @Test
    fun `redacts content file and http URIs`() {
        val inputs = listOf(
            "Selected folder content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall",
            "Local cache file:///storage/emulated/0/CallRecordings/call_987654.m4a failed",
            "Resuming session https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=abc123secret"
        )
        for (input in inputs) {
            val output = RedactingLogger.redact(input)
            assertThat(output).contains("[REDACTED_URI]")
            assertThat(output).doesNotContain("content://")
            assertThat(output).doesNotContain("file:///")
            assertThat(output).doesNotContain("https://")
            assertThat(output).doesNotContain("abc123secret")
        }
    }

    @Test
    fun `redacts extended recording and temp filenames including parentheses`() {
        val filenames = listOf("Call recording (1).awb", "chunk_upload.tmp", "partial_01.part", "app_diag.log")
        for (name in filenames) {
            val output = RedactingLogger.redact("Uploading $name now")
            assertThat(output).doesNotContain(name)
            assertThat(output).contains("[REDACTED_FILENAME]")
        }
    }

    @Test
    fun `redacts Drive IDs sessionUri and dotted ya29 or refresh tokens`() {
        val inputs = listOf(
            "Created file driveId=1AbCdEfGhIjK0987 in folderId: 0BxDriveSecret",
            "Uploaded driveFileId=9XyZ_secret token ya29.a0AfH6SMB.dot.secret-token",
            "Refresh 1//04abcdef_ghijk-123 and sessionUri=upload-session-secret"
        )
        for (input in inputs) {
            val output = RedactingLogger.redact(input)
            assertThat(output).doesNotContain("1AbCdEfGhIjK0987")
            assertThat(output).doesNotContain("0BxDriveSecret")
            assertThat(output).doesNotContain("9XyZ_secret")
            assertThat(output).doesNotContain("ya29.a0AfH6SMB.dot.secret-token")
            assertThat(output).doesNotContain("1//04abcdef_ghijk-123")
            assertThat(output).doesNotContain("upload-session-secret")
        }
    }

    @Test
    fun `logger methods print only redacted messages and stacktraces even in debug`() {
        val recorded = mutableListOf<Pair<Int, String>>()
        RedactingLogger.printer = object : RedactingLogger.LogPrinter {
            override fun print(priority: Int, tag: String, message: String, throwable: Throwable?) {
                recorded += priority to message
            }
        }

        val sensitiveEx = IllegalStateException(
            "Upload failed for alice@gmail.com at content://tree/Recordings/secret.m4a driveId=1DriveSecret99"
        )
        RedactingLogger.v("TestTag", "Verbose user=alice@gmail.com file=secret.m4a", sensitiveEx)
        RedactingLogger.d("TestTag", "Debug token ya29.secret.123 uri=content://foo/bar.wav", sensitiveEx)
        RedactingLogger.i("TestTag", "Info email alice@gmail.com folderId=1DriveFolderId123")
        RedactingLogger.w("TestTag", "Warn call_0915.m4a for user@example.com")
        RedactingLogger.e("TestTag", "Error driveFileId=99DriveFileId", sensitiveEx)

        // Info/Warn/Error always log; Debug/Verbose only log when BuildConfig.DEBUG == true
        val expectedCount = if (BuildConfig.DEBUG) 5 else 3
        assertThat(recorded).hasSize(expectedCount)

        for ((_, msg) in recorded) {
            assertThat(msg).doesNotContain("alice@gmail.com")
            assertThat(msg).doesNotContain("user@example.com")
            assertThat(msg).doesNotContain("secret.m4a")
            assertThat(msg).doesNotContain("bar.wav")
            assertThat(msg).doesNotContain("call_0915.m4a")
            assertThat(msg).doesNotContain("content://")
            assertThat(msg).doesNotContain("ya29.secret.123")
            assertThat(msg).doesNotContain("1DriveSecret99")
            assertThat(msg).doesNotContain("1DriveFolderId123")
            assertThat(msg).doesNotContain("99DriveFileId")
        }
    }

    @Test
    fun `redacts Google Web Client IDs and GOCSPX client secrets`() {
        val clientId = "123456789012-abc123def456.apps.googleusercontent.com"
        val secret = "GOCSPX-AbCdEf123456_secret"
        val output = RedactingLogger.redact("Auth failed for client=$clientId and $secret")

        assertThat(output).doesNotContain(clientId)
        assertThat(output).doesNotContain(secret)
        assertThat(output).contains("[REDACTED_CLIENT_ID]")
        assertThat(output).contains("[REDACTED_SECRET]")
    }
}
