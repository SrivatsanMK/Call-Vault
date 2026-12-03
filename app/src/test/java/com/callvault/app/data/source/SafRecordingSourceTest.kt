package com.callvault.app.data.source

import android.app.Application
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import com.callvault.app.domain.source.AccessState
import com.callvault.app.domain.source.FolderConfig
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SafRecordingSourceTest {

    private lateinit var context: Context
    private val treeUri: Uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ARecordings%2FCall")
    private val queriedParentDocIds = mutableListOf<String>()

    @Before
    fun setUp() {
        context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        queriedParentDocIds.clear()
    }

    private class TestableSafRecordingSource(
        context: Context,
        val onQueryChildren: (Uri) -> Cursor?
    ) : SafRecordingSource(context) {
        override fun isAccessible(config: FolderConfig): AccessState = AccessState.OK
        override fun queryChildrenCursor(
            childrenUri: Uri,
            projection: Array<String>,
            sortOrder: String
        ): Cursor? = onQueryChildren(childrenUri)
    }

    private fun createCursor(rows: List<Map<String, Any?>>): Cursor {
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        var idx = -1
        val handler = InvocationHandler { _, method, args ->
            when (method.name) {
                "moveToNext" -> {
                    idx++
                    idx < rows.size
                }
                "getColumnIndexOrThrow" -> {
                    val col = args[0] as String
                    val pos = columns.indexOf(col)
                    if (pos < 0) throw IllegalArgumentException("Missing column $col")
                    pos
                }
                "getColumnIndex" -> columns.indexOf(args[0] as String)
                "isNull" -> {
                    val col = columns[args[0] as Int]
                    rows[idx][col] == null
                }
                "getString" -> {
                    val col = columns[args[0] as Int]
                    rows[idx][col]?.toString()
                }
                "getLong" -> {
                    val col = columns[args[0] as Int]
                    (rows[idx][col] as? Number)?.toLong() ?: 0L
                }
                "close" -> null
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
    fun `skips unchanged subdirectories whose lastModified is not newer than lastScanTimestamp and traverses changed or unreported ones`() = runTest {
        val lastScanTs = 1_700_000_000_000L
        val rootDocId = "primary:Recordings/Call"

        val entriesByParent = mapOf(
            rootDocId to listOf(
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to "primary:Recordings/Call/old_dir",
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "old_dir",
                    DocumentsContract.Document.COLUMN_SIZE to 0L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to (lastScanTs - 5_000L),
                    DocumentsContract.Document.COLUMN_MIME_TYPE to DocumentsContract.Document.MIME_TYPE_DIR
                ),
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to "primary:Recordings/Call/equal_dir",
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "equal_dir",
                    DocumentsContract.Document.COLUMN_SIZE to 0L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to lastScanTs,
                    DocumentsContract.Document.COLUMN_MIME_TYPE to DocumentsContract.Document.MIME_TYPE_DIR
                ),
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to "primary:Recordings/Call/new_dir",
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "new_dir",
                    DocumentsContract.Document.COLUMN_SIZE to 0L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to (lastScanTs + 2_000L),
                    DocumentsContract.Document.COLUMN_MIME_TYPE to DocumentsContract.Document.MIME_TYPE_DIR
                ),
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to "primary:Recordings/Call/no_ts_dir",
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "no_ts_dir",
                    DocumentsContract.Document.COLUMN_SIZE to 0L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to null,
                    DocumentsContract.Document.COLUMN_MIME_TYPE to DocumentsContract.Document.MIME_TYPE_DIR
                )
            ),
            "primary:Recordings/Call/new_dir" to listOf(
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to "primary:Recordings/Call/new_dir/call_new.m4a",
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "call_new.m4a",
                    DocumentsContract.Document.COLUMN_SIZE to 2048L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to (lastScanTs + 2_000L),
                    DocumentsContract.Document.COLUMN_MIME_TYPE to "audio/mp4"
                )
            ),
            "primary:Recordings/Call/no_ts_dir" to listOf(
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to "primary:Recordings/Call/no_ts_dir/call_nots.m4a",
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "call_nots.m4a",
                    DocumentsContract.Document.COLUMN_SIZE to 4096L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to (lastScanTs + 1_000L),
                    DocumentsContract.Document.COLUMN_MIME_TYPE to "audio/mp4"
                )
            )
        )

        val source = TestableSafRecordingSource(context) { childrenUri ->
            val parentId = DocumentsContract.getDocumentId(childrenUri)
            queriedParentDocIds.add(parentId)
            createCursor(entriesByParent[parentId].orEmpty())
        }

        val config = FolderConfig(
            folderUri = treeUri.toString(),
            targetRelativePath = "Recordings/Call",
            treeUri = treeUri,
            lastScanTimestamp = lastScanTs
        )
        val results = source.scan(config, sinceTimestamp = lastScanTs - 60_000L)

        // old_dir and equal_dir MUST NOT be queried; new_dir and no_ts_dir MUST be traversed
        assertThat(queriedParentDocIds).containsExactly(
            rootDocId,
            "primary:Recordings/Call/new_dir",
            "primary:Recordings/Call/no_ts_dir"
        )
        assertThat(results.map { it.originalFilename }).containsExactly("call_new.m4a", "call_nots.m4a")
    }

    @Test
    fun `respects maxDepth limit of 3 levels deep`() = runTest {
        val rootDocId = "primary:Recordings/Call"
        val entriesByParent = mapOf(
            rootDocId to listOf(dirRow("d1")),
            "d1" to listOf(dirRow("d2")),
            "d2" to listOf(dirRow("d3")),
            "d3" to listOf(
                dirRow("d4"),
                fileRow("depth3.m4a", 1_700_000_005_000L)
            ),
            "d4" to listOf(fileRow("depth4_ignored.m4a", 1_700_000_005_000L))
        )

        val source = TestableSafRecordingSource(context) { childrenUri ->
            val parentId = DocumentsContract.getDocumentId(childrenUri)
            queriedParentDocIds.add(parentId)
            createCursor(entriesByParent[parentId].orEmpty())
        }

        val config = FolderConfig(folderUri = treeUri.toString(), treeUri = treeUri)
        val results = source.scan(config, sinceTimestamp = 0L)

        assertThat(queriedParentDocIds).containsExactly(rootDocId, "d1", "d2", "d3")
        assertThat(queriedParentDocIds).doesNotContain("d4")
        assertThat(results.map { it.originalFilename }).containsExactly("depth3.m4a")
    }

    private fun dirRow(docId: String): Map<String, Any?> = mapOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID to docId,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME to docId,
        DocumentsContract.Document.COLUMN_SIZE to 0L,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED to 1_700_000_005_000L,
        DocumentsContract.Document.COLUMN_MIME_TYPE to DocumentsContract.Document.MIME_TYPE_DIR
    )

    private fun fileRow(name: String, ts: Long): Map<String, Any?> = mapOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID to name,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME to name,
        DocumentsContract.Document.COLUMN_SIZE to 2048L,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED to ts,
        DocumentsContract.Document.COLUMN_MIME_TYPE to "audio/mp4"
    )

    @Test
    fun `scan includes unknown document IDs even with old lastModified when knownSafDocumentIds is provided`() = runTest {
        val lastScanTs = 1_700_000_000_000L
        val rootDocId = "primary:Recordings/Call"
        val entries = mapOf(
            rootDocId to listOf(
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to "doc_known",
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "already_known.m4a",
                    DocumentsContract.Document.COLUMN_SIZE to 2048L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to (lastScanTs - 500_000L),
                    DocumentsContract.Document.COLUMN_MIME_TYPE to "audio/mp4"
                ),
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to "doc_old_missed",
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "missed_old_mtime.m4a",
                    DocumentsContract.Document.COLUMN_SIZE to 2048L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to (lastScanTs - 500_000L),
                    DocumentsContract.Document.COLUMN_MIME_TYPE to "audio/mp4"
                )
            )
        )

        val source = TestableSafRecordingSource(context) { childrenUri ->
            val parentId = DocumentsContract.getDocumentId(childrenUri)
            createCursor(entries[parentId].orEmpty())
        }

        val config = FolderConfig(
            folderUri = treeUri.toString(),
            targetRelativePath = "Recordings/Call",
            treeUri = treeUri,
            lastScanTimestamp = lastScanTs,
            knownSafDocumentIds = setOf("doc_known")
        )
        val results = source.scan(config, sinceTimestamp = lastScanTs - 60_000L)

        assertThat(results.map { it.originalFilename }).containsExactly("missed_old_mtime.m4a")
    }

    @Test
    fun `fullSweep traverses old subdirectories bypassed by normal delta pruning`() = runTest {
        val lastScanTs = 1_700_000_000_000L
        val rootDocId = "primary:Recordings/Call"
        val oldDirId = "primary:Recordings/Call/old_dir"
        val entries = mapOf(
            rootDocId to listOf(
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to oldDirId,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "old_dir",
                    DocumentsContract.Document.COLUMN_SIZE to 0L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to (lastScanTs - 500_000L),
                    DocumentsContract.Document.COLUMN_MIME_TYPE to DocumentsContract.Document.MIME_TYPE_DIR
                )
            ),
            oldDirId to listOf(
                fileRow("late_publish.m4a", lastScanTs - 300_000L)
            )
        )

        val source = TestableSafRecordingSource(context) { childrenUri ->
            val parentId = DocumentsContract.getDocumentId(childrenUri)
            queriedParentDocIds.add(parentId)
            createCursor(entries[parentId].orEmpty())
        }

        val config = FolderConfig(
            folderUri = treeUri.toString(),
            targetRelativePath = "Recordings/Call",
            treeUri = treeUri,
            lastScanTimestamp = lastScanTs,
            fullSweep = true
        )
        val results = source.scan(config, sinceTimestamp = lastScanTs - 600_000L)

        assertThat(queriedParentDocIds).containsExactly(rootDocId, oldDirId)
        assertThat(results.map { it.originalFilename }).containsExactly("late_publish.m4a")
    }

    @Test
    fun `scan with sinceTimestamp zero traverses old subdirectories even when lastScanTimestamp is set`() = runTest {
        val lastScanTs = 1_700_000_000_000L
        val rootDocId = "primary:Recordings/Call"
        val oldDirId = "primary:Recordings/Call/old_dir"
        val entries = mapOf(
            rootDocId to listOf(
                mapOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID to oldDirId,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME to "old_dir",
                    DocumentsContract.Document.COLUMN_SIZE to 0L,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED to (lastScanTs - 500_000L),
                    DocumentsContract.Document.COLUMN_MIME_TYPE to DocumentsContract.Document.MIME_TYPE_DIR
                )
            ),
            oldDirId to listOf(
                fileRow("historical_call.m4a", lastScanTs - 300_000L)
            )
        )

        val source = TestableSafRecordingSource(context) { childrenUri ->
            val parentId = DocumentsContract.getDocumentId(childrenUri)
            queriedParentDocIds.add(parentId)
            createCursor(entries[parentId].orEmpty())
        }

        val config = FolderConfig(
            folderUri = treeUri.toString(),
            targetRelativePath = "Recordings/Call",
            treeUri = treeUri,
            lastScanTimestamp = lastScanTs,
            fullSweep = false
        )
        val results = source.scan(config, sinceTimestamp = 0L)

        assertThat(queriedParentDocIds).containsExactly(rootDocId, oldDirId)
        assertThat(results.map { it.originalFilename }).containsExactly("historical_call.m4a")
    }
}
