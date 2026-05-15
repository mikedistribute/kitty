package com.kitty.agent.core.voice

interface WakeWordDetector {
    fun start(onWakeWord: () -> Unit)
    fun stop()
    suspend fun stopAndJoin()
}
