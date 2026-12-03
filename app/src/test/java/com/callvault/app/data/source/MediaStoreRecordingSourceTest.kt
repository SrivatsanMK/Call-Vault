package com.callvault.app.data.source

import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import com.callvault.app.domain.profile.DeviceProfile
import com.callvault.app.domain.profile.DeviceProfileManager
import com.callvault.app.domain.profile.OemBatteryGuideData
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderConfig
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

class MediaStoreRecordingSourceTest {

    private lateinit var dummyContext: Context
    private lateinit var deviceProfileManager: DeviceProfileManager
    private lateinit var source: TestableMediaStoreRecordingSource

    private data class QueryRecord(
        val collection: Uri?,
        val projection: Array<String>,
        val selection: String,
        val selectionArgs: Array<String>,
        val sortOrder: String,
        val limit: Int?
    )

    private val executedQueries = mutableListOf<QueryRecord>()

    private class TestableMediaStoreRecordingSource(
        context: Context,
        profileManager: DeviceProfileManager,
        val onQuery: (Uri?, Array<String>, String, Array<String>, String, Int?) -> Cursor?
    ) : MediaStoreRecordingSource(context, profileManager) {

        override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK

        override fun queryMediaStore(
            collection: Uri?,
            projection: Array<String>,
            selection: String,
            selectionArgs: Array<String>,
            sortOrder: String,
            limit: Int?
        ): Cursor? {
            return onQuery(collection, projection, selection, selectionArgs, sortOrder, limit)
        }
    }

    @Before
    fun setUp() {
        dummyContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.callvault.app"
        }
        deviceProfileManager = DeviceProfileManager(dummyContext)
        executedQueries.clear()
    }

    private fun createFakeCursor(
        columns: Array<String>,
        rows: List<Map<String, Any?>>
    ): Cursor {
        var currentIndex = -1
        var isClosed = false

        val handler = InvocationHandler { _, method, args ->
            when (method.name) {
                "moveToNext" -> {
                    currentIndex++
                    currentIndex < rows.size
                }
                "getColumnIndexOrThrow" -> {
                    val colName = args[0] as String
                    val idx = columns.indexOf(colName)
                    if (idx < 0) throw IllegalArgumentException("Column $colName not found")
                    idx
                }
                "getColumnIndex" -> {
                    val colName = args[0] as String
                    columns.indexOf(colName)
                }
                "isNull" -> {
                    val colIdx = args[0] as Int
                    val colName = columns[colIdx]
                    rows[currentIndex][colName] == null
                }
                "getString" -> {
                    val colIdx = args[0] as Int
                    val colName = columns[colIdx]
                    rows[currentIndex][colName]?.toString()
                }
                "getLong" -> {
                    val colIdx = args[0] as Int
                    val colName = columns[colIdx]
                    (rows[currentIndex][colName] as? Number)?.toLong() ?: 0L
                }
                "getInt" -> {
                    val colIdx = args[0] as Int
                    val colName = columns[colIdx]
                    (rows[currentIndex][colName] as? Number)?.toInt() ?: 0
                }
                "close" -> {
                    isClosed = true
                    null
                }
                "isClosed" -> isClosed
                else -> null
            }
        }

        return Proxy.newProxyInstance(
            Cursor::class.java.classLoader,
            arrayOf(Cursor::class.java),
            handler
        ) as Cursor
    }

    @Test
    fun `testAccess does not append LIMIT to sortOrder and stops after limit rows`() = runTest {
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.RELATIVE_PATH
        )

        // Generate 10 candidate rows in the cursor
        val rows = (1..10).map { i ->
            mapOf(
                MediaStore.Audio.Media._ID to i.toLong(),
                MediaStore.Audio.Media.DISPLAY_NAME to "call_recording_$i.m4a",
                MediaStore.Audio.Media.SIZE to (1000L * i),
                MediaStore.Audio.Media.DATE_MODIFIED to (1_700_000_000L + i),
                MediaStore.Audio.Media.RELATIVE_PATH to "Recordings/Call/"
            )
        }

        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, sel, args, sort, lim ->
            executedQueries.add(QueryRecord(coll, proj, sel, args, sort, lim))
            createFakeCursor(columns, rows)
        }

        val config = FolderConfig(targetRelativePath = "Recordings/Call")
        val results = source.testAccess(config, limit = 3)

        println("DEBUG_TEST: executedQueries.size = ${executedQueries.size}")
        for (q in executedQueries) {
            println("DEBUG_TEST: query coll=${q.collection}, sortOrder=${q.sortOrder}, limit=${q.limit}")
        }

        // 1. Verify sortOrder NEVER contains "LIMIT" (Android 11+ MediaProvider compatibility)
        //    and SQL limit is omitted so RELATIVE_PATH false-positives don't starve real matches.
        for (q in executedQueries) {
            assertThat(q.sortOrder.uppercase()).doesNotContain("LIMIT")
            assertThat(q.limit).isNull()
        }

        // 2. Verify selection uses parameterized arguments and permits IS_PENDING IS NULL
        val audioQuery = executedQueries.firstOrNull()
        assertThat(audioQuery).isNotNull()
        assertThat(audioQuery?.selection).contains("?")
        assertThat(audioQuery?.selection).isEqualTo(
            "(${MediaStore.Audio.Media.IS_PENDING} = ? OR ${MediaStore.Audio.Media.IS_PENDING} IS NULL) AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
        )
        assertThat(audioQuery?.selectionArgs).isEqualTo(arrayOf("0", "%recordings/call%"))

        // 3. Verify exactly 3 results were returned even though cursor had 10 rows
        assertThat(results.size).isEqualTo(3)
        // 4. Verify stable sourceKey format (ms_<ID>)
        assertThat(results[0].sourceKey).isEqualTo("ms_3")
        assertThat(results[1].sourceKey).isEqualTo("ms_2")
        assertThat(results[2].sourceKey).isEqualTo("ms_1")
    }

    @Test
    fun `scan uses parameterized selectionArgs for dateModified and does not contain LIMIT in sortOrder`() = runTest {
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.RELATIVE_PATH
        )

        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, sel, args, sort, lim ->
            executedQueries.add(QueryRecord(coll, proj, sel, args, sort, lim))
            createFakeCursor(columns, emptyList())
        }

        val config = FolderConfig(targetRelativePath = "Recordings/Call")
        val sinceMs = 1_700_000_000_000L
        source.scan(config, sinceTimestamp = sinceMs)

        val audioQuery = executedQueries.firstOrNull()
        assertThat(audioQuery).isNotNull()
        // sortOrder has NO LIMIT
        assertThat(audioQuery?.sortOrder?.uppercase()).doesNotContain("LIMIT")
        assertThat(audioQuery?.limit).isNull()

        // selection uses ? placeholders instead of concatenated timestamps
        assertThat(audioQuery?.selection).isEqualTo(
            "(${MediaStore.Audio.Media.IS_PENDING} = ? OR ${MediaStore.Audio.Media.IS_PENDING} IS NULL) AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? AND " +
                "(${MediaStore.Audio.Media.DATE_ADDED} >= ? OR ${MediaStore.Audio.Media.DATE_MODIFIED} >= ?)"
        )
        val sinceSec = (sinceMs / 1000L).toString()
        assertThat(audioQuery?.selectionArgs).isEqualTo(arrayOf("0", "%recordings/call%", sinceSec, sinceSec))
    }

    @Test
    fun `scan reads IS_PENDING column into DiscoveredRecording when present in cursor`() = runTest {
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.IS_PENDING
        )

        val rows = listOf(
            mapOf(
                MediaStore.Audio.Media._ID to 10L,
                MediaStore.Audio.Media.DISPLAY_NAME to "ready.m4a",
                MediaStore.Audio.Media.SIZE to 1000L,
                MediaStore.Audio.Media.DATE_MODIFIED to 1_700_000_010L,
                MediaStore.Audio.Media.RELATIVE_PATH to "Recordings/Call/",
                MediaStore.Audio.Media.IS_PENDING to 0
            ),
            mapOf(
                MediaStore.Audio.Media._ID to 11L,
                MediaStore.Audio.Media.DISPLAY_NAME to "pending.m4a",
                MediaStore.Audio.Media.SIZE to 1000L,
                MediaStore.Audio.Media.DATE_MODIFIED to 1_700_000_011L,
                MediaStore.Audio.Media.RELATIVE_PATH to "Recordings/Call/",
                MediaStore.Audio.Media.IS_PENDING to 1
            )
        )

        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, _, _, _, _, _ ->
            if (coll == MediaStore.Audio.Media.EXTERNAL_CONTENT_URI) createFakeCursor(columns, rows)
            else createFakeCursor(columns, emptyList())
        }

        val results = source.scan(FolderConfig(targetRelativePath = "Recordings/Call"), sinceTimestamp = 0L)
        assertThat(results).hasSize(2)
        assertThat(results.first { it.sourceKey == "ms_10" }.isPending).isFalse()
        assertThat(results.first { it.sourceKey == "ms_11" }.isPending).isTrue()
    }

    @Test
    fun `delta scan filter includes lastSeenMaxMediaId, DATE_ADDED, DATE_MODIFIED, and pendingMediaIds`() = runTest {
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.RELATIVE_PATH
        )

        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, sel, args, sort, lim ->
            executedQueries.add(QueryRecord(coll, proj, sel, args, sort, lim))
            createFakeCursor(columns, emptyList())
        }

        val config = FolderConfig(
            targetRelativePath = "Recordings/Call",
            lastSeenMaxMediaId = 500L,
            pendingMediaIds = setOf(77L, 42L)
        )
        val sinceMs = 1_700_000_000_000L
        source.scan(config, sinceTimestamp = sinceMs)

        assertThat(executedQueries).hasSize(2) // Audio + Files
        val audioQuery = executedQueries[0]
        assertThat(audioQuery.selection).isEqualTo(
            "(${MediaStore.Audio.Media.IS_PENDING} = ? OR ${MediaStore.Audio.Media.IS_PENDING} IS NULL) AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? AND " +
                "(${MediaStore.Audio.Media._ID} > ? OR ${MediaStore.Audio.Media.DATE_ADDED} >= ? OR " +
                "${MediaStore.Audio.Media.DATE_MODIFIED} >= ? OR ${MediaStore.Audio.Media._ID} IN (?,?))"
        )
        val sinceSec = (sinceMs / 1000L).toString()
        assertThat(audioQuery.selectionArgs).isEqualTo(
            arrayOf("0", "%recordings/call%", "500", sinceSec, sinceSec, "42", "77")
        )
    }

    @Test
    fun `fullSweep omits lastSeenMaxMediaId shortcut filter so missed older IDs are swept`() = runTest {
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.RELATIVE_PATH
        )

        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, sel, args, sort, lim ->
            executedQueries.add(QueryRecord(coll, proj, sel, args, sort, lim))
            createFakeCursor(columns, emptyList())
        }

        val config = FolderConfig(
            targetRelativePath = "Recordings/Call",
            lastSeenMaxMediaId = 500L,
            fullSweep = true
        )
        val sinceMs = 1_700_000_000_000L
        source.scan(config, sinceTimestamp = sinceMs)

        val audioQuery = executedQueries.first()
        assertThat(audioQuery.selection).doesNotContain("${MediaStore.Audio.Media._ID} > ?")
        val sinceSec = (sinceMs / 1000L).toString()
        assertThat(audioQuery.selectionArgs).isEqualTo(arrayOf("0", "%recordings/call%", sinceSec, sinceSec))
    }

    private fun testProfile(name: String, candidates: List<String>): DeviceProfile = DeviceProfile(
        manufacturerKey = listOf(name.lowercase()),
        displayName = name,
        suggestedFolderCandidates = candidates,
        batteryGuide = OemBatteryGuideData(name, name, "Unrestricted")
    )

    private fun autoDetectColumns(): Array<String> = arrayOf(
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
        MediaStore.Audio.Media.IS_AUDIOBOOK
    )

    private fun audioRow(
        id: Long,
        relPath: String,
        name: String,
        dateModSec: Long = 1_700_000_000L,
        size: Long = 4096L,
        mime: String = "audio/mp4",
        isMusic: Int = 0,
        isRingtone: Int = 0
    ): Map<String, Any?> = mapOf(
        MediaStore.Audio.Media._ID to id,
        MediaStore.Audio.Media.DISPLAY_NAME to name,
        MediaStore.Audio.Media.RELATIVE_PATH to relPath,
        MediaStore.Audio.Media.DATE_MODIFIED to dateModSec,
        MediaStore.Audio.Media.DATE_ADDED to dateModSec,
        MediaStore.Audio.Media.SIZE to size,
        MediaStore.Audio.Media.MIME_TYPE to mime,
        MediaStore.Audio.Media.IS_PENDING to 0,
        MediaStore.Audio.Media.IS_MUSIC to isMusic,
        MediaStore.Audio.Media.IS_RINGTONE to isRingtone,
        MediaStore.Audio.Media.IS_ALARM to 0,
        MediaStore.Audio.Media.IS_NOTIFICATION to 0,
        MediaStore.Audio.Media.IS_PODCAST to 0,
        MediaStore.Audio.Media.IS_AUDIOBOOK to 0
    )

    private fun isAudioStoreQuery(collection: Uri?, projection: Array<String>): Boolean {
        if (collection != null) {
            return collection == MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        return projection.contains(MediaStore.Audio.Media.IS_MUSIC)
    }

    @Test
    fun `findCandidateFolders returns empty list when MediaStore has no files instead of fabricating hardcoded folders`() = runTest {
        val cols = autoDetectColumns()
        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { _, _, _, _, _, _ ->
            createFakeCursor(cols, emptyList())
        }.apply {
            profileProvider = { testProfile("Samsung", listOf("Recordings/Call", "Sounds/CallRecordings")) }
            existingDirectoryProvider = { null }
        }

        val detected = source.findCandidateFolders()
        assertThat(detected).isEmpty()
    }

    @Test
    fun `findCandidateFolders rejects unrelated music, downloads, ringtones, messaging voice notes, and plain voice memos`() = runTest {
        val cols = autoDetectColumns()
        val rows = listOf(
            audioRow(1L, "Music/", "Track 01 - Summer.mp3", isMusic = 1),
            audioRow(2L, "Download/", "podcast_episode.mp3"),
            audioRow(3L, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/202648/", "PTT-20261128-WA0001.opus"),
            audioRow(4L, "Ringtones/", "classic_bell.ogg", isRingtone = 1),
            audioRow(5L, "Recordings/", "My lecture memo.m4a")
        )
        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, _, _, _, _ ->
            if (isAudioStoreQuery(coll, proj)) createFakeCursor(cols, rows)
            else createFakeCursor(cols, emptyList())
        }.apply {
            profileProvider = { testProfile("Samsung", listOf("Recordings/Call")) }
            existingDirectoryProvider = { null }
        }

        val detected = source.findCandidateFolders()
        assertThat(detected).isEmpty()
    }

    @Test
    fun `findCandidateFolders returns only the single Samsung call folder even with unrelated audio present`() = runTest {
        val cols = autoDetectColumns()
        val rows = listOf(
            audioRow(1L, "Music/", "Song.mp3", isMusic = 1),
            audioRow(2L, "Recordings/", "VoiceMemo_1.m4a"),
            audioRow(3L, "Recordings/Call/", "Call recording Mom_261128_100000.m4a", dateModSec = 1_700_000_100L),
            audioRow(4L, "Recordings/Call/", "Call recording Dad_261128_110000.m4a", dateModSec = 1_700_000_200L)
        )
        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, _, _, _, _ ->
            if (isAudioStoreQuery(coll, proj)) createFakeCursor(cols, rows)
            else createFakeCursor(cols, emptyList())
        }.apply {
            profileProvider = { testProfile("Samsung", listOf("Recordings/Call", "Voice Recorder/Call")) }
            existingDirectoryProvider = { null }
        }

        val detected = source.findCandidateFolders()
        assertThat(detected).hasSize(1)
        assertThat(detected.single().relativePath).isEqualTo("Recordings/Call")
        assertThat(detected.single().fileCount).isEqualTo(2)
        assertThat(detected.single().latestFileTimestamp).isEqualTo(1_700_000_200_000L)
    }

    @Test
    fun `findCandidateFolders detects Xiaomi call_rec even when IS_MUSIC is 1 and ignores MIUI voice memos`() = runTest {
        val cols = autoDetectColumns()
        val rows = listOf(
            audioRow(1L, "MIUI/sound_recorder/", "Standard_memo.mp3", isMusic = 1),
            audioRow(2L, "MIUI/sound_recorder/call_rec/", "Call@10086(10086)_20261128143022.mp3", dateModSec = 1_700_000_300L, isMusic = 1)
        )
        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, _, _, _, _ ->
            if (isAudioStoreQuery(coll, proj)) createFakeCursor(cols, rows)
            else createFakeCursor(cols, emptyList())
        }.apply {
            profileProvider = { testProfile("Xiaomi", listOf("MIUI/sound_recorder/call_rec", "Recordings/Call")) }
            existingDirectoryProvider = { null }
        }

        val detected = source.findCandidateFolders()
        assertThat(detected).hasSize(1)
        assertThat(detected.single().relativePath).isEqualTo("MIUI/sound_recorder/call_rec")
        assertThat(detected.single().fileCount).isEqualTo(1)
    }

    @Test
    fun `findCandidateFolders queries MediaStore Files for OEM recorders with non-audio MIME types`() = runTest {
        val cols = autoDetectColumns()
        val filesRows = listOf(
            audioRow(
                id = 99L,
                relPath = "PhoneRecord/",
                name = "20261128_150000_+919876543210.amr",
                dateModSec = 1_700_000_400L,
                mime = "application/octet-stream"
            )
        )
        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, _, _, _, _ ->
            if (isAudioStoreQuery(coll, proj)) createFakeCursor(cols, emptyList())
            else createFakeCursor(cols, filesRows)
        }.apply {
            profileProvider = { testProfile("Tecno", listOf("PhoneRecord", "Record/Call")) }
            existingDirectoryProvider = { null }
        }

        val detected = source.findCandidateFolders()
        assertThat(detected).hasSize(1)
        assertThat(detected.single().relativePath).isEqualTo("PhoneRecord")
        assertThat(detected.single().fileCount).isEqualTo(1)
    }

    @Test
    fun `findCandidateFolders collapses nested date and SIM subfolders into single Vivo root folder`() = runTest {
        val cols = autoDetectColumns()
        val rows = listOf(
            audioRow(1L, "Record/Call/2026-10/", "20261015_120000_1234567890.amr", dateModSec = 1_700_000_100L),
            audioRow(2L, "Record/Call/SIM1/", "20261128_120000_1234567890.amr", dateModSec = 1_700_000_500L)
        )
        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, _, _, _, _ ->
            if (isAudioStoreQuery(coll, proj)) createFakeCursor(cols, rows)
            else createFakeCursor(cols, emptyList())
        }.apply {
            profileProvider = { testProfile("Vivo", listOf("Record/Call", "Recordings/Call")) }
            existingDirectoryProvider = { null }
        }

        val detected = source.findCandidateFolders()
        assertThat(detected).hasSize(1)
        assertThat(detected.single().relativePath).isEqualTo("Record/Call")
        assertThat(detected.single().fileCount).isEqualTo(2)
        assertThat(detected.single().latestFileTimestamp).isEqualTo(1_700_000_500_000L)
    }

    @Test
    fun `findCandidateFolders detects OnePlus Music Recordings Call Recordings as single folder`() = runTest {
        val cols = autoDetectColumns()
        val rows = listOf(
            audioRow(1L, "Music/Recordings/Call Recordings/", "Record-20261128-140000.m4a", dateModSec = 1_700_000_600L),
            audioRow(2L, "Music/Albums/Rock/", "01_Rock.mp3", isMusic = 1)
        )
        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, _, _, _, _ ->
            if (isAudioStoreQuery(coll, proj)) createFakeCursor(cols, rows)
            else createFakeCursor(cols, emptyList())
        }.apply {
            profileProvider = { testProfile("OnePlus", listOf("Recordings/Call Recordings", "Music/Recordings/Call Recordings")) }
            existingDirectoryProvider = { null }
        }

        val detected = source.findCandidateFolders()
        assertThat(detected).hasSize(1)
        assertThat(detected.single().relativePath).isEqualTo("Music/Recordings/Call Recordings")
    }

    @Test
    fun `findCandidateFolders detects unknown custom third-party folder with call filenames and returns only active one`() = runTest {
        val cols = autoDetectColumns()
        val rows = listOf(
            audioRow(1L, "OldCallBackup/", "call_recording_20220101_100000.m4a", dateModSec = 1_640_995_200L),
            audioRow(2L, "CubeCallRecorder/All/2026-11/", "phone_20261128_100000_+15551234567.amr", dateModSec = 1_700_000_700L)
        )
        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, _, _, _, _ ->
            if (isAudioStoreQuery(coll, proj)) createFakeCursor(cols, rows)
            else createFakeCursor(cols, emptyList())
        }.apply {
            profileProvider = { testProfile("Generic", listOf("Recordings/Call")) }
            existingDirectoryProvider = { null }
        }

        val detected = source.findCandidateFolders()
        assertThat(detected).hasSize(1)
        assertThat(detected.single().relativePath).isEqualTo("CubeCallRecorder/All")
    }

    @Test
    fun `findCandidateFolders rescans existing OEM directory when MediaStore initially returns empty`() = runTest {
        val cols = autoDetectColumns()
        var scanned = false
        val rowsAfterScan = listOf(
            audioRow(10L, "Recordings/Call/", "Call recording Test_261128_120000.m4a", dateModSec = 1_700_000_800L)
        )
        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, proj, _, _, _, _ ->
            if (isAudioStoreQuery(coll, proj) && scanned) {
                createFakeCursor(cols, rowsAfterScan)
            } else {
                createFakeCursor(cols, emptyList())
            }
        }.apply {
            profileProvider = { testProfile("Samsung", listOf("Recordings/Call")) }
            existingDirectoryProvider = { rel -> if (rel == "Recordings/Call") File("Recordings/Call") else null }
            mediaScannerInvoker = { scanned = true }
        }

        val detected = source.findCandidateFolders()
        assertThat(scanned).isTrue()
        assertThat(detected).hasSize(1)
        assertThat(detected.single().relativePath).isEqualTo("Recordings/Call")
    }

    @Test
    fun `testAccess finds matches past unrelated SQL LIKE rows and testAccessWithTotal returns full count`() = runTest {
        val cols = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.IS_PENDING
        )
        val rows = (1..6).map { idx ->
            mapOf(
                MediaStore.Audio.Media._ID to idx.toLong(),
                MediaStore.Audio.Media.DISPLAY_NAME to "unrelated_$idx.m4a",
                MediaStore.Audio.Media.SIZE to 1024L,
                MediaStore.Audio.Media.DATE_MODIFIED to (1_700_000_900L - idx),
                MediaStore.Audio.Media.RELATIVE_PATH to "Download/Call Recordings Fake/",
                MediaStore.Audio.Media.IS_PENDING to null
            )
        } + (7..14).map { idx ->
            mapOf(
                MediaStore.Audio.Media._ID to idx.toLong(),
                MediaStore.Audio.Media.DISPLAY_NAME to "call_$idx.m4a",
                MediaStore.Audio.Media.SIZE to 2048L,
                MediaStore.Audio.Media.DATE_MODIFIED to (1_700_000_100L + idx),
                MediaStore.Audio.Media.RELATIVE_PATH to "Recordings/Call/",
                MediaStore.Audio.Media.IS_PENDING to null
            )
        }

        source = TestableMediaStoreRecordingSource(dummyContext, deviceProfileManager) { coll, _, _, _, _, lim ->
            assertThat(lim).isNull()
            if (coll == MediaStore.Audio.Media.EXTERNAL_CONTENT_URI) createFakeCursor(cols, rows)
            else createFakeCursor(cols, emptyList())
        }

        val config = FolderConfig(targetRelativePath = "Recordings/Call")
        val preview = source.testAccess(config, limit = 3)
        assertThat(preview).hasSize(3)
        assertThat(preview.all { it.originalFilename.startsWith("call_") }).isTrue()

        val (samples, totalFound) = source.testAccessWithTotal(config, sampleLimit = 5)
        assertThat(samples).hasSize(5)
        assertThat(totalFound).isEqualTo(8)
    }
}
