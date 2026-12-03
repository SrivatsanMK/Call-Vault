package com.callvault.app.di

import com.callvault.app.data.auth.GoogleAuthManagerImpl
import com.callvault.app.domain.auth.GoogleAuthManager
import com.callvault.app.domain.auth.GoogleClientConfigProvider
import com.callvault.app.domain.auth.GoogleClientConfigProviderImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AuthModule {

    @Binds
    @Singleton
    abstract fun bindGoogleAuthManager(
        impl: GoogleAuthManagerImpl
    ): GoogleAuthManager

    @Binds
    @Singleton
    abstract fun bindGoogleClientConfigProvider(
        impl: GoogleClientConfigProviderImpl
    ): GoogleClientConfigProvider
}
