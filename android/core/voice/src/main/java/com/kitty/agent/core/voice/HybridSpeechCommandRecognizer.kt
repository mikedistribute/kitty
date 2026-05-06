package com.kitty.agent.core.voice

import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class HybridSpeechCommandRecognizer @Inject constructor(
    private val config: SpeechToTextConfig,
    private val assemblyAIRecognizer: AssemblyAIStreamingSpeechCommandRecognizer,
    private val androidRecognizer: AndroidSpeechCommandRecognizer,
) : SpeechCommandRecognizer {
    override suspend fun listenOnce(onPartialResult: (String) -> Unit): String {
        if (config.enabled) {
            val cloudResult = assemblyAIRecognizer.listenOnce(onPartialResult).trim()
            if (cloudResult.isNotBlank()) return cloudResult
        }
        return androidRecognizer.listenOnce(onPartialResult).trim()
    }
}
