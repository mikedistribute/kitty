package com.kitty.agent.core.voice

interface SpeechCommandRecognizer {
    suspend fun listenOnce(onPartialResult: (String) -> Unit = {}): String
}
