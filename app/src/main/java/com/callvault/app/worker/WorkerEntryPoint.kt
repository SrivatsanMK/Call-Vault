package com.callvault.app.worker

import com.callvault.app.data.local.dao.UploadDao
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.diagnostics.PipelineEventLogger
import com.callvault.app.domain.repository.BackgroundActivityRepository
import com.callvault.app.domain.repository.SettingsRepository
import com.callvault.app.domain.scanner.RecordingScanner
import com.callvault.app.domain.scanner.StabilityChecker
import com.callvault.app.util.NotificationHelper
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WorkerEntryPoint {
    fun recordingScanner(): RecordingScanner
    fun stabilityChecker(): StabilityChecker
    fun notificationHelper(): NotificationHelper
    // Bug-6: needed by ContentUriTriggerWorker to check backup/folder state
    fun settingsRepository(): SettingsRepository
    fun googleAuthManager(): GoogleAuthManager
    fun uploadDao(): UploadDao
    fun backgroundActivityRepository(): BackgroundActivityRepository
    fun retryScheduler(): RetryScheduler
    fun pipelineEventLogger(): PipelineEventLogger
    fun uploadWatchdog(): com.callvault.app.domain.usecase.UploadWatchdog
    fun pendingTooLongDetector(): com.callvault.app.domain.usecase.PendingTooLongDetector
}
