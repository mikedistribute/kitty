package com.kitty.agent.core.voice

data class WakeWordConfig(
    val openWakeWordAssetPath: String = "hey_jarvis_v0.1.onnx",
    val melspectrogramAssetPath: String = "melspectrogram.onnx",
    val embeddingAssetPath: String = "embedding_model.onnx",
    val wakePhrases: List<String> = listOf("hey jarvis", "jarvis"),
    val threshold: Float = 0.04f,
    val debounceMs: Long = 1_500L,
)
