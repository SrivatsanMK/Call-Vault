package com.callvault.app.worker

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.callvault.app.domain.diagnostics.PipelineReasonCode
import com.callvault.app.domain.diagnostics.PipelineResult
import com.callvault.app.domain.diagnostics.PipelineStage
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.WorkerRunType
import com.callvault.app.domain.source.FolderConfig
import com.callvault.app.domain.source.FolderMatcher
import com.callvault.app.util.ContentTriggerTracker
import com.callvault.app.util.RedactingLogger
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Event-driven WorkManager worker triggered by MediaStore.Audio content URI changes.
 *
 * ARCHITECTURE & ANDROID LIMITS:
 * - WorkManager content URI triggers are single-shot: once fired, the worker runs and must
 *   re-enqueue itself via [WorkScheduler.scheduleContentTriggerWorker] (`APPEND_OR_REPLACE`)
 *   so continuous watching survives without a permanent foreground service.
 * - Uses 1s update delay / 8s max delay strictly on `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI`.
 * - Inspects `triggeredContentUris` first: queries only the changed MediaStore IDs for
 *   `RELATIVE_PATH` / `DISPLAY_NAME` and compares against the selected folder. Unrelated
 *   audio events (music playback, WhatsApp voice notes, downloads) skip the full scan.
 * - Falls back to the normal scan when only the generic base URI is delivered or IDs cannot be
 *   resolved, so no recording is missed.
 */
class ContentUriTriggerWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    @VisibleForTesting
    internal data class TriggeredAudioItem(
        val id: Long,
        val relativePath: String?,
        val displayName: String?
    )

    @VisibleForTesting
    internal sealed interface TriggeredMediaQueryResult {
        data class Resolved(val items: List<TriggeredAudioItem>) : TriggeredMediaQueryResult
        data object Unresolvable : TriggeredMediaQueryResult
    }

    internal enum class TriggerDecision {
        MATCHED_SCAN,
        FALLBACK_SCAN,
        SKIP_UNRELATED
    }

    companion object {
        private const val TAG = "ContentTriggerWorker"
        private const val ID_BATCH_SIZE = 500

        internal fun extractTriggeredAudioIds(uris: Collection<Uri>): List<Long> {
            val ids = linkedSetOf<Long>()
            for (uri in uris) {
                if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) continue
                val segments = uri.pathSegments ?: continue
                // Match /<volume>/audio/media/<id> (e.g., external or external_primary)
                if (segments.size >= 4 &&
                    segments[segments.size - 3] == "audio" &&
                    segments[segments.size - 2] == "media"
                ) {
                    val id = segments.last().toLongOrNull()
                    if (id != null && id > 0L) {
                        ids.add(id)
                    }
                }
            }
            return ids.toList()
        }
    }

    @VisibleForTesting
    internal var entryPointOverride: WorkerEntryPoint? = null

    @VisibleForTesting
    internal var audioQueryOverride: ((List<Long>) -> TriggeredMediaQueryResult)? = null

    private fun resolveEntryPoint(): WorkerEntryPoint {
        return entryPointOverride ?: EntryPointAccessors.fromApplication(
            applicationContext,
            WorkerEntryPoint::class.java
        )
    }

    override suspend fun doWork(): Result {
        RedactingLogger.i(TAG, "MediaStore Audio URI change detected")
        // Re-arm immediately BEFORE scanning so changes arriving during the scan are never lost.
        WorkScheduler.scheduleContentTriggerWorker(applicationContext)

        val entryPoint = resolveEntryPoint()
        val settingsRepository = entryPoint.settingsRepository()
        val backgroundActivityRepository = entryPoint.backgroundActivityRepository()
        val eventLogger = runCatching { entryPoint.pipelineEventLogger() }.getOrNull()

        try {
            runCatching {
                backgroundActivityRepository.recordWorkerRun(WorkerRunType.CONTENT_TRIGGER)
            }
            ContentTriggerTracker.recordTriggerFired(
                settingsRepository = settingsRepository,
                source = "ContentUriTriggerWorker"
            )

            // Skip scan if backup is disabled or no folder is selected
            val settings = settingsRepository.settings.first()
            if (!settings.backupEnabled) {
                RedactingLogger.i(TAG, "Backup disabled; skipping scan")
                runCatching {
                    eventLogger?.log(
                        stage = PipelineStage.TRIGGER,
                        result = PipelineResult.SKIPPED,
                        reasonCode = PipelineReasonCode.TRIGGER_FIRED,
                        details = "source=ContentUriTriggerWorker reason=backup_disabled"
                    )
                }
            } else if (settings.selectedFolderUri.isNullOrBlank()) {
                RedactingLogger.i(TAG, "No folder selected; skipping scan")
                runCatching {
                    eventLogger?.log(
                        stage = PipelineStage.TRIGGER,
                        result = PipelineResult.SKIPPED,
                        reasonCode = PipelineReasonCode.TRIGGER_FIRED,
                        details = "source=ContentUriTriggerWorker reason=no_folder_selected"
                    )
                }
            } else {
                when (evaluateTriggeredUris(settings, triggeredContentUris)) {
                    TriggerDecision.SKIP_UNRELATED -> {
                        RedactingLogger.i(TAG, "Triggered MediaStore audio URI(s) outside selected folder; skipping scan")
                        runCatching {
                            backgroundActivityRepository.recordWorkerRun(
                                WorkerRunType.CONTENT_TRIGGER_SKIPPED_UNRELATED
                            )
                        }
                        runCatching {
                            eventLogger?.log(
                                stage = PipelineStage.TRIGGER,
                                result = PipelineResult.SKIPPED,
                                reasonCode = PipelineReasonCode.TRIGGER_SKIPPED_UNRELATED,
                                details = "uris=${triggeredContentUris.size}"
                            )
                        }
                    }
                    TriggerDecision.MATCHED_SCAN -> {
                        runCatching {
                            eventLogger?.log(
                                stage = PipelineStage.TRIGGER,
                                result = PipelineResult.OK,
                                reasonCode = PipelineReasonCode.TRIGGER_FIRED,
                                details = "source=ContentUriTriggerWorker uris=${triggeredContentUris.size}"
                            )
                        }
                        val scanner = entryPoint.recordingScanner()
                        try {
                            scanner.scanNow()
                        } catch (e: Exception) {
                            RedactingLogger.e(TAG, "Error scanning during content trigger", e)
                        }
                    }
                    TriggerDecision.FALLBACK_SCAN -> {
                        runCatching {
                            eventLogger?.log(
                                stage = PipelineStage.TRIGGER,
                                result = PipelineResult.OK,
                                reasonCode = PipelineReasonCode.TRIGGER_FALLBACK_SCAN,
                                details = "source=ContentUriTriggerWorker uris=${triggeredContentUris.size}"
                            )
                        }
                        val scanner = entryPoint.recordingScanner()
                        try {
                            scanner.scanNow()
                        } catch (e: Exception) {
                            RedactingLogger.e(TAG, "Error scanning during content trigger", e)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            if (isStopped) {
                val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason.toString() else "PRE_API31"
                withContext(NonCancellable) {
                    runCatching {
                        eventLogger?.log(
                            stage = PipelineStage.WORKER,
                            result = PipelineResult.STOPPED,
                            reasonCode = PipelineReasonCode.WORKER_STOPPED,
                            details = "worker=ContentUriTriggerWorker stopReason=$reason"
                        )
                    }
                }
            }
            throw e
        } finally {
            if (isStopped) {
                val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason.toString() else "PRE_API31"
                withContext(NonCancellable) {
                    runCatching {
                        eventLogger?.log(
                            stage = PipelineStage.WORKER,
                            result = PipelineResult.STOPPED,
                            reasonCode = PipelineReasonCode.WORKER_STOPPED,
                            details = "worker=ContentUriTriggerWorker stopReason=$reason"
                        )
                    }
                }
            }
        }

        return Result.success()
    }

    internal fun evaluateTriggeredUris(
        settings: AppSettings,
        uris: Collection<Uri>
    ): TriggerDecision {
        val targetPath = FolderConfig.fromSettings(settings).targetRelativePath
        if (targetPath.isNullOrBlank()) {
            return TriggerDecision.FALLBACK_SCAN
        }

        val changedIds = extractTriggeredAudioIds(uris)
        if (changedIds.isEmpty()) {
            // Empty list or generic base URI only -> fall back to full scan
            return TriggerDecision.FALLBACK_SCAN
        }

        return when (val result = queryChangedAudioItems(changedIds)) {
            is TriggeredMediaQueryResult.Unresolvable -> TriggerDecision.FALLBACK_SCAN
            is TriggeredMediaQueryResult.Resolved -> {
                val items = result.items
                if (items.isEmpty()) {
                    return TriggerDecision.FALLBACK_SCAN
                }
                val anyMatchesFolder = items.any { item ->
                    FolderMatcher.isPathMatching(item.relativePath, targetPath)
                }
                if (anyMatchesFolder) {
                    return TriggerDecision.MATCHED_SCAN
                }
                val hasUnresolvedPath = items.any { it.relativePath == null }
                val resolvedIds = items.mapNotNullTo(mutableSetOf()) { it.id.takeIf { id -> id > 0L } }
                val allIdsResolved = if (resolvedIds.isNotEmpty()) {
                    changedIds.all { it in resolvedIds }
                } else {
                    items.size >= changedIds.size
                }
                if (hasUnresolvedPath || !allIdsResolved) {
                    TriggerDecision.FALLBACK_SCAN
                } else {
                    TriggerDecision.SKIP_UNRELATED
                }
            }
        }
    }

    private fun queryChangedAudioItems(ids: List<Long>): TriggeredMediaQueryResult {
        audioQueryOverride?.let { return it.invoke(ids) }
        if (ids.isEmpty()) return TriggeredMediaQueryResult.Unresolvable

        val resolver = try {
            applicationContext.contentResolver
        } catch (_: Exception) {
            null
        } ?: return TriggeredMediaQueryResult.Unresolvable

        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            ?: return TriggeredMediaQueryResult.Unresolvable

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.DISPLAY_NAME
        )

        val resolved = mutableListOf<TriggeredAudioItem>()
        return try {
            for (batch in ids.chunked(ID_BATCH_SIZE)) {
                val placeholders = batch.joinToString(",") { "?" }
                val selection = "${MediaStore.Audio.Media._ID} IN ($placeholders)"
                val selectionArgs = batch.map { it.toString() }.toTypedArray()

                val cursor = resolver.query(collection, projection, selection, selectionArgs, null)
                    ?: return TriggeredMediaQueryResult.Unresolvable

                cursor.use { c ->
                    val idCol = c.getColumnIndex(MediaStore.Audio.Media._ID)
                    val pathCol = c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                    val nameCol = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)

                    while (c.moveToNext()) {
                        val rowId = if (idCol >= 0 && !c.isNull(idCol)) c.getLong(idCol) else -1L
                        val relPath = if (pathCol >= 0 && !c.isNull(pathCol)) c.getString(pathCol) else null
                        val displayName = if (nameCol >= 0 && !c.isNull(nameCol)) c.getString(nameCol) else null
                        resolved.add(
                            TriggeredAudioItem(
                                id = rowId,
                                relativePath = relPath,
                                displayName = displayName
                            )
                        )
                    }
                }
            }
            TriggeredMediaQueryResult.Resolved(resolved)
        } catch (e: SecurityException) {
            RedactingLogger.w(TAG, "Permission prevented resolving triggered MediaStore IDs; falling back to scan", e)
            TriggeredMediaQueryResult.Unresolvable
        } catch (e: Exception) {
            RedactingLogger.w(TAG, "Error resolving triggered MediaStore IDs; falling back to scan", e)
            TriggeredMediaQueryResult.Unresolvable
        }
    }
}
