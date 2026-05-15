package com.kitty.agent.core.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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

    override suspend fun speak(text: String) {
        if (!config.enabled) {
            Log.w(TAG, "TTS disabled: KITTY_CLAUDE_PROXY_BASE_URL is blank.")
            return
        }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        stop()

        val audioFile = withContext(Dispatchers.IO) { fetchToTempFile(trimmed) } ?: return
        playFile(audioFile)
    }

    override fun stop() {
        val player = activePlayer.getAndSet(null)
        runCatching { player?.stop() }
        runCatching { player?.release() }
        activeFile.getAndSet(null)?.delete()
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

    private suspend fun playFile(file: File) {
        suspendCancellableCoroutine<Unit> { continuation ->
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
            fun resumeOnce(block: () -> Unit) {
                if (!resumed) {
                    resumed = true
                    block()
                }
            }

            player.setOnPreparedListener {
                runCatching { it.start() }
                    .onSuccess {
                        Log.i(TAG, "TTS playback started bytes=${file.length()}")
                        resumeOnce { continuation.resume(Unit) }
                    }
                    .onFailure { error ->
                        Log.e(TAG, "TTS playback start failed", error)
                        cleanup(file)
                        resumeOnce { continuation.resumeWithException(error) }
                    }
            }
            player.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "TTS MediaPlayer error what=$what extra=$extra")
                cleanup(file)
                resumeOnce { continuation.resume(Unit) }
                true
            }
            player.setOnCompletionListener {
                Log.d(TAG, "TTS playback completed")
                cleanup(file)
            }

            continuation.invokeOnCancellation { cleanup(file) }

            runCatching {
                player.setDataSource(file.absolutePath)
                player.prepareAsync()
            }.onFailure { error ->
                Log.e(TAG, "TTS prepare failed", error)
                cleanup(file)
                resumeOnce { continuation.resumeWithException(error) }
            }
        }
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
