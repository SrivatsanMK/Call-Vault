package com.callvault.app.data.drive

import com.callvault.app.di.DriveBaseUrl
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.model.DriveFileMetadata
import com.callvault.app.domain.model.DriveUploadResult
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.util.RedactingLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun interface ContentStreamProvider {
    fun openInputStream(fileReference: String): InputStream?
}

@Singleton
class DriveRepositoryImpl @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val settingsRepository: SettingsRepository,
    private val streamProvider: ContentStreamProvider,
    @DriveBaseUrl private val baseUrl: String = "https://www.googleapis.com"
) : DriveRepository {

    companion object {
        private const val TAG = "DriveRepository"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        // Legacy Drive folder name used prior to renaming to "Call Vault"; kept only for startup migration.
        private const val LEGACY_FOLDER_NAME = "CallVault"
        // Chunk size must be a multiple of 256 KiB. Using 5 MiB (5 * 1024 * 1024 bytes).
        const val CHUNK_SIZE = 5 * 1024 * 1024
    }

    private data class DriveFolderCandidate(
        val id: String,
        val name: String
    )

    private class FileUnreadableIOException(message: String) : IOException(message)

    private val json = Json { ignoreUnknownKeys = true }

    // Bounded total call timeout for metadata/multipart calls so dead HTTP/2 sockets fail fast
    // without imposing a 45s cap on large multi-chunk resumable PUT uploads.
    private val shortCallClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .callTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /**
     * Executes OkHttp Call asynchronously and cooperatively supports coroutine cancellation.
     */
    private suspend fun OkHttpClient.executeAsync(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = newCall(request)
            continuation.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : okhttp3.Callback {
                override fun onResponse(call: okhttp3.Call, response: Response) {
                    continuation.resume(response)
                }
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    if (continuation.isCancelled) return
                    continuation.resumeWithException(e)
                }
            })
        }

    /**
     * Find, migrate from legacy name if needed, or create the dedicated backup folder on Google Drive.
     */
    override suspend fun ensureBackupFolder(accessToken: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val existingFolderId = settingsRepository.settings.first().driveFolderId
            if (!existingFolderId.isNullOrBlank()) {
                // Verify the saved folder still exists, is not trashed, and migrate if still named "CallVault"
                val verifyUrl = "$baseUrl/drive/v3/files/$existingFolderId?fields=id,name,trashed"
                val request = Request.Builder()
                    .url(verifyUrl)
                    .addHeader("Authorization", "Bearer $accessToken")
                    .get()
                    .build()

                shortCallClient.executeAsync(request).use { response ->
                    if (response.isSuccessful) {
                        val body = response.body.string()
                        val fileObj = json.parseToJsonElement(body).jsonObject
                        val isTrashed = fileObj["trashed"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false
                        val existingName = fileObj["name"]?.jsonPrimitive?.contentOrNull
                        if (!isTrashed) {
                            if (existingName != LEGACY_FOLDER_NAME) {
                                return@withContext Result.success(existingFolderId)
                            }
                            return@withContext resolveOrMigrateLegacyFolder(
                                accessToken = accessToken,
                                knownLegacyFolderId = existingFolderId
                            )
                        }
                    } else if (response.code == 401) {
                        return@withContext Result.failure(mapErrorResponse(response))
                    }
                }
            }

            resolveOrMigrateLegacyFolder(accessToken = accessToken, knownLegacyFolderId = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: DriveError) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(DriveError.NetworkError(e))
        } catch (e: Exception) {
            Result.failure(DriveError.ServerError(0, e.localizedMessage ?: "Unknown error"))
        }
    }

    /**
     * Fast upload folder lookup: returns cached DataStore folder ID immediately when present.
     * Falls back to Drive lookup/creation only when no folder ID is cached yet.
     */
    override suspend fun getOrResolveBackupFolder(accessToken: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val cachedFolderId = settingsRepository.settings.first().driveFolderId
            if (!cachedFolderId.isNullOrBlank()) {
                return@withContext Result.success(cachedFolderId)
            }
            resolveOrMigrateLegacyFolder(accessToken = accessToken, knownLegacyFolderId = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: DriveError) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(DriveError.NetworkError(e))
        } catch (e: Exception) {
            Result.failure(DriveError.ServerError(0, e.localizedMessage ?: "Unknown error"))
        }
    }

    /**
     * Lazily verifies a stale cached folder ID when Drive answers 404.
     * If missing or trashed, clears the cached ID and recreates/re-resolves the backup folder.
     */
    override suspend fun invalidateAndRecreateBackupFolder(
        accessToken: String,
        staleFolderId: String?
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (!staleFolderId.isNullOrBlank()) {
                val verifyUrl = "$baseUrl/drive/v3/files/$staleFolderId?fields=id,name,trashed"
                val request = Request.Builder()
                    .url(verifyUrl)
                    .addHeader("Authorization", "Bearer $accessToken")
                    .get()
                    .build()

                shortCallClient.executeAsync(request).use { response ->
                    if (response.isSuccessful) {
                        val body = response.body.string()
                        val fileObj = json.parseToJsonElement(body).jsonObject
                        val isTrashed = fileObj["trashed"]?.jsonPrimitive?.contentOrNull?.toBoolean() ?: false
                        val existingName = fileObj["name"]?.jsonPrimitive?.contentOrNull
                        if (!isTrashed && existingName != LEGACY_FOLDER_NAME) {
                            settingsRepository.setDriveFolderId(staleFolderId)
                            return@withContext Result.success(staleFolderId)
                        }
                    } else if (response.code == 401) {
                        return@withContext Result.failure(mapErrorResponse(response))
                    }
                }
            }

            settingsRepository.setDriveFolderId(null)
            resolveOrMigrateLegacyFolder(accessToken = accessToken, knownLegacyFolderId = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: DriveError) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(DriveError.NetworkError(e))
        } catch (e: Exception) {
            Result.failure(DriveError.ServerError(0, e.localizedMessage ?: "Unknown error"))
        }
    }

    private suspend fun resolveOrMigrateLegacyFolder(
        accessToken: String,
        knownLegacyFolderId: String?
    ): Result<String> {
        val candidatesResult = findBackupFolderCandidates(accessToken)
        if (candidatesResult.isFailure) {
            return Result.failure(candidatesResult.exceptionOrNull()!!)
        }
        val candidates = candidatesResult.getOrThrow()

        // Prefer an existing "Call Vault" folder if one already exists
        val currentFolder = candidates.firstOrNull { it.name == DriveRepository.DRIVE_FOLDER_NAME }
        if (currentFolder != null) {
            settingsRepository.setDriveFolderId(currentFolder.id)
            return Result.success(currentFolder.id)
        }

        // Rename an existing legacy "CallVault" folder in-place instead of creating a duplicate
        val legacyFolder = candidates.firstOrNull { it.name == LEGACY_FOLDER_NAME }
        val legacyIdToRename = legacyFolder?.id ?: knownLegacyFolderId
        if (legacyIdToRename != null) {
            val renameResult = renameDriveFolder(accessToken, legacyIdToRename, DriveRepository.DRIVE_FOLDER_NAME)
            if (renameResult.isFailure) {
                return renameResult
            }
            settingsRepository.setDriveFolderId(legacyIdToRename)
            return Result.success(legacyIdToRename)
        }

        // Handle minimal responses that omit "name"
        val unnamedFolder = candidates.firstOrNull()
        if (unnamedFolder != null) {
            settingsRepository.setDriveFolderId(unnamedFolder.id)
            return Result.success(unnamedFolder.id)
        }

        // Neither folder exists: create "Call Vault"
        val createUrl = "$baseUrl/drive/v3/files"
        val folderMetadata = buildJsonObject {
            put("name", DriveRepository.DRIVE_FOLDER_NAME)
            put("mimeType", FOLDER_MIME_TYPE)
        }.toString()

        val createRequest = Request.Builder()
            .url(createUrl)
            .addHeader("Authorization", "Bearer $accessToken")
            .post(folderMetadata.toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .build()

        return shortCallClient.executeAsync(createRequest).use { response ->
            if (!response.isSuccessful) {
                return@use Result.failure(mapErrorResponse(response))
            }

            val body = response.body.string()
            val fileObj = json.parseToJsonElement(body).jsonObject
            val newFolderId = fileObj["id"]?.jsonPrimitive?.content
                ?: throw DriveError.ServerError(response.code, "Created folder had no ID")

            settingsRepository.setDriveFolderId(newFolderId)
            Result.success(newFolderId)
        }
    }

    private fun escapeDriveQueryLiteral(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'")

    private suspend fun findBackupFolderCandidates(accessToken: String): Result<List<DriveFolderCandidate>> {
        val safeTargetName = escapeDriveQueryLiteral(DriveRepository.DRIVE_FOLDER_NAME)
        val safeLegacyName = escapeDriveQueryLiteral(LEGACY_FOLDER_NAME)
        val query = "(name = '$safeTargetName' or name = '$safeLegacyName') and mimeType = '$FOLDER_MIME_TYPE' and trashed = false"
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "$baseUrl/drive/v3/files?q=$encodedQuery&fields=files(id,name,trashed)"

        val searchRequest = Request.Builder()
            .url(searchUrl)
            .addHeader("Authorization", "Bearer $accessToken")
            .get()
            .build()

        return shortCallClient.executeAsync(searchRequest).use { response ->
            if (!response.isSuccessful) {
                return@use Result.failure(mapErrorResponse(response))
            }

            val body = response.body.string()
            val rootObj = json.parseToJsonElement(body).jsonObject
            val files = rootObj["files"]?.jsonArray
            val candidates = files?.mapNotNull { element ->
                val obj = element.jsonObject
                val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: ""
                DriveFolderCandidate(id = id, name = name)
            } ?: emptyList()

            Result.success(candidates)
        }
    }

    private suspend fun renameDriveFolder(
        accessToken: String,
        folderId: String,
        newName: String
    ): Result<String> {
        val updateUrl = "$baseUrl/drive/v3/files/$folderId?fields=id,name"
        val metadata = buildJsonObject {
            put("name", newName)
        }.toString()

        val request = Request.Builder()
            .url(updateUrl)
            .addHeader("Authorization", "Bearer $accessToken")
            .patch(metadata.toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .build()

        return shortCallClient.executeAsync(request).use { response ->
            if (!response.isSuccessful) {
                Result.failure(mapErrorResponse(response))
            } else {
                RedactingLogger.i(TAG, "Renamed legacy Drive backup folder to '$newName'")
                Result.success(folderId)
            }
        }
    }

    override suspend fun findFileByName(
        accessToken: String,
        folderId: String,
        filename: String
    ): Result<DriveFileMetadata?> = withContext(Dispatchers.IO) {
        try {
            val safeFolderId = escapeDriveQueryLiteral(folderId)
            val safeName = escapeDriveQueryLiteral(filename)
            val query = "'$safeFolderId' in parents and name = '$safeName' and trashed = false"
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val searchUrl = "$baseUrl/drive/v3/files?q=$encodedQuery&fields=files(id,name,size,md5Checksum)"

            val request = Request.Builder()
                .url(searchUrl)
                .addHeader("Authorization", "Bearer $accessToken")
                .get()
                .build()

            shortCallClient.executeAsync(request).use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(mapErrorResponse(response))
                }

                val body = response.body.string()
                val rootObj = json.parseToJsonElement(body).jsonObject
                val files = rootObj["files"]?.jsonArray

                if (files.isNullOrEmpty()) {
                    return@withContext Result.success(null)
                }

                val firstFile = files[0].jsonObject
                val id = firstFile["id"]?.jsonPrimitive?.content ?: ""
                val name = firstFile["name"]?.jsonPrimitive?.content ?: filename
                val size = firstFile["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                val md5 = firstFile["md5Checksum"]?.jsonPrimitive?.contentOrNull

                Result.success(DriveFileMetadata(id = id, name = name, size = size, md5Checksum = md5))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DriveError) {
            Result.failure(e)
        } catch (e: IOException) {
            Result.failure(DriveError.NetworkError(e))
        } catch (e: Exception) {
            Result.failure(DriveError.ServerError(0, e.localizedMessage ?: "Unknown error"))
        }
    }

    /**
     * Single-request multipart upload (`uploadType=multipart`) for files smaller than 5 MB.
     */
    override suspend fun uploadFileMultipart(
        accessToken: String,
        folderId: String,
        localFileReference: String,
        filename: String,
        mimeType: String,
        fileSize: Long,
        onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
    ): Result<DriveUploadResult> = withContext(Dispatchers.IO) {
        try {
            val targetFilename = sanitizeFilename(filename)

            // Confirm the local content stream can be opened before building the streaming request body.
            streamProvider.openInputStream(localFileReference)?.close()
                ?: throw DriveError.FileUnreadable("Could not open local content reference")

            val metadata = buildJsonObject {
                put("name", targetFilename)
                put("mimeType", mimeType)
                putJsonArray("parents") {
                    add(kotlinx.serialization.json.JsonPrimitive(folderId))
                }
            }.toString()

            val progressChannel = Channel<Long>(Channel.CONFLATED)
            coroutineScope {
                val progressJob = launch {
                    var lastEmittedBytes = 0L
                    for (bytes in progressChannel) {
                        if (bytes > lastEmittedBytes) {
                            lastEmittedBytes = bytes
                            onProgress(bytes, fileSize)
                        }
                    }
                }

                val mediaBody = object : RequestBody() {
                    override fun contentType() = mimeType.toMediaType()
                    override fun contentLength(): Long = if (fileSize > 0L) fileSize else -1L
                    override fun writeTo(sink: BufferedSink) {
                        val input = streamProvider.openInputStream(localFileReference)
                            ?: throw FileUnreadableIOException("Could not open local content reference")
                        input.use { stream ->
                            val buffer = ByteArray(64 * 1024)
                            var totalRead = 0L
                            var lastSentAtMs = 0L
                            var lastSentBytes = 0L
                            while (true) {
                                val read = stream.read(buffer)
                                if (read == -1) break
                                sink.write(buffer, 0, read)
                                totalRead += read
                                val nowMs = System.currentTimeMillis()
                                if (fileSize > 0L &&
                                    totalRead < fileSize &&
                                    (totalRead - lastSentBytes >= 128 * 1024L || nowMs - lastSentAtMs >= 200L)
                                ) {
                                    lastSentAtMs = nowMs
                                    lastSentBytes = totalRead
                                    progressChannel.trySend(totalRead)
                                }
                            }
                            if (fileSize > 0L && totalRead != fileSize) {
                                if (totalRead == 0L) {
                                    throw FileUnreadableIOException("Local file stream was empty (0 bytes)")
                                }
                                // MediaStore/SAF metadata lagged behind live stream length; throw transient IOException
                                // rather than permanent FileUnreadableIOException so retry re-validates size cleanly.
                                throw IOException("Expected $fileSize bytes, read $totalRead bytes")
                            }
                        }
                    }
                }

                val multipartBody = MultipartBody.Builder()
                    .setType("multipart/related".toMediaType())
                    .addPart(metadata.toRequestBody("application/json; charset=UTF-8".toMediaType()))
                    .addPart(mediaBody)
                    .build()

                val multipartUrl = "$baseUrl/upload/drive/v3/files?uploadType=multipart&fields=id,name,size,md5Checksum"
                val request = Request.Builder()
                    .url(multipartUrl)
                    .addHeader("Authorization", "Bearer $accessToken")
                    .post(multipartBody)
                    .build()

                try {
                    shortCallClient.executeAsync(request).use { response ->
                        if (!response.isSuccessful) {
                            throw mapErrorResponse(response)
                        }

                        val body = response.body.string()
                        val fileObj = json.parseToJsonElement(body).jsonObject
                        val driveFileId = fileObj["id"]?.jsonPrimitive?.content
                            ?: throw DriveError.ServerError(response.code, "Completed file missing ID")
                        val returnedName = fileObj["name"]?.jsonPrimitive?.contentOrNull ?: targetFilename
                        val returnedSize = fileObj["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: fileSize
                        val md5 = fileObj["md5Checksum"]?.jsonPrimitive?.contentOrNull

                        if (fileSize > 0L && returnedSize > 0L && returnedSize != fileSize) {
                            throw DriveError.ServerError(
                                response.code,
                                "Uploaded file size mismatch: expected $fileSize, got $returnedSize"
                            )
                        }

                        progressChannel.close()
                        progressJob.join()
                        onProgress(fileSize, fileSize)
                        Result.success(
                            DriveUploadResult(
                                googleDriveFileId = driveFileId,
                                finalFilename = returnedName,
                                size = returnedSize,
                                md5Checksum = md5
                            )
                        )
                    }
                } finally {
                    progressChannel.close()
                    progressJob.join()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DriveError) {
            Result.failure(e)
        } catch (e: FileUnreadableIOException) {
            Result.failure(DriveError.FileUnreadable(e.message ?: "Could not open local content reference"))
        } catch (e: java.io.FileNotFoundException) {
            Result.failure(DriveError.FileUnreadable(e.message ?: "Recording file was deleted or not found"))
        } catch (e: SecurityException) {
            Result.failure(DriveError.FileUnreadable(e.message ?: "Permission denied reading recording file"))
        } catch (e: IOException) {
            Result.failure(DriveError.NetworkError(e))
        } catch (e: Exception) {
            Result.failure(DriveError.ServerError(0, e.localizedMessage ?: "Unknown error", e))
        }
    }

    /**
     * Upload using the official Google Drive Resumable Upload protocol.
     */
    override suspend fun uploadFileResumable(
        accessToken: String,
        folderId: String,
        localFileReference: String,
        filename: String,
        mimeType: String,
        fileSize: Long,
        existingSessionUri: String?,
        onSessionInitiated: suspend (sessionUri: String) -> Unit,
        onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
    ): Result<DriveUploadResult> = withContext(Dispatchers.IO) {
        try {
            // Step 1: Check for existing file with same name and resolve suffix if collision
            val resolvedFilename = resolveUniqueFilename(accessToken, folderId, filename, fileSize)
            if (resolvedFilename.alreadyUploadedResult != null) {
                RedactingLogger.i(TAG, "File already uploaded with identical size")
                return@withContext Result.success(resolvedFilename.alreadyUploadedResult)
            }
            val targetFilename = resolvedFilename.targetFilename

            var sessionUri = existingSessionUri
            var startByte = 0L

            // Step 2: If existing session URI provided, query status to resume
            if (!sessionUri.isNullOrBlank()) {
                val statusResult = querySessionStatus(sessionUri, fileSize)
                when {
                    statusResult.isComplete -> {
                        RedactingLogger.i(TAG, "Resumable session was already completed")
                        return@withContext Result.success(statusResult.uploadResult!!)
                    }
                    statusResult.resumeFromByte != null -> {
                        startByte = statusResult.resumeFromByte
                        RedactingLogger.i(TAG, "Resuming upload session from byte $startByte")
                    }
                    else -> {
                        // Session expired or invalid; initiate fresh session
                        RedactingLogger.i(TAG, "Previous session expired; starting new upload session")
                        sessionUri = null
                    }
                }
            }

            // Step 3: Initiate session if needed
            if (sessionUri.isNullOrBlank()) {
                val initiateUrl = "$baseUrl/upload/drive/v3/files?uploadType=resumable"
                val metadata = buildJsonObject {
                    put("name", targetFilename)
                    put("mimeType", mimeType)
                    putJsonArray("parents") {
                        add(kotlinx.serialization.json.JsonPrimitive(folderId))
                    }
                }.toString()

                val initRequest = Request.Builder()
                    .url(initiateUrl)
                    .addHeader("Authorization", "Bearer $accessToken")
                    .addHeader("X-Upload-Content-Type", mimeType)
                    .addHeader("X-Upload-Content-Length", fileSize.toString())
                    .post(metadata.toRequestBody("application/json; charset=UTF-8".toMediaType()))
                    .build()

                val newSession = shortCallClient.executeAsync(initRequest).use { response ->
                    if (!response.isSuccessful) {
                        throw mapErrorResponse(response)
                    }
                    val location = response.header("Location")
                        ?: throw DriveError.ServerError(response.code, "Drive did not return resumable Location header")
                    val allowedPrefix = if (baseUrl.startsWith("http://")) "http://" else "https://"
                    if (!location.startsWith(allowedPrefix, ignoreCase = true) &&
                        !location.startsWith("https://", ignoreCase = true)
                    ) {
                        throw DriveError.ServerError(response.code, "Invalid resumable upload Location scheme")
                    }
                    location
                }

                sessionUri = newSession
                startByte = 0L
                onSessionInitiated(sessionUri)
            }

            // Step 4: Open file once per upload attempt and chunk upload loop
            val inputStream = streamProvider.openInputStream(localFileReference)
                ?: throw DriveError.FileUnreadable("Could not open local content reference")

            inputStream.use { stream ->
                // Position once if resuming from an earlier chunk offset
                if (startByte > 0) {
                    skipExactBytes(stream, startByte)
                }

                var currentByte = startByte
                val buffer = ByteArray(CHUNK_SIZE)

                while (currentByte < fileSize) {
                    val chunkEnd = minOf(currentByte + CHUNK_SIZE - 1, fileSize - 1)
                    val bytesToRead = (chunkEnd - currentByte + 1).toInt()

                    // Read sequential chunk into reused buffer
                    var totalRead = 0
                    while (totalRead < bytesToRead) {
                        val read = stream.read(buffer, totalRead, bytesToRead - totalRead)
                        if (read == -1) break
                        totalRead += read
                    }

                    if (totalRead <= 0) {
                        throw DriveError.FileUnreadable("Failed to read expected $bytesToRead bytes at offset $currentByte")
                    }

                    val actualEnd = currentByte + totalRead - 1
                    val contentRange = "bytes $currentByte-$actualEnd/$fileSize"

                    val uploadRequest = Request.Builder()
                        .url(sessionUri)
                        .addHeader("Content-Type", mimeType)
                        .addHeader("Content-Range", contentRange)
                        .put(buffer.toRequestBody(mimeType.toMediaType(), 0, totalRead))
                        .build()

                    okHttpClient.executeAsync(uploadRequest).use { response ->
                        when (response.code) {
                            308 -> {
                                // Resume Incomplete - chunk accepted
                                currentByte += totalRead
                                onProgress(currentByte, fileSize)
                            }
                            200, 201 -> {
                                // Upload finished
                                val body = response.body.string()
                                val fileObj = json.parseToJsonElement(body).jsonObject
                                val driveFileId = fileObj["id"]?.jsonPrimitive?.content
                                    ?: throw DriveError.ServerError(response.code, "Completed file missing ID")
                                val returnedSize = fileObj["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: fileSize
                                val md5 = fileObj["md5Checksum"]?.jsonPrimitive?.contentOrNull

                                // Verify integrity
                                if (returnedSize > 0 && returnedSize != fileSize) {
                                    throw DriveError.ServerError(
                                        response.code,
                                        "Uploaded file size mismatch: expected $fileSize, got $returnedSize"
                                    )
                                }

                                onProgress(fileSize, fileSize)
                                return@withContext Result.success(
                                    DriveUploadResult(
                                        googleDriveFileId = driveFileId,
                                        finalFilename = targetFilename,
                                        size = returnedSize,
                                        md5Checksum = md5
                                    )
                                )
                            }
                            else -> {
                                throw mapErrorResponse(response)
                            }
                        }
                    }
                }

                throw DriveError.ServerError(500, "Upload loop terminated without 200/201 completion")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DriveError) {
            Result.failure(e)
        } catch (e: FileUnreadableIOException) {
            Result.failure(DriveError.FileUnreadable(e.message ?: "Could not open local content reference"))
        } catch (e: java.io.FileNotFoundException) {
            Result.failure(DriveError.FileUnreadable(e.message ?: "Recording file was deleted or not found"))
        } catch (e: SecurityException) {
            Result.failure(DriveError.FileUnreadable(e.message ?: "Permission denied reading recording file"))
        } catch (e: IOException) {
            Result.failure(DriveError.NetworkError(e))
        } catch (e: Exception) {
            Result.failure(DriveError.ServerError(0, e.localizedMessage ?: "Unknown error", e))
        }
    }

    /**
     * Sanitizes filenames to comply with filesystem and cloud limits:
     * - Truncates excessively long names (> 240 chars) while preserving audio extension
     * - Strips control characters
     */
    private fun sanitizeFilename(filename: String): String {
        val clean = filename.replace("[\u0000-\u001F]".toRegex(), "").trim()
        if (clean.length <= 240) return clean
        val dotIndex = clean.lastIndexOf('.')
        val ext = if (dotIndex != -1 && dotIndex > clean.length - 15) clean.substring(dotIndex) else ""
        val base = if (dotIndex != -1) clean.substring(0, dotIndex) else clean
        val truncatedBase = base.take(225)
        return "$truncatedBase…$ext"
    }

    private data class SessionStatus(
        val isComplete: Boolean = false,
        val resumeFromByte: Long? = null,
        val uploadResult: DriveUploadResult? = null
    )

    private suspend fun querySessionStatus(sessionUri: String, fileSize: Long): SessionStatus {
        try {
            val statusRequest = Request.Builder()
                .url(sessionUri)
                .addHeader("Content-Range", "bytes */$fileSize")
                .put("".toRequestBody(null))
                .build()

            shortCallClient.executeAsync(statusRequest).use { response ->
                when (response.code) {
                    308 -> {
                        val range = response.header("Range") // e.g. "bytes=0-1048575"
                        if (range != null && range.startsWith("bytes=0-")) {
                            val lastByte = range.substringAfter("bytes=0-").trim().toLongOrNull()
                            if (lastByte != null) {
                                return SessionStatus(isComplete = false, resumeFromByte = lastByte + 1)
                            }
                        }
                        return SessionStatus(isComplete = false, resumeFromByte = 0L)
                    }
                    200, 201 -> {
                        val body = response.body.string()
                        val fileObj = json.parseToJsonElement(body).jsonObject
                        val driveFileId = fileObj["id"]?.jsonPrimitive?.content ?: ""
                        val name = fileObj["name"]?.jsonPrimitive?.content ?: ""
                        val size = fileObj["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: fileSize
                        val md5 = fileObj["md5Checksum"]?.jsonPrimitive?.contentOrNull

                        return SessionStatus(
                            isComplete = true,
                            uploadResult = DriveUploadResult(
                                googleDriveFileId = driveFileId,
                                finalFilename = name,
                                size = size,
                                md5Checksum = md5
                            )
                        )
                    }
                    else -> return SessionStatus(isComplete = false, resumeFromByte = null)
                }
            }
        } catch (e: Exception) {
            return SessionStatus(isComplete = false, resumeFromByte = null)
        }
    }

    private fun skipExactBytes(stream: java.io.InputStream, bytesToSkip: Long) {
        if (bytesToSkip <= 0L) return
        if (stream is java.io.FileInputStream) {
            try {
                stream.channel.position(bytesToSkip)
                return
            } catch (_: Exception) {
                // Fall through to sequential skip/read below if channel is not seekable.
            }
        }
        var remaining = bytesToSkip
        var drainBuffer: ByteArray? = null
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }
            val buf = drainBuffer ?: ByteArray(8 * 1024).also { drainBuffer = it }
            val toRead = minOf(remaining, buf.size.toLong()).toInt()
            val read = stream.read(buf, 0, toRead)
            if (read < 0) {
                throw DriveError.FileUnreadable(
                    "Unexpected EOF while seeking to resume offset $bytesToSkip (remaining $remaining bytes)"
                )
            }
            remaining -= read.toLong()
        }
    }

    private data class FilenameResolution(
        val targetFilename: String,
        val alreadyUploadedResult: DriveUploadResult? = null
    )

    private suspend fun resolveUniqueFilename(
        accessToken: String,
        folderId: String,
        originalFilename: String,
        fileSize: Long
    ): FilenameResolution {
        val cleanFilename = sanitizeFilename(originalFilename)
        val existing = findFileByName(accessToken, folderId, cleanFilename).getOrElse { throw it }
        if (existing == null) {
            return FilenameResolution(cleanFilename)
        }

        // If file with same name exists and size matches, treat as already uploaded
        if (existing.size == fileSize && fileSize > 0) {
            return FilenameResolution(
                targetFilename = cleanFilename,
                alreadyUploadedResult = DriveUploadResult(
                    googleDriveFileId = existing.id,
                    finalFilename = existing.name,
                    size = existing.size,
                    md5Checksum = existing.md5Checksum
                )
            )
        }

        // Otherwise append numeric suffix, e.g. "Recording (1).m4a"
        val dotIndex = cleanFilename.lastIndexOf('.')
        val baseName = if (dotIndex != -1) cleanFilename.substring(0, dotIndex) else cleanFilename
        val extension = if (dotIndex != -1) cleanFilename.substring(dotIndex) else ""

        var suffix = 1
        while (suffix < 100) {
            val candidate = "$baseName ($suffix)$extension"
            val candidateFile = findFileByName(accessToken, folderId, candidate).getOrElse { throw it }
            if (candidateFile == null) {
                return FilenameResolution(targetFilename = candidate)
            }
            if (candidateFile.size == fileSize && fileSize > 0) {
                return FilenameResolution(
                    targetFilename = candidate,
                    alreadyUploadedResult = DriveUploadResult(
                        googleDriveFileId = candidateFile.id,
                        finalFilename = candidateFile.name,
                        size = candidateFile.size,
                        md5Checksum = candidateFile.md5Checksum
                    )
                )
            }
            suffix++
        }

        return FilenameResolution(cleanFilename)
    }

    private fun mapErrorResponse(response: Response): DriveError {
        val code = response.code
        val body = try { response.body.string() } catch (_: Exception) { "" }

        return when {
            code == 401 -> DriveError.AuthExpired("HTTP 401 Unauthorized: $body")
            code == 403 -> {
                when {
                    body.contains("storageQuotaExceeded", ignoreCase = true) ||
                    body.contains("quotaExceeded", ignoreCase = true) ||
                    body.contains("usageLimits", ignoreCase = true) ->
                        DriveError.QuotaExceeded("Drive quota exceeded: $body")
                    body.contains("userRateLimitExceeded", ignoreCase = true) ||
                    body.contains("rateLimitExceeded", ignoreCase = true) ->
                        DriveError.RateLimited(
                            retryAfterSeconds = response.header("Retry-After")?.toLongOrNull(),
                            details = body
                        )
                    else -> DriveError.AuthExpired("HTTP 403 Forbidden: $body")
                }
            }
            code == 429 -> DriveError.RateLimited(
                retryAfterSeconds = response.header("Retry-After")?.toLongOrNull(),
                details = body
            )
            code == 404 -> DriveError.FolderMissing("HTTP 404 Not Found: $body")
            code == 408 -> DriveError.ServerError(code, body)
            code in 400..499 -> DriveError.BadRequest(code, body)
            code in 500..599 -> DriveError.ServerError(code, body)
            else -> DriveError.ServerError(code, "HTTP $code: $body")
        }
    }
}
