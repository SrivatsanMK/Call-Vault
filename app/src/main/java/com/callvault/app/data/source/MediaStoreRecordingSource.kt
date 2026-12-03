package com.callvault.app.data.source

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.domain.profile.DeviceProfile
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.CandidateFolder
import com.callvault.app.domain.source.DiscoveredRecording
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.domain.source.FolderMatcher
import com.callvault.app.domain.source.RecordingSource
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class MediaStoreRecordingSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val deviceProfileManager: DeviceProfileManager
) : RecordingSource {

    var targetFolderRelativePath: String? = null

    override fun isAccessible(): AccessState = isAccessible(FolderConfig(targetRelativePath = targetFolderRelativePath))

    override fun isAccessible(config: FolderConfig): AccessState {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

        val granted = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        return if (granted) AccessState.OK else AccessState.NO_PERMISSION
    }

    override suspend fun scan(): List<DiscoveredRecording> = scan(FolderConfig(targetRelativePath = targetFolderRelativePath), 0L)

    override suspend fun scan(sinceTimestamp: Long): List<DiscoveredRecording> = scan(FolderConfig(targetRelativePath = targetFolderRelativePath), sinceTimestamp)

    override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = withContext(Dispatchers.IO) {
        if (isAccessible(config) != AccessState.OK) {
            RedactingLogger.w("MediaStoreSource", "Cannot scan: MediaStore permission not granted")
            return@withContext emptyList()
        }

        val resultsByMediaId = mutableMapOf<Long, DiscoveredRecording>()

        // 1. Primary scan: MediaStore.Audio with delta timestamp support
        scanAudioStore(config, limit = null, sinceTimestamp = sinceTimestamp, outMap = resultsByMediaId)

        // 2. Secondary scan: MediaStore.Files for OEM recorders that don't tag audio/* MIME types
        scanFilesStoreForAudio(config, limit = null, sinceTimestamp = sinceTimestamp, outMap = resultsByMediaId)

        resultsByMediaId.values.sortedByDescending { it.detectedTimestamp }
    }

    override suspend fun testAccess(limit: Int): List<DiscoveredRecording> = testAccess(FolderConfig(targetRelativePath = targetFolderRelativePath), limit)

    override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = withContext(Dispatchers.IO) {
        if (isAccessible(config) != AccessState.OK) return@withContext emptyList()
        val resultsByMediaId = mutableMapOf<Long, DiscoveredRecording>()
        scanAudioStore(config, limit = limit, sinceTimestamp = 0L, outMap = resultsByMediaId)
        if (resultsByMediaId.size < limit) {
            scanFilesStoreForAudio(config, limit = limit, sinceTimestamp = 0L, outMap = resultsByMediaId)
        }
        resultsByMediaId.values.sortedByDescending { it.detectedTimestamp }.take(limit)
    }

    override suspend fun testAccessWithTotal(
        config: FolderConfig,
        sampleLimit: Int
    ): Pair<List<DiscoveredRecording>, Int> = withContext(Dispatchers.IO) {
        if (isAccessible(config) != AccessState.OK) return@withContext emptyList<DiscoveredRecording>() to 0
        val all = scan(config, sinceTimestamp = 0L)
        all.take(sampleLimit) to all.size
    }

    /**
     * Executes MediaStore query using Bundle with QUERY_ARG_* on Android 11+ (API 30+)
     * to comply with MediaProvider requirements (no "LIMIT n" appended to sortOrder).
     * On API 29, executes standard query without LIMIT in sortOrder and relies on the caller
     * cursor iteration stopping after limit rows.
     */
    internal data class SelectionQuery(
        val selection: String,
        val selectionArgs: Array<String>
    )

    internal fun buildPublishedSelection(
        idColumn: String,
        dateAddedColumn: String,
        dateModifiedColumn: String,
        relativePathColumn: String,
        pendingColumn: String,
        targetPath: String?,
        sinceSec: Long,
        lastSeenMaxMediaId: Long,
        pendingMediaIds: Set<Long>,
        fullSweep: Boolean
    ): SelectionQuery {
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()

        clauses.add("($pendingColumn = ? OR $pendingColumn IS NULL)")
        args.add("0")

        val normTarget = FolderMatcher.normalizePath(targetPath)
        if (normTarget.isNotEmpty()) {
            clauses.add("$relativePathColumn LIKE ?")
            args.add("%$normTarget%")
        }

        if (sinceSec > 0L) {
            val orClauses = mutableListOf<String>()
            if (!fullSweep && lastSeenMaxMediaId > 0L) {
                orClauses.add("$idColumn > ?")
                args.add(lastSeenMaxMediaId.toString())
            }
            orClauses.add("$dateAddedColumn >= ?")
            args.add(sinceSec.toString())
            orClauses.add("$dateModifiedColumn >= ?")
            args.add(sinceSec.toString())

            if (pendingMediaIds.isNotEmpty()) {
                val sortedPending = pendingMediaIds.sorted()
                val placeholders = sortedPending.joinToString(",") { "?" }
                orClauses.add("$idColumn IN ($placeholders)")
                sortedPending.forEach { args.add(it.toString()) }
            }
            clauses.add("(${orClauses.joinToString(" OR ")})")
        }

        return SelectionQuery(
            selection = clauses.joinToString(" AND "),
            selectionArgs = args.toTypedArray()
        )
    }

    override suspend fun scanPendingMediaIds(config: FolderConfig): List<Long> = withContext(Dispatchers.IO) {
        if (isAccessible(config) != AccessState.OK) return@withContext emptyList()
        val targetPath = config.targetRelativePath ?: targetFolderRelativePath
        val normTarget = FolderMatcher.normalizePath(targetPath)
        if (normTarget.isEmpty()) return@withContext emptyList()

        val foundIds = linkedSetOf<Long>()
        val audioCollection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        queryPendingIdsFromCollection(
            collection = audioCollection,
            idColumn = MediaStore.Audio.Media._ID,
            relPathColumn = MediaStore.Audio.Media.RELATIVE_PATH,
            pendingColumn = MediaStore.Audio.Media.IS_PENDING,
            targetPath = targetPath,
            normTarget = normTarget,
            outIds = foundIds
        )
        val filesCollection = MediaStore.Files.getContentUri("external")
        queryPendingIdsFromCollection(
            collection = filesCollection,
            idColumn = MediaStore.Files.FileColumns._ID,
            relPathColumn = MediaStore.Files.FileColumns.RELATIVE_PATH,
            pendingColumn = MediaStore.Files.FileColumns.IS_PENDING,
            targetPath = targetPath,
            normTarget = normTarget,
            outIds = foundIds
        )
        foundIds.toList()
    }

    private fun queryPendingIdsFromCollection(
        collection: Uri?,
        idColumn: String,
        relPathColumn: String,
        pendingColumn: String,
        targetPath: String?,
        normTarget: String,
        outIds: MutableSet<Long>
    ) {
        val targetUri = collection ?: return
        val projection = arrayOf(idColumn, relPathColumn, pendingColumn)
        val selection = "$pendingColumn = ? AND $relPathColumn LIKE ?"
        val args = arrayOf("1", "%$normTarget%")
        try {
            queryMediaStorePending(
                collection = targetUri,
                projection = projection,
                selection = selection,
                selectionArgs = args,
                sortOrder = "$idColumn DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(idColumn)
                val pathCol = cursor.getColumnIndex(relPathColumn)
                val pendCol = cursor.getColumnIndex(pendingColumn)
                while (cursor.moveToNext()) {
                    if (idCol < 0) continue
                    val id = cursor.getLong(idCol)
                    val relPath = if (pathCol >= 0) cursor.getString(pathCol) else null
                    val isPending = pendCol < 0 || cursor.getInt(pendCol) != 0
                    if (id > 0L && isPending && FolderMatcher.isPathMatching(relPath, targetPath)) {
                        outIds.add(id)
                    }
                }
            }
        } catch (e: Exception) {
            RedactingLogger.w("MediaStoreSource", "Error querying pending media IDs", e)
        }
    }

    @androidx.annotation.VisibleForTesting
    internal open fun queryMediaStorePending(
        collection: Uri?,
        projection: Array<String>,
        selection: String,
        selectionArgs: Array<String>,
        sortOrder: String
    ): Cursor? = queryMediaStoreInternal(
        collection = collection,
        projection = projection,
        selection = selection,
        selectionArgs = selectionArgs,
        sortOrder = sortOrder,
        limit = null,
        includePending = true
    )

    @androidx.annotation.VisibleForTesting
    internal open fun queryMediaStore(
        collection: Uri?,
        projection: Array<String>,
        selection: String,
        selectionArgs: Array<String>,
        sortOrder: String,
        limit: Int?
    ): Cursor? = queryMediaStoreInternal(
        collection = collection,
        projection = projection,
        selection = selection,
        selectionArgs = selectionArgs,
        sortOrder = sortOrder,
        limit = limit,
        includePending = false
    )

    private fun queryMediaStoreInternal(
        collection: Uri?,
        projection: Array<String>,
        selection: String,
        selectionArgs: Array<String>,
        sortOrder: String,
        limit: Int?,
        includePending: Boolean
    ): Cursor? {
        val targetUri = collection ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val queryArgs = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
                if (limit != null) {
                    putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                }
                if (includePending) {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }
            }
            context.contentResolver.query(targetUri, projection, queryArgs, null)
        } else {
            @Suppress("DEPRECATION")
            val effectiveUri = if (includePending) {
                MediaStore.setIncludePending(targetUri)
            } else {
                targetUri
            }
            context.contentResolver.query(effectiveUri, projection, selection, selectionArgs, sortOrder)
        }
    }

    /**
     * Bug-4 fix: sourceKey is now "ms_<_ID>" — stable per physical file.
     * size and dateModified are intentionally excluded so the key survives
     * atomic recorder file renames / metadata updates.
     * outMap is keyed by _ID (Long) so Audio and Files scans naturally de-duplicate.
     */
    private fun scanAudioStore(
        config: FolderConfig,
        limit: Int?,
        sinceTimestamp: Long,
        outMap: MutableMap<Long, DiscoveredRecording>
    ) {
        val targetPath = config.targetRelativePath ?: targetFolderRelativePath
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.IS_PENDING
        )

        val sinceSec = if (sinceTimestamp > 0L) sinceTimestamp / 1000L else 0L
        val built = buildPublishedSelection(
            idColumn = MediaStore.Audio.Media._ID,
            dateAddedColumn = MediaStore.Audio.Media.DATE_ADDED,
            dateModifiedColumn = MediaStore.Audio.Media.DATE_MODIFIED,
            relativePathColumn = MediaStore.Audio.Media.RELATIVE_PATH,
            pendingColumn = MediaStore.Audio.Media.IS_PENDING,
            targetPath = targetPath,
            sinceSec = sinceSec,
            lastSeenMaxMediaId = config.lastSeenMaxMediaId,
            pendingMediaIds = config.pendingMediaIds,
            fullSweep = config.fullSweep
        )
        val sortOrder = "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"

        try {
            // Do not pass SQL QUERY_ARG_LIMIT here because RELATIVE_PATH LIKE '%target%' can match
            // unrelated directories before Kotlin-side FolderMatcher.isPathMatching runs; enforce limit
            // post-filter inside the cursor loop below instead.
            queryMediaStore(collection, projection, built.selection, built.selectionArgs, sortOrder, limit = null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                val dateAddedCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.RELATIVE_PATH)
                val pendingCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_PENDING)

                while (cursor.moveToNext()) {
                    if (limit != null && outMap.size >= limit) break

                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "recording_$id"
                    val size = cursor.getLong(sizeCol)
                    val dateSec = cursor.getLong(dateCol)
                    val dateAddedSec = if (dateAddedCol >= 0) cursor.getLong(dateAddedCol) else 0L
                    val effectiveDateSec = if (dateSec > 0L) dateSec else dateAddedSec
                    val relPath = cursor.getString(pathCol) ?: ""
                    val isPending = pendingCol >= 0 && cursor.getInt(pendingCol) != 0

                    // Path matching against target folder
                    if (FolderMatcher.isPathMatching(relPath, targetPath)) {
                        val contentUri = if (collection != null) {
                            try {
                                (ContentUris.withAppendedId(collection, id) as Uri?)?.toString() ?: "content://media/external/audio/media/$id"
                            } catch (_: Exception) {
                                "content://media/external/audio/media/$id"
                            }
                        } else {
                            "content://media/external/audio/media/$id"
                        }
                        val ext = name.substringAfterLast('.', "m4a")
                        val sourceKey = "ms_$id"

                        outMap[id] = DiscoveredRecording(
                            sourceKey = sourceKey,
                            originalFilename = name,
                            contentUri = contentUri,
                            fileSize = size,
                            fileFormat = ext,
                            detectedTimestamp = effectiveDateSec * 1000L,
                            sourceType = SourceType.MEDIASTORE,
                            isPending = isPending
                        )
                    }
                }
            }
        } catch (e: Exception) {
            RedactingLogger.e("MediaStoreSource", "Error querying MediaStore.Audio", e)
        }
    }

    /**
     * Bug-4 fix: sourceKey is now "ms_<_ID>" (same prefix as Audio scan).
     * outMap is keyed by _ID so if Audio already found this file it won't be overwritten.
     */
    private fun scanFilesStoreForAudio(
        config: FolderConfig,
        limit: Int?,
        sinceTimestamp: Long,
        outMap: MutableMap<Long, DiscoveredRecording>
    ) {
        val targetPath = config.targetRelativePath ?: targetFolderRelativePath
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
            MediaStore.Files.FileColumns.IS_PENDING
        )

        val extConditions = FolderMatcher.SUPPORTED_EXTENSIONS.joinToString(" OR ") {
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        }
        val extArgs = FolderMatcher.SUPPORTED_EXTENSIONS.map { "%.${it}" }
        val sinceSec = if (sinceTimestamp > 0L) sinceTimestamp / 1000L else 0L
        val baseBuilt = buildPublishedSelection(
            idColumn = MediaStore.Files.FileColumns._ID,
            dateAddedColumn = MediaStore.Files.FileColumns.DATE_ADDED,
            dateModifiedColumn = MediaStore.Files.FileColumns.DATE_MODIFIED,
            relativePathColumn = MediaStore.Files.FileColumns.RELATIVE_PATH,
            pendingColumn = MediaStore.Files.FileColumns.IS_PENDING,
            targetPath = targetPath,
            sinceSec = sinceSec,
            lastSeenMaxMediaId = config.lastSeenMaxMediaId,
            pendingMediaIds = config.pendingMediaIds,
            fullSweep = config.fullSweep
        )
        val selection = "${baseBuilt.selection} AND ($extConditions)"
        val selectionArgs = arrayOf(*baseBuilt.selectionArgs, *extArgs.toTypedArray())
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"

        try {
            // Enforce limit after FolderMatcher.isPathMatching and Audio-store dedupe, never at SQL level.
            queryMediaStore(collection, projection, selection, selectionArgs, sortOrder, limit = null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val dateAddedCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED)
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
                val pendingCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.IS_PENDING)

                while (cursor.moveToNext()) {
                    if (limit != null && outMap.size >= limit) break

                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "recording_$id"
                    val size = cursor.getLong(sizeCol)
                    val dateSec = cursor.getLong(dateCol)
                    val dateAddedSec = if (dateAddedCol >= 0) cursor.getLong(dateAddedCol) else 0L
                    val effectiveDateSec = if (dateSec > 0L) dateSec else dateAddedSec
                    val relPath = cursor.getString(pathCol) ?: ""
                    val isPending = pendingCol >= 0 && cursor.getInt(pendingCol) != 0

                    if (FolderMatcher.isPathMatching(relPath, targetPath)) {
                        if (outMap.containsKey(id)) continue

                        val contentUri = if (collection != null) {
                            try {
                                (ContentUris.withAppendedId(collection, id) as Uri?)?.toString() ?: "content://media/external/file/$id"
                            } catch (_: Exception) {
                                "content://media/external/file/$id"
                            }
                        } else {
                            "content://media/external/file/$id"
                        }
                        val ext = name.substringAfterLast('.', "m4a")
                        val sourceKey = "ms_$id"

                        outMap[id] = DiscoveredRecording(
                            sourceKey = sourceKey,
                            originalFilename = name,
                            contentUri = contentUri,
                            fileSize = size,
                            fileFormat = ext,
                            detectedTimestamp = effectiveDateSec * 1000L,
                            sourceType = SourceType.MEDIASTORE,
                            isPending = isPending
                        )
                    }
                }
            }
        } catch (e: Exception) {
            RedactingLogger.e("MediaStoreSource", "Error querying MediaStore.Files", e)
        }
    }

    @VisibleForTesting
    internal var profileProvider: () -> DeviceProfile = {
        deviceProfileManager.getProfileForCurrentDevice()
    }

    @VisibleForTesting
    internal var existingDirectoryProvider: (String) -> File? = { relPath ->
        try {
            val root = Environment.getExternalStorageDirectory()
            val dir = File(root, relPath)
            if (dir.exists() && dir.isDirectory) dir else null
        } catch (_: Exception) {
            null
        }
    }

    @VisibleForTesting
    internal var mediaScannerInvoker: suspend (List<File>) -> Unit = { dirs ->
        val pathsToScan = dirs.flatMap { dir ->
            val childFiles = runCatching {
                dir.listFiles()?.filter { it.isFile && FolderMatcher.isFilenameAudio(it.name) }?.map { it.absolutePath }
            }.getOrNull().orEmpty()
            if (childFiles.isNotEmpty()) childFiles else listOf(dir.absolutePath)
        }.distinct()
        if (pathsToScan.isNotEmpty()) {
            withTimeoutOrNull(1_500L) {
                val pending = CompletableDeferred<Unit>()
                val remaining = AtomicInteger(pathsToScan.size)
                MediaScannerConnection.scanFile(
                    context,
                    pathsToScan.toTypedArray(),
                    null
                ) { _, _ ->
                    if (remaining.decrementAndGet() <= 0 && !pending.isCompleted) {
                        pending.complete(Unit)
                    }
                }
                pending.await()
            }
        }
    }

    private data class CandidateAudioRecord(
        val id: Long,
        val rawRelativePath: String,
        val displayName: String,
        val timestampMillis: Long,
        val isRecording: Boolean,
        val isMusic: Boolean
    )

    private data class FolderAccumulator(
        var displayRelativePath: String,
        var fileCount: Int = 0,
        var latestTimestampMillis: Long = 0L,
        var callLikeFilenameCount: Int = 0,
        var strongCallFilenameCount: Int = 0,
        var isRecordingFlagCount: Int = 0,
        var isMusicFlagCount: Int = 0
    )

    /**
     * Auto-detects the single verified call-recording folder on this device by querying
     * real audio records in both MediaStore.Audio and MediaStore.Files.
     *
     * Never returns non-existent/empty hardcoded suggestions or unrelated audio folders
     * (such as Music, Downloads, or messaging voice notes). Returns at most 1 folder.
     */
    open suspend fun findCandidateFolders(): List<CandidateFolder> = withContext(Dispatchers.IO) {
        if (isAccessible() != AccessState.OK) return@withContext emptyList()

        val oemProfile = profileProvider()
        var bestCandidate = detectBestCandidateFromMediaStore(oemProfile)

        // Rescue pass for OEMs with delayed MediaStore indexing: nudge MediaScanner only on
        // existing OEM call-recording directories, and still require real files to be returned.
        if (bestCandidate == null) {
            val existingOemDirs = oemProfile.suggestedFolderCandidates
                .mapNotNull { existingDirectoryProvider(it) }
                .distinctBy { it.absolutePath }
            if (existingOemDirs.isNotEmpty()) {
                runCatching { mediaScannerInvoker(existingOemDirs) }
                bestCandidate = detectBestCandidateFromMediaStore(oemProfile)
            }
        }

        listOfNotNull(bestCandidate)
    }

    private fun detectBestCandidateFromMediaStore(oemProfile: DeviceProfile): CandidateFolder? {
        val recordsById = LinkedHashMap<Long, CandidateAudioRecord>()
        collectCandidateRecordsFromAudioStore(recordsById)
        collectCandidateRecordsFromFilesStore(recordsById)

        if (recordsById.isEmpty()) return null

        val allKnownSuggestions = (
            oemProfile.suggestedFolderCandidates +
                FolderMatcher.SUGGESTED_OEM_PATHS +
                FolderMatcher.THIRD_PARTY_CALL_PATHS
            ).distinct()
        val canonicalCaseByNorm = allKnownSuggestions.associateBy { FolderMatcher.normalizePath(it) }

        val foldersByNormRoot = LinkedHashMap<String, FolderAccumulator>()
        for (record in recordsById.values) {
            val cleanRaw = record.rawRelativePath
                .replace('\\', '/')
                .trim()
                .removePrefix("/")
                .removeSuffix("/")
            if (cleanRaw.isEmpty()) continue

            val rootPath = FolderMatcher.resolveCallRecordingRoot(cleanRaw, allKnownSuggestions)
            val normRoot = FolderMatcher.normalizePath(rootPath)
            if (normRoot.isEmpty() || FolderMatcher.isExcludedNonCallPath(normRoot)) continue

            val preferredDisplayPath = canonicalCaseByNorm[normRoot] ?: rootPath
            val acc = foldersByNormRoot.getOrPut(normRoot) {
                FolderAccumulator(displayRelativePath = preferredDisplayPath)
            }

            acc.fileCount += 1
            if (record.timestampMillis > acc.latestTimestampMillis) {
                acc.latestTimestampMillis = record.timestampMillis
            }
            val fnScore = FolderMatcher.scoreCallRecordingFilename(record.displayName)
            if (fnScore >= 35) {
                acc.callLikeFilenameCount += 1
            }
            if (fnScore >= 45) {
                acc.strongCallFilenameCount += 1
            }
            if (record.isRecording) {
                acc.isRecordingFlagCount += 1
            }
            if (record.isMusic) {
                acc.isMusicFlagCount += 1
            }
        }

        val evaluated = foldersByNormRoot.entries.mapNotNull { (normRoot, acc) ->
            val eval = FolderMatcher.evaluateCallFolder(
                folderPath = normRoot,
                fileCount = acc.fileCount,
                callLikeFilenameCount = acc.callLikeFilenameCount,
                strongCallFilenameCount = acc.strongCallFilenameCount,
                isRecordingFlagCount = acc.isRecordingFlagCount,
                isMusicFlagCount = acc.isMusicFlagCount,
                oemCandidates = oemProfile.suggestedFolderCandidates
            ) ?: return@mapNotNull null

            val leafName = acc.displayRelativePath.substringAfterLast('/', acc.displayRelativePath)
            val candidate = CandidateFolder(
                displayName = if (leafName.isBlank()) "Call Recordings" else leafName,
                relativePath = acc.displayRelativePath,
                fileCount = acc.fileCount,
                latestFileTimestamp = acc.latestTimestampMillis,
                isRecommended = true
            )
            Pair(candidate, eval)
        }

        return evaluated
            .sortedWith(
                compareByDescending<Pair<CandidateFolder, FolderMatcher.FolderEvaluation>> { it.second.tier.priority }
                    .thenByDescending { it.second.score }
                    .thenByDescending { it.first.latestFileTimestamp }
                    .thenByDescending { it.first.fileCount }
            )
            .firstOrNull()
            ?.first
    }

    @Suppress("DEPRECATION")
    private fun collectCandidateRecordsFromAudioStore(
        outRecords: MutableMap<Long, CandidateAudioRecord>
    ) {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val baseProjection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.IS_PENDING,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_ALARM,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_PODCAST,
            MediaStore.Audio.Media.IS_AUDIOBOOK,
            MediaStore.Audio.Media.DATA
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            baseProjection.add(MediaStore.Audio.Media.IS_RECORDING)
        }

        val selection = "(${MediaStore.Audio.Media.IS_PENDING} = 0 OR ${MediaStore.Audio.Media.IS_PENDING} IS NULL)"
        val sortOrder = "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"

        val cursor = try {
            queryMediaStore(collection, baseProjection.toTypedArray(), selection, emptyArray(), sortOrder, null)
        } catch (e: IllegalArgumentException) {
            RedactingLogger.w("MediaStoreSource", "Retrying audio auto-detect query with minimal projection", e)
            val minimalProjection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.RELATIVE_PATH,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.IS_PENDING
            )
            runCatching {
                queryMediaStore(collection, minimalProjection, selection, emptyArray(), sortOrder, null)
            }.getOrNull()
        } catch (e: Exception) {
            RedactingLogger.e("MediaStoreSource", "Error querying MediaStore.Audio for auto-detect", e)
            null
        } ?: return

        cursor.use { c ->
            val idCol = c.getColumnIndex(MediaStore.Audio.Media._ID)
            val nameCol = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            val pathCol = c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            val dataCol = c.getColumnIndex(MediaStore.Audio.Media.DATA)
            val dateModCol = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
            val dateAddCol = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            val sizeCol = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val mimeCol = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
            val pendingCol = c.getColumnIndex(MediaStore.Audio.Media.IS_PENDING)
            val musicCol = c.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)
            val ringtoneCol = c.getColumnIndex(MediaStore.Audio.Media.IS_RINGTONE)
            val alarmCol = c.getColumnIndex(MediaStore.Audio.Media.IS_ALARM)
            val notifCol = c.getColumnIndex(MediaStore.Audio.Media.IS_NOTIFICATION)
            val podcastCol = c.getColumnIndex(MediaStore.Audio.Media.IS_PODCAST)
            val audiobookCol = c.getColumnIndex(MediaStore.Audio.Media.IS_AUDIOBOOK)
            val recordingCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                c.getColumnIndex(MediaStore.Audio.Media.IS_RECORDING)
            } else {
                -1
            }

            while (c.moveToNext()) {
                val id = if (idCol >= 0) c.getLong(idCol) else -1L
                if (id <= 0L) continue

                if (pendingCol >= 0 && !c.isNull(pendingCol) && c.getInt(pendingCol) != 0) continue

                val isExcludedFlag =
                    (ringtoneCol >= 0 && c.getInt(ringtoneCol) != 0) ||
                        (alarmCol >= 0 && c.getInt(alarmCol) != 0) ||
                        (notifCol >= 0 && c.getInt(notifCol) != 0) ||
                        (podcastCol >= 0 && c.getInt(podcastCol) != 0) ||
                        (audiobookCol >= 0 && c.getInt(audiobookCol) != 0)
                if (isExcludedFlag) continue

                val displayName = if (nameCol >= 0) c.getString(nameCol) ?: "" else ""
                val mimeType = if (mimeCol >= 0) c.getString(mimeCol) ?: "" else ""
                if (displayName.isNotEmpty() && FolderMatcher.isTemporaryFile(displayName)) continue
                if (displayName.isNotEmpty() &&
                    !FolderMatcher.isFilenameAudio(displayName) &&
                    !mimeType.startsWith("audio/")
                ) {
                    continue
                }

                if (sizeCol >= 0 && !c.isNull(sizeCol) && c.getLong(sizeCol) <= 0L) continue

                val relPath = resolveRelativePath(c, pathCol, dataCol) ?: continue
                val dateModSec = if (dateModCol >= 0) c.getLong(dateModCol) else 0L
                val dateAddSec = if (dateAddCol >= 0) c.getLong(dateAddCol) else 0L
                val timestampMs = (if (dateModSec > 0L) dateModSec else dateAddSec) * 1000L

                val isRecording = recordingCol >= 0 && c.getInt(recordingCol) != 0
                val isMusic = musicCol >= 0 && c.getInt(musicCol) != 0

                outRecords[id] = CandidateAudioRecord(
                    id = id,
                    rawRelativePath = relPath,
                    displayName = displayName,
                    timestampMillis = timestampMs,
                    isRecording = isRecording,
                    isMusic = isMusic
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun collectCandidateRecordsFromFilesStore(
        outRecords: MutableMap<Long, CandidateAudioRecord>
    ) {
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.IS_PENDING,
            MediaStore.Files.FileColumns.DATA
        )
        val extConditions = FolderMatcher.SUPPORTED_EXTENSIONS.joinToString(" OR ") {
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        }
        val selection = "(${MediaStore.Files.FileColumns.IS_PENDING} = 0 OR ${MediaStore.Files.FileColumns.IS_PENDING} IS NULL) " +
            "AND (${MediaStore.Files.FileColumns.MIME_TYPE} LIKE ? OR $extConditions)"
        val selectionArgs = arrayOf("audio/%", *FolderMatcher.SUPPORTED_EXTENSIONS.map { "%.$it" }.toTypedArray())
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"

        val cursor = try {
            queryMediaStore(collection, projection, selection, selectionArgs, sortOrder, null)
        } catch (e: Exception) {
            RedactingLogger.w("MediaStoreSource", "Error querying MediaStore.Files for auto-detect", e)
            null
        } ?: return

        cursor.use { c ->
            val idCol = c.getColumnIndex(MediaStore.Files.FileColumns._ID)
            val nameCol = c.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val pathCol = c.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH)
            val dataCol = c.getColumnIndex(MediaStore.Files.FileColumns.DATA)
            val dateModCol = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
            val dateAddCol = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED)
            val sizeCol = c.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
            val mimeCol = c.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
            val pendingCol = c.getColumnIndex(MediaStore.Files.FileColumns.IS_PENDING)

            while (c.moveToNext()) {
                val id = if (idCol >= 0) c.getLong(idCol) else -1L
                if (id <= 0L || outRecords.containsKey(id)) continue

                if (pendingCol >= 0 && !c.isNull(pendingCol) && c.getInt(pendingCol) != 0) continue

                val displayName = if (nameCol >= 0) c.getString(nameCol) ?: "" else ""
                val mimeType = if (mimeCol >= 0) c.getString(mimeCol) ?: "" else ""
                if (FolderMatcher.isTemporaryFile(displayName)) continue
                if (!FolderMatcher.isFilenameAudio(displayName) && !mimeType.startsWith("audio/")) continue

                if (sizeCol >= 0 && !c.isNull(sizeCol) && c.getLong(sizeCol) <= 0L) continue

                val relPath = resolveRelativePath(c, pathCol, dataCol) ?: continue
                val dateModSec = if (dateModCol >= 0) c.getLong(dateModCol) else 0L
                val dateAddSec = if (dateAddCol >= 0) c.getLong(dateAddCol) else 0L
                val timestampMs = (if (dateModSec > 0L) dateModSec else dateAddSec) * 1000L

                outRecords[id] = CandidateAudioRecord(
                    id = id,
                    rawRelativePath = relPath,
                    displayName = displayName,
                    timestampMillis = timestampMs,
                    isRecording = false,
                    isMusic = false
                )
            }
        }
    }

    private fun resolveRelativePath(cursor: Cursor, relPathCol: Int, dataCol: Int): String? {
        val rawRel = if (relPathCol >= 0 && !cursor.isNull(relPathCol)) {
            cursor.getString(relPathCol)?.trim()
        } else {
            null
        }
        if (!rawRel.isNullOrBlank()) {
            return rawRel
        }
        val rawData = if (dataCol >= 0 && !cursor.isNull(dataCol)) {
            cursor.getString(dataCol)
        } else {
            null
        }
        return FolderMatcher.extractRelativeDirectoryFromDataPath(rawData)
    }
}
