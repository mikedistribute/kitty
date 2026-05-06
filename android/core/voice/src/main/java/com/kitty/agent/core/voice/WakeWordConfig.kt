package com.kitty.agent.core.voice

data class WakeWordConfig(
    val openWakeWordAssetPath: String = "hi_kitty.onnx",
    val melspectrogramAssetPath: String = "melspectrogram.onnx",
    val embeddingAssetPath: String = "embedding_model.onnx",
    val wakePhrases: List<String> = listOf("hi kitty", "hey kitty"),
    val threshold: Float = 0.04f,
    val debounceMs: Long = 1_500L,
)
