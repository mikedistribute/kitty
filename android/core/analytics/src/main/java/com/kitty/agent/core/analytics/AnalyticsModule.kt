package com.kitty.agent.core.analytics

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AnalyticsModule {
    @Provides
    @Singleton
    fun provideAnalytics(
        @ApplicationContext context: Context,
        config: AnalyticsConfig,
    ): Analytics {
        return if (config.enabled && config.apiKey.isNotBlank()) {
            PostHogAnalytics(context, config)
        } else {
            NoOpAnalytics
        }
    }
}
