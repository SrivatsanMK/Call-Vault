package com.callvault.app.domain.scanner

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.net.toUri
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.util.ChecksumUtil
import com.callvault.app.util.RedactingLogger
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale

/**
 * Shared local audio readability, metadata/duration, and checksum verification helper used by both
 * [StabilityChecker] (fast path, slow path, and timeout diagnosis) and
 * [com.callvault.app.domain.usecase.UploadProcessor] (pre-upload guard for unverified / retried items).
 */
internal object LocalAudioValidator {

    private const val TAG = "LocalAudioValidator"

    const val MIN_VALID_AUDIO_BYTES = 12L * 1024L
    const val FAILURE_REASON_UNREADABLE = "File could not be read"
    const val FAILURE_REASON_INVALID_AUDIO = "File too small / invalid audio"

    val STANDARD_DURATION_FORMATS = setOf(
        "m4a", "mp3", "amr", "3gp", "aac", "wav", "ogg", "opus"
    )

    sealed interface HeaderStatus {
        data object Unreadable : HeaderStatus
        data object InvalidStandardDuration : HeaderStatus
        data object ValidDuration : HeaderStatus
        data object NeedsFullStreamCheck : HeaderStatus
    }

    sealed interface ValidationResult {
        data class Valid(
            val checksum: String,
            val actualSizeBytes: Long? = null
        ) : ValidationResult

        data class Invalid(val reason: String) : ValidationResult
    }

    fun isStandardDurationFormat(fileFormat: String): Boolean =
        fileFormat.trim().lowercase(Locale.ROOT) in STANDARD_DURATION_FORMATS

    private fun parseUriOrNull(fileRef: String): Uri? {
        if (fileRef.isBlank()) return null
        return runCatching<Uri?> { fileRef.toUri() }.getOrNull()
    }

    fun canOpenForReading(context: Context, fileRef: String): Boolean {
        val uri = parseUriOrNull(fileRef) ?: return false
        if (uri.scheme == "file") {
            val file = File(uri.path ?: "")
            return file.exists() && file.isFile && file.length() > 0L
        }
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                pfd.statSize > 0L || pfd.statSize == -1L
            } ?: context.contentResolver.openInputStream(uri)?.use { true } ?: false
        } catch (_: Exception) {
            false
        }
    }

    fun probeReadableSizeBytes(context: Context, fileRef: String, fallbackSizeBytes: Long): Long {
        val uri = parseUriOrNull(fileRef) ?: return fallbackSizeBytes
        if (uri.scheme == "file") {
            val file = File(uri.path ?: "")
            return if (file.exists() && file.isFile) file.length() else -1L
        }
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                if (pfd.statSize >= 0L) pfd.statSize else fallbackSizeBytes
            } ?: fallbackSizeBytes
        } catch (_: Exception) {
            fallbackSizeBytes
        }
    }

    fun extractDurationMs(context: Context, fileRef: String): Long {
        val uri = parseUriOrNull(fileRef) ?: return 0L
        var durationMs = 0L
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            durationMs = durationStr?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            RedactingLogger.w(TAG, "Could not extract audio metadata duration")
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
                // Safe ignore
            }
        }
        return durationMs
    }

    /**
     * Secondary container check for short/KB recordings where [MediaMetadataRetriever] reports
     * `0` duration despite valid encoded audio frames. Confirms the container parses cleanly and
     * exposes at least one audio track with decodable sample metadata.
     */
    fun hasValidAudioTrackWithExtractor(context: Context, fileRef: String): Boolean {
        val uri = parseUriOrNull(fileRef) ?: return false
        val extractor = MediaExtractor()
        return try {
            if (uri.scheme == "file") {
                val path = uri.path ?: return false
                extractor.setDataSource(path)
            } else {
                extractor.setDataSource(context, uri, null)
            }
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("audio/", ignoreCase = true)) continue

                val hasDuration = format.containsKey(MediaFormat.KEY_DURATION) &&
                    format.getLong(MediaFormat.KEY_DURATION) > 0L
                val hasRateOrChannel = (format.containsKey(MediaFormat.KEY_SAMPLE_RATE) &&
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE) > 0) ||
                    (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT) &&
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) > 0)
                if (hasDuration || hasRateOrChannel) {
                    return true
                }
                extractor.selectTrack(i)
                if (extractor.sampleTime >= 0L) {
                    return true
                }
            }
            false
        } catch (_: Exception) {
            false
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
                // Safe ignore
            }
        }
    }

    fun computeChecksum(context: Context, fileRef: String): String? {
        val uri = parseUriOrNull(fileRef) ?: return null
        return try {
            openStreamForUri(context, uri)?.use { stream ->
                ChecksumUtil.calculateSha256NonEmpty(stream)
            }
        } catch (e: Exception) {
            RedactingLogger.e(TAG, "Failed calculating streaming checksum", e)
            null
        }
    }

    fun computeChecksumWithFullReadVerification(context: Context, fileRef: String): String? {
        val uri = parseUriOrNull(fileRef) ?: return null
        return try {
            openStreamForUri(context, uri)?.use { stream ->
                ChecksumUtil.calculateSha256NonEmpty(stream)
            }
        } catch (e: Exception) {
            RedactingLogger.w(TAG, "Full-open checksum verification failed", e)
            null
        }
    }

    fun diagnoseFailureReason(
        fileFormat: String,
        exists: Boolean,
        sizeBytes: Long,
        canOpen: () -> Boolean,
        extractDuration: () -> Long,
        hasValidTrack: () -> Boolean = { false }
    ): String {
        if (!exists || sizeBytes <= 0L || !canOpen()) {
            return FAILURE_REASON_UNREADABLE
        }
        val durationMs = extractDuration()
        val isStandard = isStandardDurationFormat(fileFormat)
        if (sizeBytes < MIN_VALID_AUDIO_BYTES && ((durationMs <= 0L && !hasValidTrack()) || isStandard)) {
            return FAILURE_REASON_INVALID_AUDIO
        }
        if (isStandard && durationMs <= 0L && !hasValidTrack()) {
            return FAILURE_REASON_INVALID_AUDIO
        }
        return FAILURE_REASON_UNREADABLE
    }

    fun inspectHeader(
        context: Context,
        recording: RecordingEntity,
        canOpen: (String) -> Boolean = { ref -> canOpenForReading(context, ref) },
        extractDuration: (String) -> Long = { ref -> extractDurationMs(context, ref) },
        hasValidAudioTrack: (String) -> Boolean = { ref -> hasValidAudioTrackWithExtractor(context, ref) }
    ): HeaderStatus {
        val fileRef = recording.localFileReference
        if (!canOpen(fileRef)) {
            return HeaderStatus.Unreadable
        }
        val durationMs = extractDuration(fileRef)
        if (durationMs > 0L) {
            return HeaderStatus.ValidDuration
        }
        return if (isStandardDurationFormat(recording.fileFormat)) {
            if (hasValidAudioTrack(fileRef)) {
                HeaderStatus.NeedsFullStreamCheck
            } else {
                HeaderStatus.InvalidStandardDuration
            }
        } else {
            HeaderStatus.NeedsFullStreamCheck
        }
    }

    fun resolveChecksumForHeader(
        context: Context,
        recording: RecordingEntity,
        headerStatus: HeaderStatus,
        fullOpenStreamCheck: ((String) -> Boolean)? = null,
        computeSha256: (String) -> String? = { ref -> computeChecksum(context, ref) },
        computeFullReadSha256: (String) -> String? = { ref ->
            computeChecksumWithFullReadVerification(context, ref)
        },
        probeActualSize: (String, Long) -> Long = { ref, fallback -> probeReadableSizeBytes(context, ref, fallback) }
    ): ValidationResult {
        val fileRef = recording.localFileReference
        val actualSize = probeActualSize(fileRef, recording.fileSize).takeIf { it > 0L }
        val effectiveSize = actualSize ?: recording.fileSize

        return when (headerStatus) {
            HeaderStatus.Unreadable -> ValidationResult.Invalid(FAILURE_REASON_UNREADABLE)
            HeaderStatus.InvalidStandardDuration -> ValidationResult.Invalid(FAILURE_REASON_INVALID_AUDIO)
            HeaderStatus.ValidDuration -> {
                val checksum = recording.checksum ?: computeSha256(fileRef)
                if (checksum != null) {
                    ValidationResult.Valid(checksum = checksum, actualSizeBytes = actualSize)
                } else {
                    ValidationResult.Invalid(FAILURE_REASON_UNREADABLE)
                }
            }
            HeaderStatus.NeedsFullStreamCheck -> {
                val checksum = if (fullOpenStreamCheck != null) {
                    if (!fullOpenStreamCheck(fileRef)) null else recording.checksum ?: computeSha256(fileRef)
                } else {
                    recording.checksum ?: computeFullReadSha256(fileRef)
                }
                if (checksum != null) {
                    ValidationResult.Valid(checksum = checksum, actualSizeBytes = actualSize)
                } else {
                    ValidationResult.Invalid(
                        diagnoseFailureReason(
                            fileFormat = recording.fileFormat,
                            exists = true,
                            sizeBytes = effectiveSize,
                            canOpen = { true },
                            extractDuration = { 0L }
                        )
                    )
                }
            }
        }
    }

    fun validateAndComputeChecksum(
        context: Context,
        recording: RecordingEntity,
        canOpen: (String) -> Boolean = { ref -> canOpenForReading(context, ref) },
        extractDuration: (String) -> Long = { ref -> extractDurationMs(context, ref) },
        fullOpenStreamCheck: ((String) -> Boolean)? = null,
        computeSha256: (String) -> String? = { ref -> computeChecksum(context, ref) },
        computeFullReadSha256: (String) -> String? = { ref ->
            computeChecksumWithFullReadVerification(context, ref)
        },
        probeActualSize: (String, Long) -> Long = { ref, fallback ->
            probeReadableSizeBytes(context, ref, fallback)
        }
    ): ValidationResult {
        val headerStatus = inspectHeader(
            context = context,
            recording = recording,
            canOpen = canOpen,
            extractDuration = extractDuration
        )
        return resolveChecksumForHeader(
            context = context,
            recording = recording,
            headerStatus = headerStatus,
            fullOpenStreamCheck = fullOpenStreamCheck,
            computeSha256 = computeSha256,
            computeFullReadSha256 = computeFullReadSha256,
            probeActualSize = probeActualSize
        )
    }

    private fun openStreamForUri(context: Context, uri: Uri): InputStream? {
        if (uri.scheme == "file") {
            val file = File(uri.path ?: "")
            if (!file.exists() || !file.isFile) return null
            return FileInputStream(file)
        }
        return context.contentResolver.openInputStream(uri)
    }
}
