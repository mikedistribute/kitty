package com.kitty.agent.core.overlay

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object OverlayModule {
    @Provides
    @Singleton
    fun provideKeyguardBypass(@ApplicationContext context: Context): KeyguardBypass {
        return KeyguardBypass(context)
    }
}
