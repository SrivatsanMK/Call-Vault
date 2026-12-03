package com.callvault.app.domain.source

import java.util.Locale

/**
 * Pure Kotlin path-matching and call-recording heuristic utilities.
 */
object FolderMatcher {

    val SUPPORTED_EXTENSIONS = setOf(
        "m4a", "mp3", "amr", "3gp", "aac", "wav", "ogg", "opus", "awb",
        "wma", "flac", "caf", "oga", "webm", "act", "dss", "gsm", "m4b"
    )

    /**
     * Extensions commonly used by native dialers and recorders while writing
     * audio streams before final rename.
     */
    val TEMPORARY_EXTENSIONS = setOf(
        "tmp", "temp", "crdownload", "part", "filepart", "pending", "recording", "download"
    )

    private val EXPLICIT_CALL_PATH_SEGMENTS = setOf(
        "call", "calls", "call_rec", "callrec", "call recordings", "call_recordings",
        "callrecordings", "callrecord", "callrecords", "call_record", "phonerecord",
        "phonerecords", "phone_record", "cubecallrecorder", "acrcalls", "bcr",
        "callrecorder"
    )

    private val GENERIC_RECORDER_KEYWORDS = listOf(
        "record", "dialer", "voice", "phone", "sound_recorder", "voicerecorder", "soundrecorder"
    )

    private val EXCLUDED_EXACT_OR_ROOT_SEGMENTS = setOf(
        "android", "dcim", "pictures", "movies", "ringtones", "notifications",
        "alarms", "podcasts", "audiobooks", ".thumbnails", ".trash", ".trashed",
        "whatsapp", "whatsapp business", "telegram", "signal", "viber", "wechat",
        "line", "discord", "skype", "snapchat", "instagram", "facebook", "messenger", "imo"
    )

    /**
     * Common paths across OEM dialers (OnePlus/ColorOS/OxygenOS, Samsung, Xiaomi, Huawei, Pixel, Transsion).
     * Used only as recognition signals for folders that actually contain files on the device.
     */
    val SUGGESTED_OEM_PATHS = listOf(
        "Recordings/Call",
        "Recordings/Call Recordings",
        "Recordings/Phone",
        "Music/Recordings/Call Recordings",
        "Music/Recordings/Call",
        "MIUI/sound_recorder/call_rec",
        "sound_recorder/call_rec",
        "Recordings/call_rec",
        "Sounds/Call",
        "Sounds/CallRecord",
        "Sounds/CallRecordings",
        "Voice Recorder/Call",
        "VoiceRecorder/Call",
        "PhoneRecord",
        "Record/Call",
        "Call",
        "CallRecordings",
        "CallRecord"
    )

    /**
     * Common third-party call recorder folders.
     */
    val THIRD_PARTY_CALL_PATHS = listOf(
        "CubeCallRecorder/All",
        "CubeCallRecorder",
        "ACRCalls",
        "CallRecorder",
        "CallRecords",
        "Recordings/BCR",
        "Music/BCR",
        "BCR",
        "Boldbeast",
        "Truecaller/Recordings"
    )

    private val STRONG_CALL_FILENAME_TOKENS = listOf(
        "call recording", "call_recording", "call-recording",
        "callrec", "call_rec", "call-rec", "call@",
        "phonerecord", "call_record", "callrecord",
        "cube_", "acr_", "bcr_"
    )

    private val MEDIUM_CALL_FILENAME_REGEX = Regex(
        """(^|[_\-\s(\[])(call|incoming|outgoing|dialer|record|rec)([_\-\s)\].]|$)""",
        RegexOption.IGNORE_CASE
    )

    private val TIMESTAMP_FILENAME_REGEX = Regex(
        """(?:19|20)\d{2}[-_]?(?:0[1-9]|1[0-2])[-_]?(?:0[1-9]|[12]\d|3[01])(?:[-_\sT]?\d{2}[-_]?\d{2}(?:[-_]?\d{2})?)?|\d{6}[-_]\d{6}"""
    )

    private val PHONE_LIKE_REGEX = Regex(
        """(?<!\d)(?:\+\d[\d\s\-()]{5,15}\d|\d{7,15})(?!\d)"""
    )

    enum class CallPathTier(val priority: Int) {
        CUSTOM_PATH_WITH_CALL_FILES(1),
        RECORDER_PATH_WITH_CALL_FILES(2),
        OEM_SECONDARY_PATH(3),
        CROSS_OEM_OR_EXPLICIT_CALL_PATH(4),
        CURRENT_OEM_EXPLICIT_CALL_PATH(5)
    }

    data class FolderEvaluation(
        val tier: CallPathTier,
        val isOemMatch: Boolean,
        val isExplicitCallPath: Boolean,
        val score: Int
    )

    fun isAudioExtensionSupported(extension: String?): Boolean {
        if (extension.isNullOrBlank()) return false
        return SUPPORTED_EXTENSIONS.contains(extension.trim().lowercase(Locale.ROOT))
    }

    fun isFilenameAudio(filename: String?): Boolean {
        if (filename.isNullOrBlank()) return false
        if (isTemporaryFile(filename)) return false
        val ext = filename.substringAfterLast('.', "")
        return isAudioExtensionSupported(ext)
    }

    /**
     * Checks if a filename is a temporary or intermediate file.
     * Recorders on Xiaomi, Samsung, and OnePlus often write .tmp then rename.
     */
    fun isTemporaryFile(filename: String?): Boolean {
        if (filename.isNullOrBlank()) return false
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (TEMPORARY_EXTENSIONS.contains(ext)) return true
        val lower = filename.lowercase(Locale.ROOT)
        return lower.endsWith(".tmp") || lower.contains(".tmp.") || lower.endsWith(".part") || lower.startsWith(".pending")
    }

    fun normalizePath(path: String?): String {
        if (path.isNullOrBlank()) return ""
        return path
            .replace('\\', '/')
            .trim()
            .removePrefix("/")
            .removeSuffix("/")
            .lowercase(Locale.ROOT)
            .removePrefix("primary:")
            .removePrefix("storage/emulated/0/")
            .trim('/')
    }

    /**
     * Extracts the relative filesystem path from a SAF tree or document URI string
     * (e.g. content://.../tree/primary%3ARecordings%2FCall -> "Recordings/Call").
     */
    fun extractRelativePathFromSafUri(uriStr: String?): String? {
        if (uriStr.isNullOrBlank()) return null
        val decoded = try {
            java.net.URLDecoder.decode(uriStr, "UTF-8")
        } catch (_: Exception) {
            uriStr
        }
        val segment = decoded.substringAfterLast("/tree/").substringAfterLast("/document/")
        val cleanSegment = if (segment.contains(':')) segment.substringAfter(':') else segment
        val clean = cleanSegment.trim().removePrefix("/").removeSuffix("/")
        return if (clean.isNotBlank()) clean else null
    }

    /**
     * Extracts a storage-relative directory path from a legacy MediaStore DATA file path
     * (e.g. "/storage/emulated/0/Recordings/Call/rec.m4a" -> "Recordings/Call").
     */
    fun extractRelativeDirectoryFromDataPath(dataPath: String?): String? {
        if (dataPath.isNullOrBlank()) return null
        val slashFixed = dataPath.replace('\\', '/').trim()
        val lastSlash = slashFixed.lastIndexOf('/')
        if (lastSlash <= 0) return null
        val dir = slashFixed.substring(0, lastSlash).trim('/')
        val lower = dir.lowercase(Locale.ROOT)
        val rel = when {
            lower == "storage/emulated/0" -> ""
            lower.startsWith("storage/emulated/") -> {
                val afterEmulated = dir.substring("storage/emulated/".length)
                afterEmulated.substringAfter('/', "")
            }
            lower.startsWith("storage/") -> {
                val afterStorage = dir.substring("storage/".length)
                afterStorage.substringAfter('/', "")
            }
            lower.startsWith("sdcard/") -> dir.substring("sdcard/".length)
            else -> dir
        }.trim('/')
        return rel.takeIf { it.isNotEmpty() }
    }

    fun isPathMatching(fileRelativePath: String?, targetFolderPath: String?): Boolean {
        val normFile = normalizePath(fileRelativePath)
        val normTarget = normalizePath(targetFolderPath)

        if (normTarget.isEmpty()) return false
        if (normFile.isEmpty()) return false

        return normFile == normTarget ||
            normFile.startsWith("$normTarget/") ||
            normFile.endsWith("/$normTarget") ||
            normFile.endsWith(":$normTarget") ||
            normFile.contains("/$normTarget/") ||
            normFile.contains(":$normTarget/")
    }

    /**
     * Returns true for paths known to store non-call system, media, or messaging audio.
     */
    fun isExcludedNonCallPath(folderPath: String?): Boolean {
        val norm = normalizePath(folderPath)
        if (norm.isEmpty()) return true

        val segments = norm.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return true

        if (segments.any { seg ->
                seg in EXCLUDED_EXACT_OR_ROOT_SEGMENTS ||
                    seg.startsWith(".trashed") ||
                    seg.startsWith("whatsapp")
            }
        ) {
            return true
        }

        // Plain Music/ folders store songs unless specifically under OEM/third-party call paths.
        if (segments.first() == "music") {
            val isCallMusicPath = norm.startsWith("music/recordings/call") ||
                norm.startsWith("music/bcr") ||
                norm.startsWith("music/call")
            if (!isCallMusicPath) return true
        }

        // Download root stores arbitrary audio downloads unless a dedicated call-recording subfolder exists.
        if (segments.first() == "download" || segments.first() == "downloads") {
            val hasExplicitCallSubdir = segments.drop(1).any { isExplicitCallSegment(it) }
            if (!hasExplicitCallSubdir) return true
        }

        return false
    }

    /**
     * Collapses nested call-recording subdirectories (e.g., date/SIM/contact folders like
     * `Record/Call/2026-11/SIM1`) into their canonical call-recording root (`Record/Call`),
     * without collapsing call folders into generic parents like `Recordings` or `Music`.
     */
    fun resolveCallRecordingRoot(
        relativePath: String,
        knownCallPaths: List<String> = SUGGESTED_OEM_PATHS + THIRD_PARTY_CALL_PATHS
    ): String {
        val clean = relativePath.replace('\\', '/').trim().trim('/')
        if (clean.isEmpty()) return ""

        val segments = clean.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ""
        val lowerSegments = segments.map { it.lowercase(Locale.ROOT) }
        val normalized = lowerSegments.joinToString("/")

        // 1. Longest known call-recording prefix wins (e.g., Music/Recordings/Call Recordings before Call)
        val sortedKnown = knownCallPaths
            .map { normalizePath(it) }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedByDescending { it.count { ch -> ch == '/' } * 100 + it.length }

        for (knownNorm in sortedKnown) {
            if (normalized == knownNorm || normalized.startsWith("$knownNorm/")) {
                val knownDepth = knownNorm.count { it == '/' } + 1
                if (knownDepth <= segments.size) {
                    return segments.take(knownDepth).joinToString("/")
                }
            }
        }

        // 2. Roll up children beneath an explicit call-recording segment (e.g. Custom/CallRecordings/2026-11 -> Custom/CallRecordings)
        val explicitIdx = lowerSegments.indexOfFirst { isExplicitCallSegment(it) }
        if (explicitIdx >= 0 && explicitIdx < segments.lastIndex) {
            return segments.take(explicitIdx + 1).joinToString("/")
        }

        return segments.joinToString("/")
    }

    fun isExplicitCallSegment(segment: String): Boolean {
        val lower = segment.trim().lowercase(Locale.ROOT)
        if (lower in EXPLICIT_CALL_PATH_SEGMENTS) return true
        return lower.contains("call_rec") ||
            lower.contains("callrec") ||
            lower.contains("callrecord") ||
            lower.contains("phonerecord") ||
            lower.contains("call recording")
    }

    /**
     * Scores a filename (in-memory only, never logged or displayed) for call-recording likelihood.
     */
    fun scoreCallRecordingFilename(filename: String?): Int {
        if (!isFilenameAudio(filename)) return 0
        val baseName = filename!!.substringBeforeLast('.').trim()
        if (baseName.isEmpty()) return 0
        val lower = baseName.lowercase(Locale.ROOT)

        var score = 0
        if (STRONG_CALL_FILENAME_TOKENS.any { lower.contains(it) }) {
            score += 45
        } else if (MEDIUM_CALL_FILENAME_REGEX.containsMatchIn(lower)) {
            score += 25
        }

        val hasTimestamp = TIMESTAMP_FILENAME_REGEX.containsMatchIn(baseName)
        if (hasTimestamp) {
            score += 20
        }

        val strippedTimestamp = if (hasTimestamp) {
            TIMESTAMP_FILENAME_REGEX.replace(baseName, " ")
        } else {
            baseName
        }
        if (PHONE_LIKE_REGEX.containsMatchIn(strippedTimestamp)) {
            score += 25
        }

        return score
    }

    fun isCallLikeFilename(filename: String?): Boolean = scoreCallRecordingFilename(filename) >= 35

    /**
     * Evaluates whether a real folder containing audio files is a valid call-recording location
     * and computes a single deterministic confidence rank without double-counting path overlaps.
     */
    fun evaluateCallFolder(
        folderPath: String,
        fileCount: Int,
        callLikeFilenameCount: Int,
        strongCallFilenameCount: Int,
        isRecordingFlagCount: Int,
        isMusicFlagCount: Int,
        oemCandidates: List<String>
    ): FolderEvaluation? {
        if (fileCount <= 0) return null
        if (isExcludedNonCallPath(folderPath)) return null

        val norm = normalizePath(folderPath)
        val segments = norm.split('/').filter { it.isNotEmpty() }
        val normalizedOem = oemCandidates.map { normalizePath(it) }.filter { it.isNotEmpty() }.toSet()
        val normalizedKnown = (SUGGESTED_OEM_PATHS + THIRD_PARTY_CALL_PATHS)
            .map { normalizePath(it) }
            .filter { it.isNotEmpty() }
            .toSet()

        val isOemExact = norm in normalizedOem
        val isKnownExact = norm in normalizedKnown
        val hasExplicitCallSeg = segments.any { isExplicitCallSegment(it) }
        val hasRecorderKeyword = GENERIC_RECORDER_KEYWORDS.any { norm.contains(it) }

        val callLikeRatio = callLikeFilenameCount.toDouble() / fileCount.toDouble()
        val isRecordingRatio = isRecordingFlagCount.toDouble() / fileCount.toDouble()
        val musicRatio = isMusicFlagCount.toDouble() / fileCount.toDouble()

        val isExplicitCallPath = isOemExact || isKnownExact || hasExplicitCallSeg

        // Qualification gate: reject unrelated folders (e.g. voice memos or mis-tagged music)
        val qualifies = when {
            isOemExact -> true
            isExplicitCallPath -> {
                // Non-OEM call-named paths should not be overwhelmed by pure music files with zero call evidence
                !(musicRatio >= 0.8 && callLikeFilenameCount == 0 && isRecordingFlagCount == 0)
            }
            hasRecorderKeyword -> {
                callLikeFilenameCount >= 1 || isRecordingFlagCount >= 1
            }
            else -> {
                // Unknown/custom folder requires strong call-recording filename evidence
                (strongCallFilenameCount >= 1 && callLikeRatio >= 0.5) ||
                    (callLikeFilenameCount >= 2 && callLikeRatio >= 0.6)
            }
        }

        if (!qualifies) return null

        val tier = when {
            isOemExact && hasExplicitCallSeg -> CallPathTier.CURRENT_OEM_EXPLICIT_CALL_PATH
            isExplicitCallPath -> CallPathTier.CROSS_OEM_OR_EXPLICIT_CALL_PATH
            isOemExact -> CallPathTier.OEM_SECONDARY_PATH
            hasRecorderKeyword -> CallPathTier.RECORDER_PATH_WITH_CALL_FILES
            else -> CallPathTier.CUSTOM_PATH_WITH_CALL_FILES
        }

        var score = tier.priority * 100
        if (isOemExact) score += 20
        score += (callLikeRatio * 60).toInt()
        score += (isRecordingRatio * 25).toInt()
        if (!isOemExact && musicRatio > 0.5 && callLikeFilenameCount == 0) {
            score -= 30
        }

        return FolderEvaluation(
            tier = tier,
            isOemMatch = isOemExact,
            isExplicitCallPath = isExplicitCallPath,
            score = score
        )
    }

    /**
     * Pure heuristic likelihood score for a directory path.
     * Never inflates empty directories above populated call-recording folders and never
     * double-counts overlapping suggestion prefixes.
     */
    fun scoreFolderLikelihood(
        folderPath: String,
        hasAudioFiles: Boolean,
        customSuggestions: List<String> = SUGGESTED_OEM_PATHS
    ): Int {
        if (!hasAudioFiles) return 0
        if (isExcludedNonCallPath(folderPath)) return 20

        val normalized = normalizePath(folderPath)
        if (normalized.isEmpty()) return 0

        var score = 20
        val segments = normalized.split('/').filter { it.isNotEmpty() }

        if (segments.any { isExplicitCallSegment(it) }) {
            score += 50
        } else if (GENERIC_RECORDER_KEYWORDS.any { normalized.contains(it) }) {
            score += 20
        }

        val allSuggestions = (customSuggestions + SUGGESTED_OEM_PATHS + THIRD_PARTY_CALL_PATHS)
            .map { normalizePath(it) }
            .filter { it.isNotEmpty() }
            .distinct()

        val bestSuggestionBonus = when {
            allSuggestions.any { normalized == it } -> 70
            allSuggestions.any { normalized.startsWith("$it/") } -> 50
            else -> 0
        }
        score += bestSuggestionBonus

        return score
    }
}
