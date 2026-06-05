package com.kitty.agent.app.di

import com.kitty.agent.BuildConfig
import com.kitty.agent.core.agent.RealtimeVoiceConfig
import com.kitty.agent.core.analytics.AnalyticsConfig
import com.kitty.agent.core.network.ClaudeProxyConfig
import com.kitty.agent.core.voice.TextToSpeechConfig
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
            melspectrogramAssetPath = "melspectrogram.onnx",
            embeddingAssetPath = "embedding_model.onnx",
            wakePhrases = listOf("hi kitty", "hey kitty"),
        )
    }

    @Provides
    @Singleton
    fun provideRealtimeVoiceConfig(): RealtimeVoiceConfig {
        return RealtimeVoiceConfig(
            kittyWorkerBaseUrl = BuildConfig.KITTY_CLAUDE_PROXY_BASE_URL,
            model = BuildConfig.KITTY_REALTIME_MODEL,
            voice = BuildConfig.KITTY_REALTIME_VOICE,
            enabled = BuildConfig.KITTY_REALTIME_ENABLED &&
                BuildConfig.KITTY_CLAUDE_PROXY_BASE_URL.isNotBlank(),
        )
    }

    @Provides
    @Singleton
    fun provideTextToSpeechConfig(): TextToSpeechConfig {
        return TextToSpeechConfig(
            kittyWorkerBaseUrl = BuildConfig.KITTY_CLAUDE_PROXY_BASE_URL,
            voiceId = BuildConfig.KITTY_ELEVENLABS_VOICE_ID,
            modelId = BuildConfig.KITTY_ELEVENLABS_MODEL_ID,
        )
    }
}
