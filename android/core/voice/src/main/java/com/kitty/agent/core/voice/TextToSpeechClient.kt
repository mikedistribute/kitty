package com.kitty.agent.core.voice

interface TextToSpeechClient {
    /** Speak [text]. Returns when playback has actually started. */
    suspend fun speak(text: String)

    /** Stop any in-progress playback immediately. Safe to call when nothing is playing. */
    fun stop()
}
