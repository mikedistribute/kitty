package com.kitty.agent.core.voice

data class TextToSpeechConfig(
    val kittyWorkerBaseUrl: String,
    val voiceId: String = "",
    val modelId: String = "eleven_flash_v2_5",
    val enabled: Boolean = kittyWorkerBaseUrl.isNotBlank(),
)
