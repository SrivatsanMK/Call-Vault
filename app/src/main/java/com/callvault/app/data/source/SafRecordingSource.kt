package com.callvault.app.data.source

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import androidx.annotation.VisibleForTesting
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.CandidateFolder
import com.callvault.app.domain.source.DiscoveredRecording
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.domain.source.FolderMatcher
import com.callvault.app.domain.source.RecordingSource
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class SafRecordingSource @Inject constructor(
    @ApplicationContext private val context: Context
) : RecordingSource {

    var treeUri: Uri? = null

    /**
     * Verifies that the persisted URI permission is currently active in Android OS
     * and that the target folder can be opened without throwing SecurityException.
     */
    override fun isAccessible(): AccessState = isAccessible(FolderConfig(treeUri = treeUri))

    override fun isAccessible(config: FolderConfig): AccessState {
        val currentUri = config.treeUri ?: treeUri ?: return AccessState.NO_PERMISSION

        // 1. Check persisted permissions table
        val persisted = context.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == currentUri && perm.isReadPermission
        }

        if (!persisted) {
            RedactingLogger.w("SafSource", "Persisted URI permission not found in ContentResolver table")
            return AccessState.PERMISSION_REVOKED
        }

        // 2. Query folder root directly to verify directory existence and validity
        return try {
            val docId = DocumentsContract.getTreeDocumentId(currentUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(currentUri, docId)
            val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID)

            context.contentResolver.query(childrenUri, projection, null, null, null)?.use {
                AccessState.OK
            } ?: AccessState.FOLDER_MISSING
        } catch (e: SecurityException) {
            RedactingLogger.e("SafSource", "SecurityException verifying SAF tree access", e)
            AccessState.PERMISSION_REVOKED
        } catch (e: IllegalArgumentException) {
            RedactingLogger.e("SafSource", "IllegalArgumentException: folder missing or invalid", e)
            AccessState.FOLDER_MISSING
        } catch (e: Exception) {
            RedactingLogger.e("SafSource", "Unexpected error querying SAF tree", e)
            AccessState.FOLDER_MISSING
        }
    }

    /**
     * Takes long-term persistable read permission for the selected tree URI.
     */
    fun takePersistablePermission(uri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            treeUri = uri
            RedactingLogger.i("SafSource", "Took persistable URI read permission for SAF tree")
        } catch (e: Exception) {
            RedactingLogger.e("SafSource", "Failed to take persistable URI permission", e)
        }
    }

    override suspend fun scan(): List<DiscoveredRecording> = scan(FolderConfig(treeUri = treeUri), 0L)

    override suspend fun scan(sinceTimestamp: Long): List<DiscoveredRecording> = scan(FolderConfig(treeUri = treeUri), sinceTimestamp)

    override suspend fun scan(config: FolderConfig, sinceTimestamp: Long): List<DiscoveredRecording> = withContext(Dispatchers.IO) {
        if (isAccessible(config) != AccessState.OK) return@withContext emptyList()
        val dirCutoff = if (config.fullSweep || sinceTimestamp <= 0L) 0L else maxOf(sinceTimestamp, config.lastScanTimestamp)
        queryDocuments(
            config = config,
            limit = null,
            sinceTimestamp = sinceTimestamp,
            directoryCutoffTimestamp = dirCutoff,
            knownSafDocumentIds = config.knownSafDocumentIds
        )
    }

    override suspend fun testAccess(limit: Int): List<DiscoveredRecording> = testAccess(FolderConfig(treeUri = treeUri), limit)

    override suspend fun testAccess(config: FolderConfig, limit: Int): List<DiscoveredRecording> = withContext(Dispatchers.IO) {
        if (isAccessible(config) != AccessState.OK) return@withContext emptyList()
        queryDocuments(
            config = config,
            limit = limit,
            sinceTimestamp = 0L,
            directoryCutoffTimestamp = 0L,
            knownSafDocumentIds = null
        )
    }

    override suspend fun testAccessWithTotal(
        config: FolderConfig,
        sampleLimit: Int
    ): Pair<List<DiscoveredRecording>, Int> = withContext(Dispatchers.IO) {
        if (isAccessible(config) != AccessState.OK) return@withContext emptyList<DiscoveredRecording>() to 0
        val all = queryDocuments(
            config = config,
            limit = null,
            sinceTimestamp = 0L,
            directoryCutoffTimestamp = 0L,
            knownSafDocumentIds = null
        ).sortedByDescending { it.detectedTimestamp }
        all.take(sampleLimit) to all.size
    }

    @VisibleForTesting
    internal open fun queryChildrenCursor(
        childrenUri: Uri,
        projection: Array<String>,
        sortOrder: String
    ): Cursor? {
        return context.contentResolver.query(childrenUri, projection, null, null, sortOrder)
    }

    /**
     * High-performance DocumentsContract query.
     * Recursively traverses subdirectories up to 3 levels deep (for OEM recorders
     * that sort into date or SIM subfolders), skips unchanged subdirectories when
     * the provider reports `COLUMN_LAST_MODIFIED` <= [directoryCutoffTimestamp],
     * skips temporary files, and enforces fast, low-memory cursor iteration.
     */
    private fun queryDocuments(
        config: FolderConfig,
        limit: Int?,
        sinceTimestamp: Long,
        directoryCutoffTimestamp: Long,
        knownSafDocumentIds: Set<String>?
    ): List<DiscoveredRecording> {
        val currentUri = config.treeUri ?: treeUri ?: return emptyList()
        val results = mutableListOf<DiscoveredRecording>()

        try {
            val docId = DocumentsContract.getTreeDocumentId(currentUri)
            traverseDirectory(
                treeUri = currentUri,
                parentDocId = docId,
                currentDepth = 0,
                maxDepth = 3,
                limit = limit,
                sinceTimestamp = sinceTimestamp,
                directoryCutoffTimestamp = directoryCutoffTimestamp,
                knownSafDocumentIds = knownSafDocumentIds,
                results = results
            )
        } catch (e: Exception) {
            RedactingLogger.e("SafSource", "Error querying children documents in SAF tree", e)
        }

        return results
    }

    private fun traverseDirectory(
        treeUri: Uri,
        parentDocId: String,
        currentDepth: Int,
        maxDepth: Int,
        limit: Int?,
        sinceTimestamp: Long,
        directoryCutoffTimestamp: Long,
        knownSafDocumentIds: Set<String>?,
        results: MutableList<DiscoveredRecording>
    ) {
        if (limit != null && results.size >= limit) return
        if (currentDepth > maxDepth) return

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val sortOrder = "${DocumentsContract.Document.COLUMN_LAST_MODIFIED} DESC"

        val subdirectories = mutableListOf<String>()

        try {
            queryChildrenCursor(childrenUri, projection, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                val dateCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)

                while (cursor.moveToNext()) {
                    if (limit != null && results.size >= limit) break

                    val childDocId = cursor.getString(idCol)
                    val displayName = cursor.getString(nameCol) ?: "recording_$childDocId"
                    val size = cursor.getLong(sizeCol)
                    val hasDateModified = dateCol >= 0 && !cursor.isNull(dateCol)
                    val dateModified = if (hasDateModified) cursor.getLong(dateCol) else 0L
                    val mimeType = cursor.getString(mimeCol) ?: ""

                    val isDir = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
                    if (isDir) {
                        if (currentDepth < maxDepth) {
                            val dirUnchanged = directoryCutoffTimestamp > 0L &&
                                hasDateModified &&
                                dateModified > 0L &&
                                dateModified <= directoryCutoffTimestamp
                            if (!dirUnchanged) {
                                subdirectories.add(childDocId)
                            }
                        }
                    } else {
                        val isAudio = mimeType.startsWith("audio/") || FolderMatcher.isFilenameAudio(displayName)
                        val isNotTemp = !FolderMatcher.isTemporaryFile(displayName)
                        val isUnseenDocId = knownSafDocumentIds != null && childDocId !in knownSafDocumentIds
                        val isModifiedAfter = sinceTimestamp <= 0L || dateModified >= sinceTimestamp || isUnseenDocId

                        if (isAudio && isNotTemp && size > 0L && isModifiedAfter) {
                            val fileDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                            val ext = displayName.substringAfterLast('.', "m4a")
                            // Bug-4 fix: stable sourceKey is "saf_<documentId>" only.
                            // size and dateModified are excluded so the key survives
                            // any post-write metadata updates the recorder may make.
                            val sourceKey = "saf_$childDocId"

                            results.add(
                                DiscoveredRecording(
                                    sourceKey = sourceKey,
                                    originalFilename = displayName,
                                    contentUri = fileDocUri.toString(),
                                    fileSize = size,
                                    fileFormat = ext,
                                    detectedTimestamp = dateModified,
                                    sourceType = SourceType.SAF
                                )
                            )
                        }
                    }
                }
            }

            // Traverse subdirectories recursively
            for (subDirDocId in subdirectories) {
                if (limit != null && results.size >= limit) break
                traverseDirectory(
                    treeUri = treeUri,
                    parentDocId = subDirDocId,
                    currentDepth = currentDepth + 1,
                    maxDepth = maxDepth,
                    limit = limit,
                    sinceTimestamp = sinceTimestamp,
                    directoryCutoffTimestamp = directoryCutoffTimestamp,
                    knownSafDocumentIds = knownSafDocumentIds,
                    results = results
                )
            }
        } catch (e: Exception) {
            RedactingLogger.e("SafSource", "Error querying children documents in SAF tree at depth $currentDepth", e)
        }
    }

    /**
     * Inspects already-persisted SAF tree permissions for a verified call-recording folder
     * (useful when recordings reside in a `.nomedia` folder previously granted via SAF).
     */
    open suspend fun findPersistedCallRecordingFolder(
        oemCandidates: List<String> = emptyList()
    ): CandidateFolder? = withContext(Dispatchers.IO) {
        val persisted = try {
            context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }
        } catch (_: Exception) {
            emptyList()
        }
        if (persisted.isEmpty()) return@withContext null

        val evaluated = persisted.mapNotNull { perm ->
            val config = FolderConfig(treeUri = perm.uri)
            if (isAccessible(config) != AccessState.OK) return@mapNotNull null

            val files = scan(config, 0L)
            if (files.isEmpty()) return@mapNotNull null

            val relPath = FolderMatcher.extractRelativePathFromSafUri(perm.uri.toString())
                ?: perm.uri.lastPathSegment?.substringAfterLast(':')
                ?: return@mapNotNull null

            val callLikeCount = files.count { FolderMatcher.isCallLikeFilename(it.originalFilename) }
            val strongCallCount = files.count {
                FolderMatcher.scoreCallRecordingFilename(it.originalFilename) >= 45
            }

            val eval = FolderMatcher.evaluateCallFolder(
                folderPath = relPath,
                fileCount = files.size,
                callLikeFilenameCount = callLikeCount,
                strongCallFilenameCount = strongCallCount,
                isRecordingFlagCount = 0,
                isMusicFlagCount = 0,
                oemCandidates = oemCandidates
            ) ?: return@mapNotNull null

            val leafName = relPath.substringAfterLast('/', relPath)
            val latestTs = files.maxOfOrNull { it.detectedTimestamp } ?: 0L
            CandidateFolder(
                displayName = if (leafName.isBlank()) "Call Recordings" else leafName,
                relativePath = relPath,
                fileCount = files.size,
                latestFileTimestamp = latestTs,
                isRecommended = true,
                safTreeUri = perm.uri.toString()
            ) to eval
        }

        evaluated
            .sortedWith(
                compareByDescending<Pair<CandidateFolder, FolderMatcher.FolderEvaluation>> { it.second.tier.priority }
                    .thenByDescending { it.second.score }
                    .thenByDescending { it.first.latestFileTimestamp }
                    .thenByDescending { it.first.fileCount }
            )
            .firstOrNull()
            ?.first
    }
}
