package com.callvault.app.data.local

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.callvault.app.data.local.entity.FileStatus
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.SourceType
import com.callvault.app.data.local.entity.UploadEntity
import com.callvault.app.data.local.entity.UploadStatus
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CallVaultDatabaseMigrationTest {

    private lateinit var context: Context
    private lateinit var dbFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = File(context.cacheDir, "migration_test_callvault.db").apply {
            if (exists()) delete()
        }
    }

    @After
    fun tearDown() {
        dbFile.delete()
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
    }

    @Test
    fun `migration 1 to 2 preserves existing data and adds timing columns without destructive migration`() = runTest {
        // 1. Create a genuine v1 database schema matching CallVaultDatabase version 1
        val v1Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `recordings` (
                                `recordingId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `originalFilename` TEXT NOT NULL,
                                `localFileReference` TEXT NOT NULL,
                                `fileSize` INTEGER NOT NULL,
                                `fileFormat` TEXT NOT NULL,
                                `detectedTimestamp` INTEGER NOT NULL,
                                `fileStatus` TEXT NOT NULL,
                                `checksum` TEXT,
                                `sourceType` TEXT NOT NULL,
                                `sourceKey` TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recordings_sourceKey` ON `recordings` (`sourceKey`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_recordings_detectedTimestamp` ON `recordings` (`detectedTimestamp`)")

                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `uploads` (
                                `uploadId` TEXT NOT NULL,
                                `recordingId` INTEGER NOT NULL,
                                `googleDriveFileId` TEXT,
                                `uploadStatus` TEXT NOT NULL,
                                `uploadStartedAt` INTEGER,
                                `uploadCompletedAt` INTEGER,
                                `retryCount` INTEGER NOT NULL,
                                `errorMessage` TEXT,
                                `resumableSessionUri` TEXT,
                                `bytesUploaded` INTEGER NOT NULL,
                                PRIMARY KEY(`uploadId`),
                                FOREIGN KEY(`recordingId`) REFERENCES `recordings`(`recordingId`) ON UPDATE NO ACTION ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_uploads_recordingId` ON `uploads` (`recordingId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_uploads_uploadStatus` ON `uploads` (`uploadStatus`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_uploads_uploadCompletedAt` ON `uploads` (`uploadCompletedAt`)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )

        v1Helper.writableDatabase.use { v1Db ->
            v1Db.execSQL(
                """
                INSERT INTO recordings (recordingId, originalFilename, localFileReference, fileSize, fileFormat, detectedTimestamp, fileStatus, checksum, sourceType, sourceKey)
                VALUES (7, 'legacy_call.m4a', 'content://audio/7', 2048, 'm4a', 1700000000000, 'READY', 'abc123', 'MEDIASTORE', 'ms_7')
                """.trimIndent()
            )
            v1Db.execSQL(
                """
                INSERT INTO uploads (uploadId, recordingId, googleDriveFileId, uploadStatus, uploadStartedAt, uploadCompletedAt, retryCount, errorMessage, resumableSessionUri, bytesUploaded)
                VALUES ('u-7', 7, 'drive-7', 'COMPLETED', 1700000010000, 1700000020000, 0, NULL, NULL, 2048)
                """.trimIndent()
            )
        }
        v1Helper.close()

        // 2. Open with Room v4 + MIGRATION_1_2 + MIGRATION_2_3 + MIGRATION_3_4 (NO fallbackToDestructiveMigration)
        val migratedDb = Room.databaseBuilder(
            context,
            CallVaultDatabase::class.java,
            dbFile.absolutePath
        )
            .addMigrations(
                CallVaultDatabase.MIGRATION_1_2,
                CallVaultDatabase.MIGRATION_2_3,
                CallVaultDatabase.MIGRATION_3_4,
                CallVaultDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        try {
            val rec = migratedDb.recordingDao().getRecordingByIdDirect(7L)
            assertThat(rec).isNotNull()
            assertThat(rec?.originalFilename).isEqualTo("legacy_call.m4a")
            assertThat(rec?.fileStatus).isEqualTo(FileStatus.READY)
            assertThat(rec?.fileModifiedAt).isNull()
            assertThat(rec?.detectedAt).isNull()
            assertThat(rec?.readyAt).isNull()

            val upload = migratedDb.uploadDao().getUploadByIdSync("u-7")
            assertThat(upload).isNotNull()
            assertThat(upload?.uploadStatus).isEqualTo(UploadStatus.COMPLETED)
            assertThat(upload?.uploadStartedAt).isEqualTo(1700000010000L)
            assertThat(upload?.uploadCompletedAt).isEqualTo(1700000020000L)
            assertThat(upload?.uploadEnqueuedAt).isNull()
            assertThat(upload?.tokenReadyAt).isNull()
            assertThat(upload?.folderReadyAt).isNull()

            // Verify new timing columns can be written and queried after migration
            migratedDb.recordingDao().updateStatusChecksumAndReadyAt(7L, FileStatus.READY, "abc123", 1700000005000L)
            migratedDb.uploadDao().markUploadEnqueuedIfNull(7L, 1700000006000L)
            migratedDb.uploadDao().markTokenReadyIfNull("u-7", 1700000011000L)
            migratedDb.uploadDao().markFolderReadyIfNull("u-7", 1700000012000L)

            val updatedRec = migratedDb.recordingDao().getRecordingByIdDirect(7L)
            val updatedUpload = migratedDb.uploadDao().getUploadByIdSync("u-7")
            assertThat(updatedRec?.readyAt).isEqualTo(1700000005000L)
            assertThat(updatedUpload?.uploadEnqueuedAt).isEqualTo(1700000006000L)
            assertThat(updatedUpload?.tokenReadyAt).isEqualTo(1700000011000L)
            assertThat(updatedUpload?.folderReadyAt).isEqualTo(1700000012000L)
            assertThat(updatedUpload?.nextRetryAt).isNull()
            assertThat(updatedUpload?.lastFailureAt).isNull()
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun `migration 2 to 3 preserves existing data and adds nextRetryAt and lastFailureAt without destructive migration`() = runTest {
        val v2Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `recordings` (
                                `recordingId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `originalFilename` TEXT NOT NULL,
                                `localFileReference` TEXT NOT NULL,
                                `fileSize` INTEGER NOT NULL,
                                `fileFormat` TEXT NOT NULL,
                                `detectedTimestamp` INTEGER NOT NULL,
                                `fileStatus` TEXT NOT NULL,
                                `checksum` TEXT,
                                `sourceType` TEXT NOT NULL,
                                `sourceKey` TEXT NOT NULL,
                                `fileModifiedAt` INTEGER,
                                `detectedAt` INTEGER,
                                `readyAt` INTEGER
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recordings_sourceKey` ON `recordings` (`sourceKey`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_recordings_detectedTimestamp` ON `recordings` (`detectedTimestamp`)")

                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `uploads` (
                                `uploadId` TEXT NOT NULL,
                                `recordingId` INTEGER NOT NULL,
                                `googleDriveFileId` TEXT,
                                `uploadStatus` TEXT NOT NULL,
                                `uploadStartedAt` INTEGER,
                                `uploadCompletedAt` INTEGER,
                                `retryCount` INTEGER NOT NULL,
                                `errorMessage` TEXT,
                                `resumableSessionUri` TEXT,
                                `bytesUploaded` INTEGER NOT NULL,
                                `uploadEnqueuedAt` INTEGER,
                                `tokenReadyAt` INTEGER,
                                `folderReadyAt` INTEGER,
                                PRIMARY KEY(`uploadId`),
                                FOREIGN KEY(`recordingId`) REFERENCES `recordings`(`recordingId`) ON UPDATE NO ACTION ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_uploads_recordingId` ON `uploads` (`recordingId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_uploads_uploadStatus` ON `uploads` (`uploadStatus`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_uploads_uploadCompletedAt` ON `uploads` (`uploadCompletedAt`)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )

        v2Helper.writableDatabase.use { v2Db ->
            v2Db.execSQL(
                """
                INSERT INTO recordings (recordingId, originalFilename, localFileReference, fileSize, fileFormat, detectedTimestamp, fileStatus, checksum, sourceType, sourceKey, fileModifiedAt, detectedAt, readyAt)
                VALUES (11, 'v2_call.m4a', 'content://audio/11', 4096, 'm4a', 1700000000000, 'READY', 'chk11', 'MEDIASTORE', 'ms_11', 1700000000000, 1700000002000, 1700000005000)
                """.trimIndent()
            )
            v2Db.execSQL(
                """
                INSERT INTO uploads (uploadId, recordingId, googleDriveFileId, uploadStatus, uploadStartedAt, uploadCompletedAt, retryCount, errorMessage, resumableSessionUri, bytesUploaded, uploadEnqueuedAt, tokenReadyAt, folderReadyAt)
                VALUES ('u-11', 11, NULL, 'WAITING', NULL, NULL, 0, NULL, NULL, 0, 1700000006000, NULL, NULL)
                """.trimIndent()
            )
        }
        v2Helper.close()

        val migratedDb = Room.databaseBuilder(
            context,
            CallVaultDatabase::class.java,
            dbFile.absolutePath
        )
            .addMigrations(
                CallVaultDatabase.MIGRATION_1_2,
                CallVaultDatabase.MIGRATION_2_3,
                CallVaultDatabase.MIGRATION_3_4,
                CallVaultDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        try {
            val upload = migratedDb.uploadDao().getUploadByIdSync("u-11")
            assertThat(upload).isNotNull()
            assertThat(upload?.uploadStatus).isEqualTo(UploadStatus.WAITING)
            assertThat(upload?.nextRetryAt).isNull()
            assertThat(upload?.lastFailureAt).isNull()

            migratedDb.uploadDao().scheduleRetry("u-11", 1700000010000L, 1700000130000L, "Temporary 503")
            val retried = migratedDb.uploadDao().getUploadByIdSync("u-11")
            assertThat(retried?.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
            assertThat(retried?.retryCount).isEqualTo(1)
            assertThat(retried?.lastFailureAt).isEqualTo(1700000010000L)
            assertThat(retried?.nextRetryAt).isEqualTo(1700000130000L)
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun `Room UploadDao skips future RETRY_PENDING, resets stuck UPLOADING to WAITING, and survives DB reopen`() = runTest {
        val db1 = Room.databaseBuilder(context, CallVaultDatabase::class.java, dbFile.absolutePath)
            .addMigrations(
                CallVaultDatabase.MIGRATION_1_2,
                CallVaultDatabase.MIGRATION_2_3,
                CallVaultDatabase.MIGRATION_3_4,
                CallVaultDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        try {
            val recDao = db1.recordingDao()
            val upDao = db1.uploadDao()

            val r1 = recDao.insert(
                RecordingEntity(
                    originalFilename = "older_retry.m4a",
                    localFileReference = "content://audio/1",
                    fileSize = 1000L,
                    fileFormat = "m4a",
                    detectedTimestamp = 1_000L,
                    fileStatus = FileStatus.READY,
                    sourceType = SourceType.MEDIASTORE,
                    sourceKey = "k1"
                )
            )
            val r2 = recDao.insert(
                RecordingEntity(
                    originalFilename = "newer_waiting.m4a",
                    localFileReference = "content://audio/2",
                    fileSize = 1000L,
                    fileFormat = "m4a",
                    detectedTimestamp = 2_000L,
                    fileStatus = FileStatus.READY,
                    sourceType = SourceType.MEDIASTORE,
                    sourceKey = "k2"
                )
            )
            val r3 = recDao.insert(
                RecordingEntity(
                    originalFilename = "stuck.m4a",
                    localFileReference = "content://audio/3",
                    fileSize = 1000L,
                    fileFormat = "m4a",
                    detectedTimestamp = 3_000L,
                    fileStatus = FileStatus.READY,
                    sourceType = SourceType.MEDIASTORE,
                    sourceKey = "k3"
                )
            )

            upDao.insert(
                UploadEntity(
                    uploadId = "u-retry-future",
                    recordingId = r1,
                    uploadStatus = UploadStatus.RETRY_PENDING,
                    retryCount = 1,
                    lastFailureAt = 10_000L,
                    nextRetryAt = 130_000L,
                    errorMessage = "Server 500"
                )
            )
            upDao.insert(
                UploadEntity(
                    uploadId = "u-waiting",
                    recordingId = r2,
                    uploadStatus = UploadStatus.WAITING
                )
            )
            upDao.insert(
                UploadEntity(
                    uploadId = "u-stuck",
                    recordingId = r3,
                    uploadStatus = UploadStatus.UPLOADING,
                    uploadStartedAt = 10_000L,
                    retryCount = 1
                )
            )

            // At now = 50_000 (< 130_000), u-retry-future must be skipped in favor of u-waiting
            assertThat(upDao.getNextPendingUpload(50_000L)?.uploadId).isEqualTo("u-waiting")
            assertThat(upDao.getDuePendingUploadsCount(50_000L)).isEqualTo(1)
            assertThat(upDao.getMinNextRetryAt()).isEqualTo(130_000L)

            // At now = 130_000, u-retry-future is due, but never-attempted u-waiting (retryCount=0) takes priority
            assertThat(upDao.getNextPendingUpload(130_000L)?.uploadId).isEqualTo("u-waiting")
            // Excluding u-waiting reveals due u-retry-future
            assertThat(upDao.getNextPendingUploadExcluding(130_000L, listOf("u-waiting"))?.uploadId)
                .isEqualTo("u-retry-future")

            // Stuck UPLOADING reset returns it to WAITING without burning a retry slot
            val resetCount = upDao.resetStuckUploads(cutoffTimestamp = 20_000L)
            assertThat(resetCount).isEqualTo(1)
            val stuckAfter = upDao.getUploadByIdSync("u-stuck")
            assertThat(stuckAfter?.uploadStatus).isEqualTo(UploadStatus.WAITING)
            assertThat(stuckAfter?.retryCount).isEqualTo(1)
            assertThat(stuckAfter?.nextRetryAt).isNull()
        } finally {
            db1.close()
        }

        // Reopen database (simulating process/device restart) -> retry schedule timestamps remain intact
        val db2 = Room.databaseBuilder(context, CallVaultDatabase::class.java, dbFile.absolutePath)
            .addMigrations(
                CallVaultDatabase.MIGRATION_1_2,
                CallVaultDatabase.MIGRATION_2_3,
                CallVaultDatabase.MIGRATION_3_4,
                CallVaultDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()
        try {
            val persisted = db2.uploadDao().getUploadByIdSync("u-retry-future")
            assertThat(persisted?.uploadStatus).isEqualTo(UploadStatus.RETRY_PENDING)
            assertThat(persisted?.nextRetryAt).isEqualTo(130_000L)
            assertThat(persisted?.lastFailureAt).isEqualTo(10_000L)
            assertThat(db2.uploadDao().getMinNextRetryAt()).isEqualTo(130_000L)
        } finally {
            db2.close()
        }
    }

    @Test
    fun `migration 3 to 4 creates pipeline_events table with indexes and preserves existing rows`() = runTest {
        val v3Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `recordings` (
                                `recordingId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `originalFilename` TEXT NOT NULL,
                                `localFileReference` TEXT NOT NULL,
                                `fileSize` INTEGER NOT NULL,
                                `fileFormat` TEXT NOT NULL,
                                `detectedTimestamp` INTEGER NOT NULL,
                                `fileStatus` TEXT NOT NULL,
                                `checksum` TEXT,
                                `sourceType` TEXT NOT NULL,
                                `sourceKey` TEXT NOT NULL,
                                `fileModifiedAt` INTEGER,
                                `detectedAt` INTEGER,
                                `readyAt` INTEGER
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recordings_sourceKey` ON `recordings` (`sourceKey`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_recordings_detectedTimestamp` ON `recordings` (`detectedTimestamp`)")

                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `uploads` (
                                `uploadId` TEXT NOT NULL,
                                `recordingId` INTEGER NOT NULL,
                                `googleDriveFileId` TEXT,
                                `uploadStatus` TEXT NOT NULL,
                                `uploadStartedAt` INTEGER,
                                `uploadCompletedAt` INTEGER,
                                `retryCount` INTEGER NOT NULL,
                                `errorMessage` TEXT,
                                `resumableSessionUri` TEXT,
                                `bytesUploaded` INTEGER NOT NULL,
                                `uploadEnqueuedAt` INTEGER,
                                `tokenReadyAt` INTEGER,
                                `folderReadyAt` INTEGER,
                                `nextRetryAt` INTEGER,
                                `lastFailureAt` INTEGER,
                                PRIMARY KEY(`uploadId`),
                                FOREIGN KEY(`recordingId`) REFERENCES `recordings`(`recordingId`) ON UPDATE NO ACTION ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_uploads_recordingId` ON `uploads` (`recordingId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_uploads_uploadStatus` ON `uploads` (`uploadStatus`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_uploads_uploadCompletedAt` ON `uploads` (`uploadCompletedAt`)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )

        v3Helper.writableDatabase.use { v3Db ->
            v3Db.execSQL(
                """
                INSERT INTO recordings (recordingId, originalFilename, localFileReference, fileSize, fileFormat, detectedTimestamp, fileStatus, checksum, sourceType, sourceKey)
                VALUES (21, 'v3_call.m4a', 'content://audio/21', 3072, 'm4a', 1700000000000, 'READY', 'chk21', 'MEDIASTORE', 'ms_21')
                """.trimIndent()
            )
            v3Db.execSQL(
                """
                INSERT INTO uploads (uploadId, recordingId, uploadStatus, retryCount, bytesUploaded)
                VALUES ('u-21', 21, 'WAITING', 0, 0)
                """.trimIndent()
            )
        }
        v3Helper.close()

        val migratedDb = Room.databaseBuilder(context, CallVaultDatabase::class.java, dbFile.absolutePath)
            .addMigrations(
                CallVaultDatabase.MIGRATION_1_2,
                CallVaultDatabase.MIGRATION_2_3,
                CallVaultDatabase.MIGRATION_3_4,
                CallVaultDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        try {
            assertThat(migratedDb.recordingDao().getRecordingByIdDirect(21L)?.originalFilename).isEqualTo("v3_call.m4a")
            assertThat(migratedDb.uploadDao().getUploadByIdSync("u-21")?.uploadStatus).isEqualTo(UploadStatus.WAITING)

            migratedDb.pipelineEventDao().insert(
                com.callvault.app.data.local.entity.PipelineEventEntity(
                    recordingId = 21L,
                    timestamp = 1700000001000L,
                    stage = "QUEUE",
                    result = "OK",
                    reasonCode = "UPLOAD_QUEUED",
                    details = "source=test"
                )
            )
            val events = migratedDb.pipelineEventDao().getEventsForRecordingChronological(21L)
            assertThat(events).hasSize(1)
            assertThat(events.first().reasonCode).isEqualTo("UPLOAD_QUEUED")
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun `migration 4 to 5 creates pending_seen table, adds stabilizing tracking columns, and preserves existing rows`() = runTest {
        val v4Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `recordings` (
                                `recordingId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `originalFilename` TEXT NOT NULL,
                                `localFileReference` TEXT NOT NULL,
                                `fileSize` INTEGER NOT NULL,
                                `fileFormat` TEXT NOT NULL,
                                `detectedTimestamp` INTEGER NOT NULL,
                                `fileStatus` TEXT NOT NULL,
                                `checksum` TEXT,
                                `sourceType` TEXT NOT NULL,
                                `sourceKey` TEXT NOT NULL,
                                `fileModifiedAt` INTEGER,
                                `detectedAt` INTEGER,
                                `readyAt` INTEGER
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recordings_sourceKey` ON `recordings` (`sourceKey`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_recordings_detectedTimestamp` ON `recordings` (`detectedTimestamp`)")

                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `uploads` (
                                `uploadId` TEXT NOT NULL,
                                `recordingId` INTEGER NOT NULL,
                                `googleDriveFileId` TEXT,
                                `uploadStatus` TEXT NOT NULL,
                                `uploadStartedAt` INTEGER,
                                `uploadCompletedAt` INTEGER,
                                `retryCount` INTEGER NOT NULL,
                                `errorMessage` TEXT,
                                `resumableSessionUri` TEXT,
                                `bytesUploaded` INTEGER NOT NULL,
                                `uploadEnqueuedAt` INTEGER,
                                `tokenReadyAt` INTEGER,
                                `folderReadyAt` INTEGER,
                                `nextRetryAt` INTEGER,
                                `lastFailureAt` INTEGER,
                                PRIMARY KEY(`uploadId`),
                                FOREIGN KEY(`recordingId`) REFERENCES `recordings`(`recordingId`) ON UPDATE NO ACTION ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_uploads_recordingId` ON `uploads` (`recordingId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_uploads_uploadStatus` ON `uploads` (`uploadStatus`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_uploads_uploadCompletedAt` ON `uploads` (`uploadCompletedAt`)")

                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `pipeline_events` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `recordingId` INTEGER,
                                `timestamp` INTEGER NOT NULL,
                                `stage` TEXT NOT NULL,
                                `result` TEXT NOT NULL,
                                `reasonCode` TEXT NOT NULL,
                                `details` TEXT
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_pipeline_events_recordingId` ON `pipeline_events` (`recordingId`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_pipeline_events_timestamp` ON `pipeline_events` (`timestamp`)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_pipeline_events_reasonCode` ON `pipeline_events` (`reasonCode`)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )

        v4Helper.writableDatabase.use { v4Db ->
            v4Db.execSQL(
                """
                INSERT INTO recordings (recordingId, originalFilename, localFileReference, fileSize, fileFormat, detectedTimestamp, fileStatus, checksum, sourceType, sourceKey)
                VALUES (41, 'v4_call.m4a', 'content://audio/41', 4096, 'm4a', 1700000000000, 'READY', 'chk41', 'MEDIASTORE', 'ms_41')
                """.trimIndent()
            )
            v4Db.execSQL(
                """
                INSERT INTO recordings (recordingId, originalFilename, localFileReference, fileSize, fileFormat, detectedTimestamp, fileStatus, checksum, sourceType, sourceKey)
                VALUES (42, 'v4_orphan_ready.m4a', 'content://audio/42', 4096, 'm4a', 1700000001000, 'READY', 'chk42', 'MEDIASTORE', 'ms_42')
                """.trimIndent()
            )
            v4Db.execSQL(
                """
                INSERT INTO uploads (uploadId, recordingId, uploadStatus, retryCount, bytesUploaded)
                VALUES ('u-41', 41, 'WAITING', 0, 0)
                """.trimIndent()
            )
        }
        v4Helper.close()

        val migratedDb = Room.databaseBuilder(context, CallVaultDatabase::class.java, dbFile.absolutePath)
            .addMigrations(
                CallVaultDatabase.MIGRATION_1_2,
                CallVaultDatabase.MIGRATION_2_3,
                CallVaultDatabase.MIGRATION_3_4,
                CallVaultDatabase.MIGRATION_4_5
            )
            .allowMainThreadQueries()
            .build()

        try {
            val rec41 = migratedDb.recordingDao().getRecordingByIdDirect(41L)
            assertThat(rec41?.originalFilename).isEqualTo("v4_call.m4a")
            assertThat(rec41?.lastChangedAt).isNull()
            assertThat(rec41?.unchangedAttemptCount).isEqualTo(0)

            assertThat(migratedDb.recordingDao().getAllSourceKeys()).containsExactly("ms_41", "ms_42")
            val orphans = migratedDb.recordingDao().getReadyRecordingsWithoutUpload()
            assertThat(orphans.map { it.recordingId }).containsExactly(42L)

            migratedDb.pendingSeenDao().upsert(
                com.callvault.app.data.local.entity.PendingSeenEntity(
                    mediaId = 999L,
                    firstSeenAt = 1_700_000_005_000L,
                    lastSeenAt = 1_700_000_005_000L
                )
            )
            assertThat(migratedDb.pendingSeenDao().getAllMediaIds()).containsExactly(999L)
            migratedDb.pendingSeenDao().deleteByMediaId(999L)
            assertThat(migratedDb.pendingSeenDao().getAllMediaIds()).isEmpty()
        } finally {
            migratedDb.close()
        }
    }
}
