package com.callvault.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.callvault.app.data.local.converter.Converters
import com.callvault.app.data.local.dao.PendingSeenDao
import com.callvault.app.data.local.dao.PipelineEventDao
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.data.local.entity.PendingSeenEntity
import com.callvault.app.data.local.entity.PipelineEventEntity
import com.callvault.app.data.local.entity.RecordingEntity
import com.callvault.app.data.local.entity.UploadEntity

@Database(
    entities = [
        RecordingEntity::class,
        UploadEntity::class,
        PipelineEventEntity::class,
        PendingSeenEntity::class
    ],
    version = 5,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class CallVaultDatabase : RoomDatabase() {

    abstract fun recordingDao(): RecordingDao
    abstract fun uploadDao(): UploadDao
    abstract fun pipelineEventDao(): PipelineEventDao
    abstract fun pendingSeenDao(): PendingSeenDao

    companion object {
        const val DATABASE_NAME = "callvault.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE recordings ADD COLUMN fileModifiedAt INTEGER")
                db.execSQL("ALTER TABLE recordings ADD COLUMN detectedAt INTEGER")
                db.execSQL("ALTER TABLE recordings ADD COLUMN readyAt INTEGER")
                db.execSQL("ALTER TABLE uploads ADD COLUMN uploadEnqueuedAt INTEGER")
                db.execSQL("ALTER TABLE uploads ADD COLUMN tokenReadyAt INTEGER")
                db.execSQL("ALTER TABLE uploads ADD COLUMN folderReadyAt INTEGER")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE uploads ADD COLUMN nextRetryAt INTEGER")
                db.execSQL("ALTER TABLE uploads ADD COLUMN lastFailureAt INTEGER")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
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
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE recordings ADD COLUMN lastChangedAt INTEGER")
                db.execSQL("ALTER TABLE recordings ADD COLUMN unchangedAttemptCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pending_seen` (
                        `mediaId` INTEGER NOT NULL,
                        `firstSeenAt` INTEGER NOT NULL,
                        `lastSeenAt` INTEGER NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        PRIMARY KEY(`mediaId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_seen_lastSeenAt` ON `pending_seen` (`lastSeenAt`)")
            }
        }
    }
}
