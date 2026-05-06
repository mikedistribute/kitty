package com.kitty.agent.app.di

import com.kitty.agent.BuildConfig
import com.kitty.agent.core.analytics.AnalyticsConfig
import com.kitty.agent.core.network.ClaudeProxyConfig
import com.kitty.agent.core.voice.SpeechToTextConfig
import com.kitty.agent.core.voice.WakeWordConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppConfigModule {
    @Provides
    @Singleton
    fun provideClaudeProxyConfig(): ClaudeProxyConfig {
        return ClaudeProxyConfig(
            baseUrl = BuildConfig.KITTY_CLAUDE_PROXY_BASE_URL,
        )
    }

    @Provides
    @Singleton
    fun provideAnalyticsConfig(): AnalyticsConfig {
        return AnalyticsConfig(
            apiKey = BuildConfig.KITTY_POSTHOG_API_KEY,
            host = BuildConfig.KITTY_POSTHOG_HOST,
            enabled = BuildConfig.KITTY_POSTHOG_API_KEY.isNotBlank(),
        )
    }

    @Provides
    @Singleton
    fun provideWakeWordConfig(): WakeWordConfig {
        return WakeWordConfig(
            openWakeWordAssetPath = BuildConfig.KITTY_OPENWAKEWORD_ASSET,
            melspectrogramAssetPath = "melspectrogram.tflite",
            embeddingAssetPath = "embedding_model.tflite",
            wakePhrases = listOf("hey jarvis", "jarvis"),
        )
    }

    @Provides
    @Singleton
    fun provideSpeechToTextConfig(): SpeechToTextConfig {
        return SpeechToTextConfig(
            kittyWorkerBaseUrl = BuildConfig.KITTY_CLAUDE_PROXY_BASE_URL,
        )
    }
}
