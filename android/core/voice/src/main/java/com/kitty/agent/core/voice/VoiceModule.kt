package com.kitty.agent.core.voice

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class VoiceModule {
    @Binds
    @Singleton
    abstract fun bindWakeWordDetector(
        detector: OpenWakeWordTfliteWakeWordDetector,
    ): WakeWordDetector

    @Binds
    @Singleton
    abstract fun bindSpeechCommandRecognizer(
        recognizer: HybridSpeechCommandRecognizer,
    ): SpeechCommandRecognizer
}
