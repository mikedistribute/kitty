package com.kitty.agent.core.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class ElevenLabsTextToSpeechClient @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val config: TextToSpeechConfig,
) : TextToSpeechClient {
    private val client = OkHttpClient.Builder()
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private val activePlayer = AtomicReference<MediaPlayer?>(null)
    private val activeFile = AtomicReference<File?>(null)

    @Volatile private var systemTts: TextToSpeech? = null
    @Volatile private var systemTtsReady: CompletableDeferred<Boolean>? = null

    override suspend fun speak(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        stop()

        val audioFile = if (config.enabled) {
            withContext(Dispatchers.IO) { fetchToTempFile(trimmed) }
        } else {
            Log.w(TAG, "ElevenLabs disabled: KITTY_CLAUDE_PROXY_BASE_URL is blank; using system TTS.")
            null
        }

        if (audioFile != null && playFile(audioFile)) return

        Log.i(TAG, "Falling back to Android system TTS.")
        speakWithSystemTts(trimmed)
    }

    override fun stop() {
        val player = activePlayer.getAndSet(null)
        runCatching { player?.stop() }
        runCatching { player?.release() }
        activeFile.getAndSet(null)?.delete()
        runCatching { systemTts?.stop() }
    }

    private fun fetchToTempFile(text: String): File? {
        val endpoint = "${config.kittyWorkerBaseUrl.trimEnd('/')}/v1/tts/elevenlabs"
        val payload = JSONObject().apply {
            put("text", text)
            if (config.voiceId.isNotBlank()) put("voiceId", config.voiceId)
            put("modelId", config.modelId)
        }.toString()

        Log.d(TAG, "POST $endpoint chars=${text.length}")
        val request = Request.Builder()
            .url(endpoint)
            .post(payload.toRequestBody(JSON_TYPE))
            .header("X-Kitty-Platform", "android")
            .build()

        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e(TAG, "TTS request failed: status=${response.code}")
                    return null
                }
                val body = response.body ?: return null
                val temp = File.createTempFile("kitty_tts_", ".mp3", context.cacheDir)
                temp.outputStream().use { out -> body.byteStream().copyTo(out) }
                temp
            }
        }.onFailure { Log.e(TAG, "TTS request error", it) }.getOrNull()
    }

    /** Plays [file]; returns true when playback started, false on any failure (caller falls back). */
    private suspend fun playFile(file: File): Boolean =
        suspendCancellableCoroutine { continuation ->
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
            }
            activePlayer.set(player)
            activeFile.set(file)

            var resumed = false
            fun resumeOnce(value: Boolean) {
                if (!resumed) {
                    resumed = true
                    continuation.resume(value)
                }
            }

            player.setOnPreparedListener {
                runCatching { it.start() }
                    .onSuccess {
                        Log.i(TAG, "ElevenLabs playback started bytes=${file.length()}")
                        resumeOnce(true)
                    }
                    .onFailure { error ->
                        Log.e(TAG, "ElevenLabs playback start failed", error)
                        cleanup(file)
                        resumeOnce(false)
                    }
            }
            player.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "ElevenLabs MediaPlayer error what=$what extra=$extra")
                cleanup(file)
                resumeOnce(false)
                true
            }
            player.setOnCompletionListener {
                Log.d(TAG, "ElevenLabs playback completed")
                cleanup(file)
            }

            continuation.invokeOnCancellation { cleanup(file) }

            runCatching {
                player.setDataSource(file.absolutePath)
                player.prepareAsync()
            }.onFailure { error ->
                Log.e(TAG, "ElevenLabs prepare failed", error)
                cleanup(file)
                resumeOnce(false)
            }
        }

    private suspend fun speakWithSystemTts(text: String) {
        val engine = ensureSystemTts()
        if (engine == null) {
            Log.w(TAG, "System TTS unavailable; nothing spoken.")
            return
        }

        suspendCancellableCoroutine<Unit> { continuation ->
            val utteranceId = UUID.randomUUID().toString()
            var resumed = false
            fun resumeOnce() {
                if (!resumed) {
                    resumed = true
                    continuation.resume(Unit)
                }
            }

            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) {
                    if (id == utteranceId) resumeOnce()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId) {
                        Log.e(TAG, "System TTS error for utterance $id")
                        resumeOnce()
                    }
                }

                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId) {
                        Log.e(TAG, "System TTS error code=$errorCode for utterance $id")
                        resumeOnce()
                    }
                }
            })

            val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (result == TextToSpeech.ERROR) {
                Log.e(TAG, "System TTS speak() returned ERROR.")
                resumeOnce()
            }
            continuation.invokeOnCancellation { runCatching { engine.stop() } }
        }
    }

    private suspend fun ensureSystemTts(): TextToSpeech? {
        systemTts?.let { existing ->
            if (systemTtsReady?.await() == true) return existing
            return null
        }
        val ready = CompletableDeferred<Boolean>()
        systemTtsReady = ready
        val engine = TextToSpeech(context) { status ->
            ready.complete(status == TextToSpeech.SUCCESS)
        }
        systemTts = engine
        val ok = ready.await()
        if (!ok) {
            Log.e(TAG, "System TTS init failed.")
            return null
        }
        runCatching { engine.language = Locale.getDefault() }
        return engine
    }

    private fun cleanup(file: File) {
        val current = activePlayer.getAndSet(null)
        runCatching { current?.stop() }
        runCatching { current?.release() }
        if (activeFile.compareAndSet(file, null)) file.delete()
    }

    private companion object {
        const val TAG = "Kitty.TTS"
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
