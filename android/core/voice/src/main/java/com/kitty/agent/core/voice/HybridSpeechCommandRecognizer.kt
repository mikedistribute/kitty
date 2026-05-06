package com.kitty.agent.core.voice

import android.util.Log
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
            Log.i(TAG, "AssemblyAI STT enabled; trying worker-backed streaming recognizer.")
            val cloudResult = assemblyAIRecognizer.listenOnce(onPartialResult).trim()
            if (cloudResult.isNotBlank()) {
                Log.i(TAG, "AssemblyAI STT produced transcript length=${cloudResult.length}.")
                return cloudResult
            }
            Log.w(TAG, "AssemblyAI STT returned no transcript; falling back to Android SpeechRecognizer.")
        } else {
            Log.w(TAG, "AssemblyAI STT disabled because KITTY_CLAUDE_PROXY_BASE_URL is blank; using Android SpeechRecognizer.")
        }
        val androidResult = androidRecognizer.listenOnce(onPartialResult).trim()
        Log.i(TAG, "Android SpeechRecognizer result length=${androidResult.length}.")
        return androidResult
    }

    private companion object {
        private const val TAG = "Kitty.STT"
    }
}
