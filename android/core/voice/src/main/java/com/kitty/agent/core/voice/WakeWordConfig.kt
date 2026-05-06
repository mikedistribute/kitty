package com.kitty.agent.core.voice

data class WakeWordConfig(
    val openWakeWordAssetPath: String = "hey_jarvis_v0.1.tflite",
    val melspectrogramAssetPath: String = "melspectrogram.tflite",
    val embeddingAssetPath: String = "embedding_model.tflite",
    val wakePhrases: List<String> = listOf("hey jarvis", "jarvis"),
    val threshold: Float = 0.6f,
    val debounceMs: Long = 1_500L,
)
