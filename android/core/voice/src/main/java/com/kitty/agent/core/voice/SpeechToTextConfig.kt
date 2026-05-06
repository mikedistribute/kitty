package com.kitty.agent.core.voice

data class SpeechToTextConfig(
    val kittyWorkerBaseUrl: String,
    val assemblyAiStreamingUrl: String = "wss://streaming.assemblyai.com/v3/ws",
    val assemblyAiSpeechModel: String = "universal-streaming-english",
    val enabled: Boolean = kittyWorkerBaseUrl.isNotBlank(),
)
