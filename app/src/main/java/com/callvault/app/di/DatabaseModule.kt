package com.callvault.app.di

import android.content.Context
import androidx.room.Room
import com.callvault.app.data.local.CallVaultDatabase
import com.callvault.app.data.local.dao.PendingSeenDao
import com.callvault.app.data.local.dao.PipelineEventDao
import com.callvault.app.data.local.dao.RecordingDao
import com.callvault.app.data.local.dao.UploadDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideCallVaultDatabase(
        @ApplicationContext context: Context
    ): CallVaultDatabase {
        return Room.databaseBuilder(
            context,
            CallVaultDatabase::class.java,
            CallVaultDatabase.DATABASE_NAME
        )
            .addMigrations(
                CallVaultDatabase.MIGRATION_1_2,
                CallVaultDatabase.MIGRATION_2_3,
                CallVaultDatabase.MIGRATION_3_4,
                CallVaultDatabase.MIGRATION_4_5
            )
            .build()
    }

    @Provides
    @Singleton
    fun provideRecordingDao(database: CallVaultDatabase): RecordingDao {
        return database.recordingDao()
    }

    @Provides
    @Singleton
    fun provideUploadDao(database: CallVaultDatabase): UploadDao {
        return database.uploadDao()
    }

    @Provides
    @Singleton
    fun providePipelineEventDao(database: CallVaultDatabase): PipelineEventDao {
        return database.pipelineEventDao()
    }

    @Provides
    @Singleton
    fun providePendingSeenDao(database: CallVaultDatabase): PendingSeenDao {
        return database.pendingSeenDao()
    }
}
