package com.callvault.app.data.drive

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.callvault.app.CallVaultApp
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.RecordingWithUpload
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.callvault.app.domain.auth.AuthorizationResult
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.SignInResult
import com.callvault.app.domain.auth.SilentTokenResult
import com.callvault.app.domain.model.AppSettings
import com.callvault.app.domain.model.AuthState
import com.callvault.app.domain.model.DriveError
import com.callvault.app.domain.model.ThemePreference
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.usecase.UploadProcessor
import com.callvault.app.migrateLegacyDriveFolderOnStartup
import com.callvault.app.util.NotificationHelper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

class DriveRepositoryTest {

    private lateinit var mockWebServer: MockWebServer
    private lateinit var repository: DriveRepositoryImpl
    private lateinit var fakeSettingsRepository: FakeSettingsRepository

    private val testPayload = "CallVault Test Audio Payload".toByteArray(Charsets.UTF_8)
    private val testFileRef = "content://callvault/recordings/test.m4a"

    @Before
    fun setUp() {
        mockWebServer = MockWebServer()
        mockWebServer.start()

        val baseUrl = mockWebServer.url("/").toString().removeSuffix("/")

        fakeSettingsRepository = FakeSettingsRepository()

        val okHttpClient = OkHttpClient.Builder().build()

        repository = DriveRepositoryImpl(
            okHttpClient = okHttpClient,
            settingsRepository = fakeSettingsRepository,
            streamProvider = { ByteArrayInputStream(testPayload) },
            baseUrl = baseUrl
        )
    }

    @After
    fun tearDown() {
        mockWebServer.shutdown()
    }

    @Test
    fun `ensureBackupFolder finds existing folder on Drive and saves ID`() = runTest {
        // Mock query response returning existing folder
        val jsonResponse = """
            {
               "files": [
                   { "id": "folder_abc_123", "name": "Call Vault", "trashed": false }
               ]
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(jsonResponse))

        val result = repository.ensureBackupFolder("mock_token")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isEqualTo("folder_abc_123")
        assertThat(fakeSettingsRepository.lastSavedFolderId).isEqualTo("folder_abc_123")
    }

    @Test
    fun `ensureBackupFolder creates new folder when none exists`() = runTest {
        // Search query returns no files
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
        // Create request returns new folder ID
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "new_created_folder_456"}"""))

        val result = repository.ensureBackupFolder("mock_token")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isEqualTo("new_created_folder_456")
        assertThat(fakeSettingsRepository.lastSavedFolderId).isEqualTo("new_created_folder_456")

        mockWebServer.takeRequest() // search
        val createRequest = mockWebServer.takeRequest()
        assertThat(createRequest.method).isEqualTo("POST")
        assertThat(createRequest.body.readUtf8()).contains("\"name\":\"Call Vault\"")
    }

    @Test
    fun `ensureBackupFolder renames legacy CallVault folder when Call Vault folder does not exist`() = runTest {
        // Search returns only legacy "CallVault" folder
        val searchJson = """
            {
               "files": [
                   { "id": "legacy_folder_777", "name": "CallVault", "trashed": false }
               ]
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(searchJson))
        // PATCH rename succeeds
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "legacy_folder_777", "name": "Call Vault"}"""))

        val result = repository.ensureBackupFolder("mock_token")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isEqualTo("legacy_folder_777")
        assertThat(fakeSettingsRepository.lastSavedFolderId).isEqualTo("legacy_folder_777")
        assertThat(mockWebServer.requestCount).isEqualTo(2)

        mockWebServer.takeRequest() // search
        val patchRequest = mockWebServer.takeRequest()
        assertThat(patchRequest.method).isEqualTo("PATCH")
        assertThat(patchRequest.path).contains("/drive/v3/files/legacy_folder_777")
        assertThat(patchRequest.body.readUtf8()).contains("\"name\":\"Call Vault\"")
    }

    @Test
    fun `ensureBackupFolder prefers existing Call Vault folder without renaming legacy folder`() = runTest {
        val searchJson = """
            {
               "files": [
                   { "id": "legacy_folder_111", "name": "CallVault", "trashed": false },
                   { "id": "new_folder_222", "name": "Call Vault", "trashed": false }
               ]
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(searchJson))

        val result = repository.ensureBackupFolder("mock_token")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isEqualTo("new_folder_222")
        assertThat(fakeSettingsRepository.lastSavedFolderId).isEqualTo("new_folder_222")
        assertThat(mockWebServer.requestCount).isEqualTo(1)
    }

    @Test
    fun `ensureBackupFolder renames saved driveFolderId if it still points to legacy CallVault folder`() = runTest {
        fakeSettingsRepository.setDriveFolderId("saved_legacy_id")
        // 1. GET saved folder returns legacy name "CallVault"
        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"id": "saved_legacy_id", "name": "CallVault", "trashed": false}""")
        )
        // 2. Search returns only legacy folder (no "Call Vault" exists)
        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "saved_legacy_id", "name": "CallVault", "trashed": false}]}""")
        )
        // 3. PATCH renames it to "Call Vault"
        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"id": "saved_legacy_id", "name": "Call Vault"}""")
        )

        val result = repository.ensureBackupFolder("mock_token")

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isEqualTo("saved_legacy_id")
        assertThat(mockWebServer.requestCount).isEqualTo(3)
        mockWebServer.takeRequest() // GET verify
        mockWebServer.takeRequest() // GET search
        val patchReq = mockWebServer.takeRequest()
        assertThat(patchReq.method).isEqualTo("PATCH")
        assertThat(patchReq.path).contains("/drive/v3/files/saved_legacy_id")
        assertThat(patchReq.body.readUtf8()).contains("\"name\":\"Call Vault\"")
    }

    @Test
    fun `migrateLegacyDriveFolderOnStartup skips when disconnected and renames legacy folder when connected`() = runTest {
        val dummyContext = ContextWrapper(null)
        val fakeAuth = object : GoogleAuthManager {
            private val state = MutableStateFlow(AuthState.DISCONNECTED)
            override val authState: StateFlow<AuthState> = state.asStateFlow()
            var tokenCalls = 0
            override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
            override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult =
                AuthorizationResult.Cancelled()
            override suspend fun getSilentAccessToken(context: Context): SilentTokenResult {
                tokenCalls++
                return SilentTokenResult.Token("startup_token")
            }
            override fun invalidateCachedToken() {}
            override fun setAuthState(state: AuthState) { this.state.value = state }
            override suspend fun disconnect(context: Context) {}
        }

        // Disconnected -> does nothing
        migrateLegacyDriveFolderOnStartup(dummyContext, fakeSettingsRepository, fakeAuth, repository)
        assertThat(fakeAuth.tokenCalls).isEqualTo(0)
        assertThat(mockWebServer.requestCount).isEqualTo(0)

        // Connected with legacy folder on Drive -> renames on startup
        fakeSettingsRepository.setGoogleAccountEmail("user@example.com")
        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "startup_legacy_id", "name": "CallVault", "trashed": false}]}""")
        )
        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"id": "startup_legacy_id", "name": "Call Vault"}""")
        )

        migrateLegacyDriveFolderOnStartup(dummyContext, fakeSettingsRepository, fakeAuth, repository)

        assertThat(fakeAuth.tokenCalls).isEqualTo(1)
        assertThat(fakeSettingsRepository.lastSavedFolderId).isEqualTo("startup_legacy_id")
        assertThat(mockWebServer.requestCount).isEqualTo(2)
        mockWebServer.takeRequest()
        val patchReq = mockWebServer.takeRequest()
        assertThat(patchReq.method).isEqualTo("PATCH")
        assertThat(patchReq.body.readUtf8()).contains("\"name\":\"Call Vault\"")
    }

    @Test
    fun `uploadFileResumable initiates session and completes chunk upload on HTTP 200`() = runTest {
        val uploadSessionUrl = mockWebServer.url("/upload_session_xyz").toString()

        // 1. Search for existing filename (name query) -> no match
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))

        // 2. Initiate session POST -> 200 with Location header
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Location", uploadSessionUrl)
        )

        // 3. Chunk upload PUT -> 200 with completion JSON
        val completionJson = """
            {
               "id": "drive_file_id_999",
               "name": "recording.m4a",
               "size": "${testPayload.size}",
               "md5Checksum": "mock_md5_hash"
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(completionJson))

        var recordedSessionUri: String? = null
        val result = repository.uploadFileResumable(
            accessToken = "mock_token",
            folderId = "folder_123",
            localFileReference = testFileRef,
            filename = "recording.m4a",
            mimeType = "audio/mp4",
            fileSize = testPayload.size.toLong(),
            onSessionInitiated = { recordedSessionUri = it }
        )

        assertThat(result.isSuccess).isTrue()
        val uploadResult = result.getOrThrow()
        assertThat(uploadResult.googleDriveFileId).isEqualTo("drive_file_id_999")
        assertThat(uploadResult.finalFilename).isEqualTo("recording.m4a")
        assertThat(uploadResult.size).isEqualTo(testPayload.size.toLong())
        assertThat(recordedSessionUri).isEqualTo(uploadSessionUrl)
    }

    @Test
    fun `uploadFileResumable resumes from interrupted chunk via HTTP 308 Range header`() = runTest {
        val uploadSessionUrl = mockWebServer.url("/upload_session_resume").toString()

        // 1. Search for existing filename -> no match
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))

        // 2. Query session status PUT with Content-Range: bytes */total -> 308 with Range
        val firstHalfLastByte = (testPayload.size / 2) - 1
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(308)
                .setHeader("Range", "bytes=0-$firstHalfLastByte")
        )

        // 3. Resumed chunk upload PUT -> 200 completion
        val completionJson = """
            {
               "id": "drive_resumed_file_111",
               "name": "recording.m4a",
               "size": "${testPayload.size}",
               "md5Checksum": "mock_md5_resumed"
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(completionJson))

        val result = repository.uploadFileResumable(
            accessToken = "mock_token",
            folderId = "folder_123",
            localFileReference = testFileRef,
            filename = "recording.m4a",
            mimeType = "audio/mp4",
            fileSize = testPayload.size.toLong(),
            existingSessionUri = uploadSessionUrl
        )

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().googleDriveFileId).isEqualTo("drive_resumed_file_111")
    }

    @Test
    fun `uploadFileResumable resolves name collision by appending numeric suffix`() = runTest {
        val uploadSessionUrl = mockWebServer.url("/upload_session_suffix").toString()

        // 1. Search for "recording.m4a" -> returns existing file with DIFFERENT size (12345 != payload.size)
        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"files": [{"id": "other_file_id", "name": "recording.m4a", "size": "12345"}]}"""
            )
        )
        // 2. Search for "recording (1).m4a" -> returns empty
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))

        // 3. Initiate session POST -> 200 with Location header
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setHeader("Location", uploadSessionUrl))

        // 4. Chunk upload PUT -> 200 with completion JSON
        val completionJson = """
            {
               "id": "suffixed_file_id_222",
               "name": "recording (1).m4a",
               "size": "${testPayload.size}"
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(completionJson))

        val result = repository.uploadFileResumable(
            accessToken = "mock_token",
            folderId = "folder_123",
            localFileReference = testFileRef,
            filename = "recording.m4a",
            mimeType = "audio/mp4",
            fileSize = testPayload.size.toLong()
        )

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().finalFilename).isEqualTo("recording (1).m4a")
    }

    @Test
    fun `uploadFileResumable treats identical existing file as already uploaded without re-upload`() = runTest {
        // 1. Search for "recording.m4a" -> returns existing file with SAME size
        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"files": [{"id": "identical_file_id", "name": "recording.m4a", "size": "${testPayload.size}"}]}"""
            )
        )

        val result = repository.uploadFileResumable(
            accessToken = "mock_token",
            folderId = "folder_123",
            localFileReference = testFileRef,
            filename = "recording.m4a",
            mimeType = "audio/mp4",
            fileSize = testPayload.size.toLong()
        )

        assertThat(result.isSuccess).isTrue()
        val uploadResult = result.getOrThrow()
        assertThat(uploadResult.googleDriveFileId).isEqualTo("identical_file_id")
        assertThat(mockWebServer.requestCount).isEqualTo(1) // No session initiation or chunk upload needed
    }

    @Test
    fun `error mapping - HTTP 401 maps to AuthExpired`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(401).setBody("""{"error": {"message": "Invalid Credentials"}}"""))

        val result = repository.ensureBackupFolder("bad_token")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(DriveError.AuthExpired::class.java)
    }

    @Test
    fun `error mapping - HTTP 403 storageQuotaExceeded maps to QuotaExceeded`() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("""{"error": {"errors": [{"reason": "storageQuotaExceeded"}]}}""")
        )

        val result = repository.ensureBackupFolder("mock_token")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(DriveError.QuotaExceeded::class.java)
    }

    @Test
    fun `error mapping - HTTP 429 maps to RateLimited with Retry-After header`() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setHeader("Retry-After", "15")
                .setBody("""{"error": {"message": "Rate limit exceeded"}}""")
        )

        val result = repository.ensureBackupFolder("mock_token")

        assertThat(result.isFailure).isTrue()
        val error = result.exceptionOrNull() as DriveError.RateLimited
        assertThat(error.retryAfterSeconds).isEqualTo(15L)
    }

    @Test
    fun `error mapping - HTTP 500 maps to ServerError`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))

        val result = repository.ensureBackupFolder("mock_token")

        assertThat(result.isFailure).isTrue()
        val error = result.exceptionOrNull() as DriveError.ServerError
        assertThat(error.code).isEqualTo(500)
    }

    @Test
    fun `HTTP 401 returns AuthExpired allowing caller to refresh token and retry successfully`() = runTest {
        // First attempt with old_token gets 401
        mockWebServer.enqueue(MockResponse().setResponseCode(401).setBody("""{"error": "Unauthorized"}"""))

        val firstResult = repository.ensureBackupFolder("old_token")
        assertThat(firstResult.isFailure).isTrue()
        assertThat(firstResult.exceptionOrNull()).isInstanceOf(DriveError.AuthExpired::class.java)

        // Caller invalidates token, requests new_token, and retries
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "folder_refreshed_999", "name": "Call Vault", "trashed": false}]}"""))

        val secondResult = repository.ensureBackupFolder("new_token")
        assertThat(secondResult.isSuccess).isTrue()
        assertThat(secondResult.getOrNull()).isEqualTo("folder_refreshed_999")

        // Verify that the second HTTP request carried the new refreshed token in Authorization header
        val req1 = mockWebServer.takeRequest()
        assertThat(req1.getHeader("Authorization")).isEqualTo("Bearer old_token")
        val req2 = mockWebServer.takeRequest()
        assertThat(req2.getHeader("Authorization")).isEqualTo("Bearer new_token")
    }

    @Test
    fun `network error maps to DriveError NetworkError without marking auth expired`() = runTest {
        // Shutdown server prematurely to simulate socket connection/network drop
        mockWebServer.shutdown()

        val result = repository.ensureBackupFolder("valid_token")

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(DriveError.NetworkError::class.java)
        // Ensure it is NOT an AuthExpired error
        assertThat(result.exceptionOrNull()).isNotInstanceOf(DriveError.AuthExpired::class.java)
    }

    @Test
    fun `cancellation mid-upload cancels OkHttp request and allows subsequent session resumption`() = runTest {
        val uploadSessionUrl = mockWebServer.url("/upload_cancellable_session").toString()

        // 1. Search for existing file -> empty
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
        // 2. Initiate session -> 200 Location
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setHeader("Location", uploadSessionUrl))
        // 3. First chunk upload: throttled/delayed so we can cancel mid-flight
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(308)
                .setHeadersDelay(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
        )

        // Phase 1: Launch upload on a separate coroutine and cancel while in-flight
        var capturedSessionUri: String? = null
        val uploadJob = launch {
            repository.uploadFileResumable(
                accessToken = "mock_token",
                folderId = "folder_123",
                localFileReference = testFileRef,
                filename = "recording.m4a",
                mimeType = "audio/mp4",
                fileSize = testPayload.size.toLong(),
                onSessionInitiated = { capturedSessionUri = it }
            )
        }

        // Wait until session is initiated and chunk upload request is in-flight
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.withTimeout(5_000) {
                while (capturedSessionUri == null || mockWebServer.requestCount < 3) {
                    kotlinx.coroutines.delay(10)
                }
            }
        }
        assertThat(capturedSessionUri).isEqualTo(uploadSessionUrl)

        // Cancel mid-upload while chunk request is running
        uploadJob.cancelAndJoin()
        assertThat(uploadJob.isCancelled).isTrue()

        // Phase 2 setup:
        // 4. Filename collision check on resume -> empty
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
        // 5. Status inquiry on resume -> 308 Range bytes=0-15
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(308)
                .setHeader("Range", "bytes=0-15")
        )
        // 6. Final resumed chunk upload -> 200 completion
        val completionJson = """
            {
               "id": "drive_cancelled_then_resumed_id",
               "name": "recording.m4a",
               "size": "${testPayload.size}"
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(completionJson))

        val resumeResult = repository.uploadFileResumable(
            accessToken = "mock_token",
            folderId = "folder_123",
            localFileReference = testFileRef,
            filename = "recording.m4a",
            mimeType = "audio/mp4",
            fileSize = testPayload.size.toLong(),
            existingSessionUri = capturedSessionUri
        )

        assertThat(resumeResult.isSuccess).isTrue()
        assertThat(resumeResult.getOrThrow().googleDriveFileId).isEqualTo("drive_cancelled_then_resumed_id")
    }

    @Test
    fun `multipart small upload sends single multipart related request under 5 MB`() = runTest {
        val responseJson = """
            {
               "id": "multipart_drive_file_1",
               "name": "small_call.m4a",
               "size": "${testPayload.size}",
               "md5Checksum": "deadbeef"
            }
        """.trimIndent()
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(responseJson))

        var lastProgressBytes = 0L
        val result = repository.uploadFile(
            accessToken = "mock_token",
            folderId = "folder_small_1",
            localFileReference = testFileRef,
            filename = "small_call.m4a",
            mimeType = "audio/mp4",
            fileSize = testPayload.size.toLong(),
            onProgress = { bytes, _ -> lastProgressBytes = bytes }
        )

        assertThat(result.isSuccess).isTrue()
        val uploaded = result.getOrThrow()
        assertThat(uploaded.googleDriveFileId).isEqualTo("multipart_drive_file_1")
        assertThat(uploaded.finalFilename).isEqualTo("small_call.m4a")
        assertThat(uploaded.md5Checksum).isEqualTo("deadbeef")
        assertThat(lastProgressBytes).isEqualTo(testPayload.size.toLong())

        assertThat(mockWebServer.requestCount).isEqualTo(1)
        val req = mockWebServer.takeRequest()
        assertThat(req.method).isEqualTo("POST")
        assertThat(req.path).startsWith("/upload/drive/v3/files?uploadType=multipart")
        assertThat(req.getHeader("Authorization")).isEqualTo("Bearer mock_token")
        assertThat(req.getHeader("Content-Type")).startsWith("multipart/related; boundary=")
        val bodyText = req.body.readUtf8()
        assertThat(bodyText).contains("\"name\":\"small_call.m4a\"")
        assertThat(bodyText).contains("folder_small_1")
        assertThat(bodyText).contains("CallVault Test Audio Payload")
    }

    @Test
    fun `multipart upload streams real intermediate byte progress before HTTP 200 completion`() = runTest {
        val mediumSize = 300 * 1024 // 300 KiB (< 5 MB multipart threshold, > 128 KiB streaming emit interval)
        val mediumPayload = ByteArray(mediumSize) { (it % 251).toByte() }
        val baseUrl = mockWebServer.url("/").toString().removeSuffix("/")
        val mediumRepo = DriveRepositoryImpl(
            okHttpClient = OkHttpClient.Builder().build(),
            settingsRepository = fakeSettingsRepository,
            streamProvider = { ByteArrayInputStream(mediumPayload) },
            baseUrl = baseUrl
        )

        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"multipart_stream_id","name":"medium_call.m4a","size":"$mediumSize"}""")
        )

        val progressEvents = mutableListOf<Long>()
        val result = mediumRepo.uploadFile(
            accessToken = "mock_token",
            folderId = "folder_stream_1",
            localFileReference = testFileRef,
            filename = "medium_call.m4a",
            mimeType = "audio/mp4",
            fileSize = mediumSize.toLong(),
            onProgress = { uploaded, _ -> progressEvents.add(uploaded) }
        )

        assertThat(result.isSuccess).isTrue()
        assertThat(progressEvents.last()).isEqualTo(mediumSize.toLong())
        assertThat(progressEvents.any { it in 1L until mediumSize.toLong() }).isTrue()
    }

    @Test
    fun `resumable large upload uses chunked resumable protocol for files at or above 5 MB`() = runTest {
        val largeSize = DriveRepository.MULTIPART_THRESHOLD_BYTES.toInt() + 512
        val largePayload = ByteArray(largeSize) { (it % 251).toByte() }
        val baseUrl = mockWebServer.url("/").toString().removeSuffix("/")
        val largeRepo = DriveRepositoryImpl(
            okHttpClient = OkHttpClient.Builder().build(),
            settingsRepository = fakeSettingsRepository,
            streamProvider = { ByteArrayInputStream(largePayload) },
            baseUrl = baseUrl
        )

        // 1. Filename search
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
        // 2. Resumable session initiation
        val sessionUrl = mockWebServer.url("/upload/session/large_5mb").toString()
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        // 3. First 5 MiB chunk -> 308 Resume Incomplete
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(308)
                .setHeader("Range", "bytes=0-${DriveRepository.MULTIPART_THRESHOLD_BYTES - 1}")
        )
        // 4. Trailing 512-byte chunk -> 200 OK
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"resumable_large_id","name":"large_call.m4a","size":"$largeSize"}""")
        )

        val progressEvents = mutableListOf<Long>()
        val result = largeRepo.uploadFile(
            accessToken = "mock_token",
            folderId = "folder_large_1",
            localFileReference = testFileRef,
            filename = "large_call.m4a",
            mimeType = "audio/mp4",
            fileSize = largeSize.toLong(),
            onProgress = { uploaded, _ -> progressEvents.add(uploaded) }
        )

        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow().googleDriveFileId).isEqualTo("resumable_large_id")
        assertThat(progressEvents).containsExactly(
            DriveRepository.MULTIPART_THRESHOLD_BYTES,
            largeSize.toLong()
        ).inOrder()

        assertThat(mockWebServer.requestCount).isEqualTo(4)
        val searchReq = mockWebServer.takeRequest()
        assertThat(searchReq.method).isEqualTo("GET")
        val initReq = mockWebServer.takeRequest()
        assertThat(initReq.method).isEqualTo("POST")
        assertThat(initReq.path).isEqualTo("/upload/drive/v3/files?uploadType=resumable")
        val chunk1Req = mockWebServer.takeRequest()
        assertThat(chunk1Req.method).isEqualTo("PUT")
        assertThat(chunk1Req.getHeader("Content-Range"))
            .isEqualTo("bytes 0-${DriveRepository.MULTIPART_THRESHOLD_BYTES - 1}/$largeSize")
        val chunk2Req = mockWebServer.takeRequest()
        assertThat(chunk2Req.method).isEqualTo("PUT")
        assertThat(chunk2Req.getHeader("Content-Range"))
            .isEqualTo("bytes ${DriveRepository.MULTIPART_THRESHOLD_BYTES}-${largeSize - 1}/$largeSize")
    }

    @Test
    fun `folder 404 recreate - reuses cached folder first then lazily verifies and recreates on 404`() = runTest {
        fakeSettingsRepository.setBackupEnabled(true)
        fakeSettingsRepository.setDriveFolderId("stale_cached_folder_id")

        val recordingDao = InMemoryRecordingDao()
        val uploadDao = InMemoryUploadDao()
        recordingDao.recordings[50L] = RecordingEntity(
            recordingId = 50L,
            originalFilename = "call_404.m4a",
            localFileReference = testFileRef,
            fileSize = testPayload.size.toLong(),
            fileFormat = "m4a",
            detectedTimestamp = 1_700_000_000_000L,
            fileStatus = FileStatus.READY,
            checksum = "sha_50",
            sourceType = SourceType.MEDIASTORE,
            sourceKey = "ms_50"
        )
        uploadDao.uploads["u_404"] = UploadEntity(
            uploadId = "u_404",
            recordingId = 50L,
            uploadStatus = UploadStatus.WAITING
        )

        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
        }
        val authManager = TestAuthManager { SilentTokenResult.Token("tok_404_test") }
        val notifHelper = NoOpNotificationHelper(context, fakeSettingsRepository)
        val processor = UploadProcessor(
            context = context,
            uploadDao = uploadDao,
            recordingDao = recordingDao,
            driveRepository = repository,
            googleAuthManager = authManager,
            settingsRepository = fakeSettingsRepository,
            notificationHelper = notifHelper
        ).apply {
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }

        // 1. Direct upload with cached folder ID -> Drive responds 404 (no prior folder lookup!)
        mockWebServer.enqueue(
            MockResponse().setResponseCode(404).setBody("""{"error":{"code":404,"message":"File not found: stale_cached_folder_id"}}""")
        )
        // 2. Lazy verify of stale_cached_folder_id -> 404
        mockWebServer.enqueue(MockResponse().setResponseCode(404))
        // 3. Search existing "Call Vault" folders -> empty
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files":[]}"""))
        // 4. Create new "Call Vault" folder
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"recreated_folder_789"}"""))
        // 5. Retry upload into recreated folder -> 200 OK
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"uploaded_after_recreate","name":"call_404.m4a","size":"${testPayload.size}"}""")
        )

        val outcome = processor.processUpload("u_404")

        assertThat(outcome).isInstanceOf(UploadProcessor.UploadItemResult.Completed::class.java)
        assertThat(fakeSettingsRepository.lastSavedFolderId).isEqualTo("recreated_folder_789")
        assertThat(uploadDao.uploads["u_404"]?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
        assertThat(uploadDao.uploads["u_404"]?.googleDriveFileId).isEqualTo("uploaded_after_recreate")

        assertThat(mockWebServer.requestCount).isEqualTo(5)
        val req1 = mockWebServer.takeRequest()
        assertThat(req1.path).startsWith("/upload/drive/v3/files?uploadType=multipart")
        assertThat(req1.body.readUtf8()).contains("stale_cached_folder_id")

        val req2 = mockWebServer.takeRequest()
        assertThat(req2.method).isEqualTo("GET")
        assertThat(req2.path).startsWith("/drive/v3/files/stale_cached_folder_id")

        val req3 = mockWebServer.takeRequest()
        assertThat(req3.method).isEqualTo("GET")

        val req4 = mockWebServer.takeRequest()
        assertThat(req4.method).isEqualTo("POST")
        assertThat(req4.path).isEqualTo("/drive/v3/files")

        val req5 = mockWebServer.takeRequest()
        assertThat(req5.path).startsWith("/upload/drive/v3/files?uploadType=multipart")
        assertThat(req5.body.readUtf8()).contains("recreated_folder_789")
    }

    @Test
    fun `token pre-warm failure falls back cleanly to fresh token and completes upload`() = runTest {
        fakeSettingsRepository.setBackupEnabled(true)
        fakeSettingsRepository.setDriveFolderId("cached_folder_prewarm")

        val recordingDao = InMemoryRecordingDao()
        val uploadDao = InMemoryUploadDao()
        recordingDao.recordings[60L] = RecordingEntity(
            recordingId = 60L,
            originalFilename = "prewarm_a.m4a",
            localFileReference = testFileRef,
            fileSize = testPayload.size.toLong(),
            fileFormat = "m4a",
            detectedTimestamp = 1_700_000_000_000L,
            fileStatus = FileStatus.READY,
            checksum = "sha_60",
            sourceType = SourceType.MEDIASTORE,
            sourceKey = "ms_60"
        )
        recordingDao.recordings[61L] = recordingDao.recordings[60L]!!.copy(
            recordingId = 61L,
            originalFilename = "prewarm_b.m4a",
            checksum = "sha_61",
            sourceKey = "ms_61"
        )
        recordingDao.recordings[62L] = recordingDao.recordings[60L]!!.copy(
            recordingId = 62L,
            originalFilename = "prewarm_c.m4a",
            checksum = "sha_62",
            sourceKey = "ms_62"
        )
        uploadDao.uploads["u_net_err"] = UploadEntity("u_net_err", 60L, uploadStatus = UploadStatus.WAITING)
        uploadDao.uploads["u_throw"] = UploadEntity("u_throw", 61L, uploadStatus = UploadStatus.WAITING)
        uploadDao.uploads["u_persistent"] = UploadEntity("u_persistent", 62L, uploadStatus = UploadStatus.WAITING)

        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
        }
        var fallbackCalls = 0
        var fallbackShouldFail = false
        val authManager = TestAuthManager {
            fallbackCalls++
            if (fallbackShouldFail) {
                SilentTokenResult.NetworkError("Persistent offline error")
            } else {
                SilentTokenResult.Token("fresh_fallback_token")
            }
        }
        val notifHelper = NoOpNotificationHelper(context, fakeSettingsRepository)
        val processor = UploadProcessor(
            context = context,
            uploadDao = uploadDao,
            recordingDao = recordingDao,
            driveRepository = repository,
            googleAuthManager = authManager,
            settingsRepository = fakeSettingsRepository,
            notificationHelper = notifHelper
        ).apply {
            networkConnectedProvider = { true }
            networkMeteredProvider = { false }
        }

        // Case A: Pre-warmed Deferred returned NetworkError -> falls back cleanly to getSilentAccessToken
        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"id":"id_60","name":"prewarm_a.m4a","size":"${testPayload.size}"}""")
        )
        val resA = processor.processUpload(
            uploadId = "u_net_err",
            prewarmedToken = CompletableDeferred(SilentTokenResult.NetworkError("Transient pre-warm error")),
            prewarmedFolderId = CompletableDeferred(Result.success("cached_folder_prewarm"))
        )
        assertThat(resA).isInstanceOf(UploadProcessor.UploadItemResult.Completed::class.java)
        assertThat(fallbackCalls).isEqualTo(1)
        val reqA = mockWebServer.takeRequest()
        assertThat(reqA.getHeader("Authorization")).isEqualTo("Bearer fresh_fallback_token")

        // Case B: Pre-warmed Deferred threw exception -> caught cleanly, falls back to getSilentAccessToken
        mockWebServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"id":"id_61","name":"prewarm_b.m4a","size":"${testPayload.size}"}""")
        )
        val throwingDeferred = CompletableDeferred<SilentTokenResult>().apply {
            completeExceptionally(IOException("Pre-warm socket error"))
        }
        val resB = processor.processUpload(
            uploadId = "u_throw",
            prewarmedToken = throwingDeferred,
            prewarmedFolderId = CompletableDeferred(Result.success("cached_folder_prewarm"))
        )
        assertThat(resB).isInstanceOf(UploadProcessor.UploadItemResult.Completed::class.java)
        assertThat(fallbackCalls).isEqualTo(2)
        val reqB = mockWebServer.takeRequest()
        assertThat(reqB.getHeader("Authorization")).isEqualTo("Bearer fresh_fallback_token")

        // Case C: Both pre-warm and fallback fail with NetworkError -> DeferredToQueue, zero HTTP calls, auth not EXPIRED
        fallbackShouldFail = true
        val resC = processor.processUpload(
            uploadId = "u_persistent",
            prewarmedToken = CompletableDeferred(SilentTokenResult.NetworkError("Pre-warm offline")),
            prewarmedFolderId = CompletableDeferred(Result.success("cached_folder_prewarm"))
        )
        assertThat(resC).isInstanceOf(UploadProcessor.UploadItemResult.DeferredToQueue::class.java)
        assertThat(authManager.authState.value).isEqualTo(AuthState.CONNECTED)
        assertThat(uploadDao.uploads["u_persistent"]?.retryCount).isEqualTo(0)
        assertThat(mockWebServer.requestCount).isEqualTo(2)
    }

    @Test
    fun `uploadFileMultipart distinguishes 0-byte FileUnreadable from non-zero byte mismatch NetworkError`() = runTest {
        val baseUrl = mockWebServer.url("/").toString().removeSuffix("/")

        val emptyRepo = DriveRepositoryImpl(
            okHttpClient = OkHttpClient.Builder().build(),
            settingsRepository = fakeSettingsRepository,
            streamProvider = { ByteArrayInputStream(ByteArray(0)) },
            baseUrl = baseUrl
        )
        val zeroResult = emptyRepo.uploadFileMultipart(
            accessToken = "mock_token",
            folderId = "folder_1",
            localFileReference = testFileRef,
            filename = "empty.m4a",
            mimeType = "audio/mp4",
            fileSize = 2048L
        )
        assertThat(zeroResult.isFailure).isTrue()
        assertThat(zeroResult.exceptionOrNull()).isInstanceOf(DriveError.FileUnreadable::class.java)

        val mismatchRepo = DriveRepositoryImpl(
            okHttpClient = OkHttpClient.Builder().build(),
            settingsRepository = fakeSettingsRepository,
            streamProvider = { ByteArrayInputStream(ByteArray(512) { 0x11 }) },
            baseUrl = baseUrl
        )
        val mismatchResult = mismatchRepo.uploadFileMultipart(
            accessToken = "mock_token",
            folderId = "folder_1",
            localFileReference = testFileRef,
            filename = "partial_size.m4a",
            mimeType = "audio/mp4",
            fileSize = 2048L
        )
        assertThat(mismatchResult.isFailure).isTrue()
        assertThat(mismatchResult.exceptionOrNull()).isInstanceOf(DriveError.NetworkError::class.java)
    }

    @Test
    fun `findFileByName escapes backslashes before quotes and resolveUniqueFilename propagates AuthExpired`() = runTest {
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))

        val searchResult = repository.findFileByName("tok", "folder_1", """call\rec'1.m4a""")
        assertThat(searchResult.isSuccess).isTrue()

        val recordedQuery = mockWebServer.takeRequest().requestUrl?.queryParameter("q")
        assertThat(recordedQuery).contains("""call\\rec\'1.m4a""")

        // HTTP 401 during filename collision lookup must return AuthExpired rather than swallowing error
        mockWebServer.enqueue(MockResponse().setResponseCode(401).setBody("Unauthorized"))
        val uploadResult = repository.uploadFileResumable(
            accessToken = "expired_token",
            folderId = "folder_1",
            localFileReference = testFileRef,
            filename = "rec.m4a",
            mimeType = "audio/mp4",
            fileSize = testPayload.size.toLong()
        )
        assertThat(uploadResult.isFailure).isTrue()
        assertThat(uploadResult.exceptionOrNull()).isInstanceOf(DriveError.AuthExpired::class.java)
    }

    @Test
    fun `uploadFileResumable drains bytes reliably when InputStream skip returns zero`() = runTest {
        val uploadSessionUrl = mockWebServer.url("/upload_zero_skip").toString()
        val payload = ByteArray(1024) { (it % 251).toByte() }
        val resumeOffset = 512

        val zeroSkipRepo = DriveRepositoryImpl(
            okHttpClient = OkHttpClient.Builder().build(),
            settingsRepository = fakeSettingsRepository,
            streamProvider = {
                val base = ByteArrayInputStream(payload)
                object : java.io.FilterInputStream(base) {
                    override fun skip(n: Long): Long = 0L
                }
            },
            baseUrl = mockWebServer.url("/").toString().removeSuffix("/")
        )

        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(308)
                .setHeader("Range", "bytes=0-${resumeOffset - 1}")
        )
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"drv_drained","name":"zero_skip.m4a","size":"${payload.size}"}""")
        )

        val result = zeroSkipRepo.uploadFileResumable(
            accessToken = "tok",
            folderId = "folder_1",
            localFileReference = "content://zero_skip",
            filename = "zero_skip.m4a",
            mimeType = "audio/mp4",
            fileSize = payload.size.toLong(),
            existingSessionUri = uploadSessionUrl
        )

        assertThat(result.isSuccess).isTrue()
        mockWebServer.takeRequest() // findFileByName
        mockWebServer.takeRequest() // 308 status probe
        val resumedPut = mockWebServer.takeRequest()
        assertThat(resumedPut.getHeader("Content-Range")).isEqualTo("bytes $resumeOffset-${payload.size - 1}/${payload.size}")
        assertThat(resumedPut.body.readByteArray()).isEqualTo(payload.copyOfRange(resumeOffset, payload.size))
    }

    private class FakeSettingsRepository : SettingsRepository {
        var lastSavedFolderId: String? = null
        private val _settings = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = _settings

        override suspend fun setDriveFolderId(folderId: String?) {
            lastSavedFolderId = folderId
            _settings.value = _settings.value.copy(driveFolderId = folderId)
        }

        override suspend fun setGoogleAccountEmail(email: String?) {
            _settings.value = _settings.value.copy(googleAccountEmail = email)
        }

        override suspend fun setBackupEnabled(enabled: Boolean) {
            _settings.value = _settings.value.copy(backupEnabled = enabled)
        }

        override suspend fun setSelectedFolderUri(uri: String?, displayName: String?) {}
        override suspend fun setWifiOnly(wifiOnly: Boolean) {}
        override suspend fun setNotificationsEnabled(enabled: Boolean) {}
        override suspend fun setThemeMode(theme: ThemePreference) {}
        override suspend fun setOnboardingCompleted(completed: Boolean) {}
        override suspend fun setMaskFilenames(mask: Boolean) {}
        override suspend fun setBackupExistingRecordings(includeExisting: Boolean) {}
        override suspend fun setNotifyNewRecordings(notify: Boolean) {}
        override suspend fun setNotifyDetected(notify: Boolean) {}
        override suspend fun setNotifyStarted(notify: Boolean) {}
        override suspend fun setNotifyCompleted(notify: Boolean) {}
        override suspend fun setNotifyFailed(notify: Boolean) {}
        override suspend fun setFlagSecureEnabled(enabled: Boolean) {}
        override suspend fun setBiometricLockEnabled(enabled: Boolean) {}
        override suspend fun setFirstRunSetupCompleted(completed: Boolean) {}
        override suspend fun recordBackupFirstEnabledTimestampIfZero(timestamp: Long) {}
        override suspend fun setLastScanTimestamp(timestamp: Long) {}
        override suspend fun setGoogleWebClientId(id: String?) {}
    }

    private class TestAuthManager(
        private val tokenFn: suspend () -> SilentTokenResult
    ) : GoogleAuthManager {
        private val _state = MutableStateFlow(AuthState.CONNECTED)
        override val authState: StateFlow<AuthState> = _state.asStateFlow()
        override suspend fun signInWithGoogle(activity: Activity): SignInResult = SignInResult.Cancelled()
        override suspend fun requestDriveAuthorization(activity: Activity, accountEmail: String): AuthorizationResult =
            AuthorizationResult.Cancelled()
        override suspend fun getSilentAccessToken(context: Context): SilentTokenResult = tokenFn()
        override fun invalidateCachedToken() {}
        override fun setAuthState(state: AuthState) { _state.value = state }
        override suspend fun disconnect(context: Context) { _state.value = AuthState.DISCONNECTED }
    }

    private class NoOpNotificationHelper(
        context: Context,
        settingsRepository: SettingsRepository
    ) : NotificationHelper(context, settingsRepository) {
        override fun createNotificationChannels() {}
        override fun showUploadStarted() {}
        override fun cancelUploadStarted() {}
        override fun showUploadCompleted(count: Int) {}
        override fun showUploadFailed(message: String) {}
        override fun showAuthRequired() {}
        override fun showDriveStorageFull() {}
    }

    private class InMemoryRecordingDao : RecordingDao {
        val recordings = mutableMapOf<Long, RecordingEntity>()
        override suspend fun getAllSourceKeys(): List<String> = recordings.values.map { it.sourceKey }
        override suspend fun getReadyRecordingsWithoutUpload(): List<RecordingEntity> = emptyList()
        override suspend fun insertIgnore(recording: RecordingEntity): Long = 1L
        override suspend fun insert(recording: RecordingEntity): Long = 1L
        override suspend fun insertAll(recordings: List<RecordingEntity>): List<Long> = emptyList()
        override suspend fun update(recording: RecordingEntity) { recordings[recording.recordingId] = recording }
        override suspend fun updateFileStatus(recordingId: Long, status: FileStatus) {}
        override suspend fun updateStatusAndChecksum(recordingId: Long, status: FileStatus, checksum: String) {}
        override suspend fun updateStatusChecksumAndReadyAt(recordingId: Long, status: FileStatus, checksum: String, readyAt: Long) {}
        override fun getRecordingById(recordingId: Long): Flow<RecordingEntity?> = flowOf(recordings[recordingId])
        override suspend fun getRecordingByIdDirect(recordingId: Long): RecordingEntity? = recordings[recordingId]
        override suspend fun getRecordingBySourceKey(sourceKey: String): RecordingEntity? = null
        override fun getRecordingsByStatus(status: FileStatus): Flow<List<RecordingEntity>> = flowOf(emptyList())
        override suspend fun getStuckOrStabilizingRecordings(): List<RecordingEntity> = emptyList()
        override suspend fun countRecordingsOlderThan(timestamp: Long): Int = 0
        override fun observePreSetupSkippedCount(firstEnabledTs: Long): Flow<Int> = flowOf(0)
        override suspend fun getPreSetupSkippedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override suspend fun getUnstartedPreSetupQueuedRecordings(firstEnabledTs: Long): List<RecordingEntity> = emptyList()
        override fun getAllRecordings(): Flow<List<RecordingEntity>> = flowOf(emptyList())
        override suspend fun delete(recording: RecordingEntity) {}
        override suspend fun deleteAll() {}
    }

    private class InMemoryUploadDao : UploadDao {
        val uploads = mutableMapOf<String, UploadEntity>()
        override suspend fun insertIgnore(upload: UploadEntity): Long { uploads[upload.uploadId] = upload; return 1L }
        override suspend fun insert(upload: UploadEntity) { uploads[upload.uploadId] = upload }
        override suspend fun insertAll(uploads: List<UploadEntity>) {}
        override suspend fun update(upload: UploadEntity) { uploads[upload.uploadId] = upload }
        override fun getUploadById(uploadId: String): Flow<UploadEntity?> = flowOf(uploads[uploadId])
        override suspend fun getUploadByIdSync(uploadId: String): UploadEntity? = uploads[uploadId]
        override suspend fun updateUploadProgress(uploadId: String, status: UploadStatus, bytesUploaded: Long, startedAt: Long) {}
        override suspend fun markUploadingIfStillPending(uploadId: String, bytesUploaded: Long, startedAt: Long): Int = 0
        override suspend fun updateResumableSession(uploadId: String, sessionUri: String) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(resumableSessionUri = sessionUri) }
        }
        override suspend fun updateBytesUploaded(uploadId: String, bytesUploaded: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(bytesUploaded = bytesUploaded) }
        }
        override suspend fun updateUploadStatus(uploadId: String, status: UploadStatus) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(uploadStatus = status) }
        }
        override suspend fun scheduleRetry(uploadId: String, lastFailureAt: Long, nextRetryAt: Long, errorMessage: String) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(
                    uploadStatus = UploadStatus.RETRY_PENDING,
                    retryCount = it.retryCount + 1,
                    lastFailureAt = lastFailureAt,
                    nextRetryAt = nextRetryAt,
                    errorMessage = errorMessage
                )
            }
        }
        override suspend fun updateRetryNextAttemptAt(uploadId: String, nextRetryAt: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(nextRetryAt = nextRetryAt) }
        }
        override suspend fun markCompleted(uploadId: String, googleDriveFileId: String, completedAt: Long) {
            uploads[uploadId]?.let {
                uploads[uploadId] = it.copy(
                    uploadStatus = UploadStatus.COMPLETED,
                    googleDriveFileId = googleDriveFileId,
                    uploadCompletedAt = completedAt,
                    nextRetryAt = null
                )
            }
        }
        override suspend fun markUploadEnqueuedIfNull(recordingId: Long, enqueuedAt: Long) {}
        override suspend fun markUploadStartedIfNull(uploadId: String, startedAt: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(uploadStartedAt = it.uploadStartedAt ?: startedAt) }
        }
        override suspend fun markTokenReadyIfNull(uploadId: String, tokenReadyAt: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(tokenReadyAt = it.tokenReadyAt ?: tokenReadyAt) }
        }
        override suspend fun markFolderReadyIfNull(uploadId: String, folderReadyAt: Long) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(folderReadyAt = it.folderReadyAt ?: folderReadyAt) }
        }
        override suspend fun getNextPendingUpload(now: Long): UploadEntity? = null
        override suspend fun getNextPendingUploadExcluding(now: Long, excludedUploadIds: List<String>): UploadEntity? = null
        override suspend fun getOldestEligiblePendingUpload(now: Long): UploadEntity? = null
        override suspend fun getPendingUploadsCount(): Int = 0
        override suspend fun getDuePendingUploadsCount(now: Long): Int = 0
        override suspend fun getMinNextRetryAt(): Long? = null
        override suspend fun hasDueRetryPending(now: Long): Boolean = false
        override suspend fun getRetryPendingUploads(): List<UploadEntity> = emptyList()
        override suspend fun resetStuckUploads(cutoffTimestamp: Long): Int = 0
        override suspend fun updateStatusAndErrorWithoutIncrementingRetry(uploadId: String, status: UploadStatus, errorMessage: String?) {
            uploads[uploadId]?.let { uploads[uploadId] = it.copy(uploadStatus = status, errorMessage = errorMessage) }
        }
        override suspend fun markFailedWithFinalError(uploadId: String, errorMessage: String) {}
        override suspend fun markFailedWithFailureTimestamp(uploadId: String, errorMessage: String, lastFailureAt: Long) {}
        override suspend fun getUploadByRecordingId(recordingId: Long): UploadEntity? = null
        override fun getUploadsByStatus(status: UploadStatus): Flow<List<UploadEntity>> = flowOf(emptyList())
        override suspend fun countCompletedUploadsWithChecksum(checksum: String): Int = 0
        override fun getTotalRecordingsCount(): Flow<Int> = flowOf(0)
        override fun getUploadedCount(): Flow<Int> = flowOf(0)
        override fun getPendingCount(): Flow<Int> = flowOf(0)
        override fun getFailedCount(): Flow<Int> = flowOf(0)
        override fun getUploadedCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getPendingCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getFailedCountSince(minTimestamp: Long): Flow<Int> = flowOf(0)
        override fun getLastSuccessfulBackupTimestamp(): Flow<Long?> = flowOf(null)
        override fun getLastSuccessfulBackupTimestampSince(minTimestamp: Long): Flow<Long?> = flowOf(null)
        override fun getUploadedTotalBytesSince(minTimestamp: Long): Flow<Long> = flowOf(0L)
        override fun getActiveUploading(): Flow<RecordingWithUpload?> = flowOf(null)
        override fun getRecentCompletedBackups(minTimestamp: Long, limit: Int): Flow<List<RecordingWithUpload>> = flowOf(emptyList())
        override fun getPagedHistory(): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override fun getPagedHistoryFiltered(status: UploadStatus): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override fun getAllHistory(): Flow<List<RecordingWithUpload>> = flowOf(emptyList())
        override suspend fun retryUpload(uploadId: String) {}
        override suspend fun retryAllFailed(): Int = 0
        override fun getPagedHistoryWithFilters(status: UploadStatus?, startDate: Long?, endDate: Long?): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override fun getSkippedCount(): Flow<Int> = flowOf(0)
        override fun getPagedSkippedHistory(startDate: Long?, endDate: Long?): PagingSource<Int, RecordingWithUpload> = emptyPagingSource()
        override suspend fun deleteByRecordingId(recordingId: Long) {}
        override suspend fun deleteAll() {}
        private fun emptyPagingSource(): PagingSource<Int, RecordingWithUpload> =
            object : PagingSource<Int, RecordingWithUpload>() {
                override fun getRefreshKey(state: PagingState<Int, RecordingWithUpload>): Int? = null
                override suspend fun load(params: LoadParams<Int>): LoadResult<Int, RecordingWithUpload> =
                    LoadResult.Page(emptyList(), null, null)
            }
    }
}
