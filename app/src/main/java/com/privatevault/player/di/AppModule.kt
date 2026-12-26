package com.privatevault.player.di

import com.privatevault.player.crypto.Pbkdf2PinKdf
import com.privatevault.player.crypto.PinKdf
import com.privatevault.player.storage.EncryptedLockoutStore
import com.privatevault.player.storage.LockoutStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun providePinKdf(): PinKdf = Pbkdf2PinKdf()

    @Provides
    @Singleton
    fun provideLockoutStore(implementation: EncryptedLockoutStore): LockoutStore = implementation
}
