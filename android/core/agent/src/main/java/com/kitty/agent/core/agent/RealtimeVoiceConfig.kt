package com.kitty.agent.core.agent

data class RealtimeVoiceConfig(
    val kittyWorkerBaseUrl: String,
    val model: String = "gpt-realtime-2",
    val voice: String = "",
    val enabled: Boolean = kittyWorkerBaseUrl.isNotBlank(),
)
