package com.kitty.agent.core.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class AndroidSpeechCommandRecognizer @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : SpeechCommandRecognizer {
    override suspend fun listenOnce(onPartialResult: (String) -> Unit): String = suspendCancellableCoroutine { continuation ->
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                Log.w(TAG, "Android SpeechRecognizer is not available on this device.")
                continuation.resume("")
                return@post
            }

            Log.i(TAG, "Starting Android SpeechRecognizer fallback.")
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            var hasCompleted = false

            fun complete(value: String) {
                if (hasCompleted) return
                hasCompleted = true
                recognizer.destroy()
                if (continuation.isActive) {
                    continuation.resume(value)
                }
            }

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    if (text.isNotBlank()) {
                        Log.d(TAG, "Android SpeechRecognizer partial length=${text.length}.")
                        onPartialResult(text)
                    }
                }

                override fun onError(error: Int) {
                    Log.w(TAG, "Android SpeechRecognizer error=$error.")
                    complete("")
                }

                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    Log.i(TAG, "Android SpeechRecognizer final length=${text.length}.")
                    complete(text)
                }
            })

            continuation.invokeOnCancellation {
                mainHandler.post {
                    runCatching { recognizer.cancel() }
                    recognizer.destroy()
                }
            }

            onPartialResult("Listening...")
            recognizer.startListening(commandIntent())
        }
    }

    private fun commandIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 700L)
        }
    }

    private companion object {
        private const val TAG = "Kitty.STT"
    }
}
