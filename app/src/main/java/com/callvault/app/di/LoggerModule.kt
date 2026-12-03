package com.callvault.app.di

import com.callvault.app.util.RedactingLogger
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object LoggerModule {

    @Provides
    @Singleton
    fun provideRedactingLogger(): RedactingLogger = RedactingLogger
}
