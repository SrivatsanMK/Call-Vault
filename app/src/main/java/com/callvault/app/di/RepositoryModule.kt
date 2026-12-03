package com.callvault.app.di

import com.callvault.app.data.drive.DriveRepositoryImpl
import com.callvault.app.data.repository.BackgroundActivityRepositoryImpl
import com.callvault.app.data.repository.PipelineDiagnosticsRepository
import com.callvault.app.data.repository.RecordingRepositoryImpl
import com.callvault.app.data.repository.SettingsRepositoryImpl
import com.callvault.app.data.repository.UploadRepositoryImpl
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.DriveRepository
import com.callvault.app.domain.repository.RecordingRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.repository.UploadRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindDriveRepository(
        impl: DriveRepositoryImpl
    ): DriveRepository

    @Binds
    @Singleton
    abstract fun bindRecordingRepository(
        impl: RecordingRepositoryImpl
    ): RecordingRepository

    @Binds
    @Singleton
    abstract fun bindUploadRepository(
        impl: UploadRepositoryImpl
    ): UploadRepository

    @Binds
    @Singleton
    abstract fun bindSettingsRepository(
        impl: SettingsRepositoryImpl
    ): SettingsRepository

    @Binds
    @Singleton
    abstract fun bindBackgroundActivityRepository(
        impl: BackgroundActivityRepositoryImpl
    ): BackgroundActivityRepository

    @Binds
    @Singleton
    abstract fun bindPipelineEventLogger(
        impl: PipelineDiagnosticsRepository
    ): PipelineEventLogger
}
