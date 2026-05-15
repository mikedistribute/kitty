package com.kitty.agent.core.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class AssemblyAIStreamingSpeechCommandRecognizer @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val config: SpeechToTextConfig,
) {
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @SuppressLint("MissingPermission")
    suspend fun listenOnce(onPartialResult: (String) -> Unit = {}): String = suspendCancellableCoroutine { continuation ->
        if (!config.enabled) {
            Log.w(TAG, "AssemblyAI disabled: worker base URL is blank.")
            continuation.resume("")
            return@suspendCancellableCoroutine
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "AssemblyAI disabled: RECORD_AUDIO permission is missing.")
            continuation.resume("")
            return@suspendCancellableCoroutine
        }

        Log.i(TAG, "Starting AssemblyAI streaming STT via worker=${config.kittyWorkerBaseUrl.redactUrlForLogs()}.")
        val mainHandler = Handler(Looper.getMainLooper())
        val audioExecutor = Executors.newSingleThreadExecutor()
        val completed = AtomicBoolean(false)
        val latestTranscript = AtomicReference("")
        val recorderRef = AtomicReference<AudioRecord?>()
        val webSocketRef = AtomicReference<WebSocket?>()

        fun stopAudio() {
            val recorder = recorderRef.getAndSet(null)
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            audioExecutor.shutdownNow()
        }

        fun complete(value: String) {
            if (!completed.compareAndSet(false, true)) return
            mainHandler.removeCallbacksAndMessages(null)
            stopAudio()
            webSocketRef.getAndSet(null)?.let { socket ->
                runCatching { socket.send("""{"type":"Terminate"}""") }
                runCatching { socket.close(1000, "done") }
            }
            if (continuation.isActive) {
                continuation.resume(value)
            }
        }

        val token = runCatching { fetchTemporaryToken() }.getOrDefault("")
        if (token.isBlank()) {
            Log.w(TAG, "AssemblyAI token is blank; cannot open streaming WebSocket.")
            audioExecutor.shutdownNow()
            continuation.resume("")
            return@suspendCancellableCoroutine
        }

        Log.i(TAG, "AssemblyAI temporary token acquired; opening streaming WebSocket.")
        val request = Request.Builder()
            .url(streamingUrl(token))
            .build()

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "AssemblyAI WebSocket opened status=${response.code}.")
                webSocketRef.set(webSocket)
                onPartialResult("Listening...")
                audioExecutor.execute {
                    streamMicrophone(
                        webSocket = webSocket,
                        recorderRef = recorderRef,
                        completed = completed,
                        onAudioFailure = { message ->
                            Log.w(TAG, message)
                            complete(latestTranscript.get())
                        },
                    )
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val event = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (event.optString("type")) {
                    "Turn" -> {
                        val transcript = event.optString("transcript").trim()
                        if (transcript.isNotBlank()) {
                            Log.d(
                                TAG,
                                "AssemblyAI turn transcript length=${transcript.length} end=${event.optBoolean("end_of_turn")}.",
                            )
                            latestTranscript.set(transcript)
                            onPartialResult(transcript)
                        }
                        if (event.optBoolean("end_of_turn") && transcript.isNotBlank()) {
                            complete(transcript)
                        }
                    }
                    "Termination" -> {
                        Log.i(TAG, "AssemblyAI termination received.")
                        complete(latestTranscript.get())
                    }
                }
                val error = event.optString("error").trim()
                if (error.isNotBlank()) {
                    Log.w(TAG, "AssemblyAI message error=$error.")
                    complete(latestTranscript.get())
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "AssemblyAI WebSocket failure status=${response?.code} message=${t.message}.", t)
                complete(latestTranscript.get())
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(TAG, "AssemblyAI WebSocket closed code=$code reason=$reason.")
                complete(latestTranscript.get())
            }
        }

        webSocketRef.set(client.newWebSocket(request, listener))
        mainHandler.postDelayed({
            Log.w(TAG, "AssemblyAI command capture timed out with transcript length=${latestTranscript.get().length}.")
            complete(latestTranscript.get())
        }, COMMAND_TIMEOUT_MS)
        continuation.invokeOnCancellation { complete(latestTranscript.get()) }
    }

    private fun streamingUrl(token: String): String {
        return config.assemblyAiStreamingUrl.toHttpUrl().newBuilder()
            .addQueryParameter("sample_rate", SAMPLE_RATE.toString())
            .addQueryParameter("encoding", "pcm_s16le")
            .addQueryParameter("format_turns", "true")
            .addQueryParameter("speech_model", config.assemblyAiSpeechModel)
            .addQueryParameter("min_turn_silence", "400")
            .addQueryParameter("max_turn_silence", "1280")
            .addQueryParameter("token", token)
            .build()
            .toString()
    }

    private fun fetchTemporaryToken(): String {
        val tokenUrl = config.kittyWorkerBaseUrl.trimEnd('/') + "/v1/stt/assemblyai/token"
        Log.i(TAG, "Requesting AssemblyAI temporary token from ${tokenUrl.redactUrlForLogs()}.")
        val request = Request.Builder()
            .url(tokenUrl)
            .post(ByteArray(0).toRequestBody(null))
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            Log.i(TAG, "Worker STT token response code=${response.code} bodyBytes=${body.length}.")
            if (!response.isSuccessful) {
                Log.w(TAG, "Worker STT token request failed body=${body.take(LOG_BODY_LIMIT)}.")
                throw IOException("Worker STT token request failed: ${response.code}")
            }
            val token = JSONObject(body).optString("token").trim()
            if (token.isBlank()) {
                Log.w(TAG, "Worker STT token response did not include token body=${body.take(LOG_BODY_LIMIT)}.")
            }
            return token
        }
    }

    @SuppressLint("MissingPermission")
    private fun streamMicrophone(
        webSocket: WebSocket,
        recorderRef: AtomicReference<AudioRecord?>,
        completed: AtomicBoolean,
        onAudioFailure: (String) -> Unit,
    ) {
        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize == AudioRecord.ERROR || minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
            onAudioFailure("AssemblyAI microphone min buffer size is invalid: $minBufferSize.")
            return
        }

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBufferSize, CHUNK_SAMPLES * BYTES_PER_SAMPLE * 2),
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onAudioFailure("AssemblyAI microphone AudioRecord failed to initialize.")
            return
        }
        recorderRef.set(recorder)

        runCatching { recorder.startRecording() }.getOrElse { error ->
            onAudioFailure("AssemblyAI microphone recording failed to start: ${error.message}.")
            return
        }
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            recorder.release()
            recorderRef.compareAndSet(recorder, null)
            onAudioFailure("AssemblyAI microphone did not enter recording state.")
            return
        }
        Log.i(TAG, "AssemblyAI microphone streaming started minBufferSize=$minBufferSize.")
        val samples = ShortArray(CHUNK_SAMPLES)
        var chunksSent = 0
        while (!completed.get()) {
            val read = recorder.read(samples, 0, samples.size)
            if (read <= 0) {
                Log.w(TAG, "AssemblyAI microphone read returned $read.")
                continue
            }
            webSocket.send(samples.toLittleEndianBytes(read).toByteString())
            chunksSent += 1
            if (chunksSent % AUDIO_CHUNK_LOG_INTERVAL == 0) {
                Log.d(TAG, "AssemblyAI audio chunks sent=$chunksSent.")
            }
        }
    }

    private fun ShortArray.toLittleEndianBytes(sampleCount: Int): ByteArray {
        val byteBuffer = ByteBuffer
            .allocate(sampleCount * BYTES_PER_SAMPLE)
            .order(ByteOrder.LITTLE_ENDIAN)
        repeat(sampleCount) { index ->
            byteBuffer.putShort(this[index])
        }
        return byteBuffer.array()
    }

    private companion object {
        const val TAG = "Kitty.STT"
        const val SAMPLE_RATE = 16_000
        const val CHUNK_SAMPLES = 1_600
        const val BYTES_PER_SAMPLE = 2
        const val COMMAND_TIMEOUT_MS = 10_000L
        const val AUDIO_CHUNK_LOG_INTERVAL = 20
        const val LOG_BODY_LIMIT = 500
    }
}

private fun String.redactUrlForLogs(): String {
    return runCatching {
        toHttpUrl().newBuilder()
            .query(null)
            .build()
            .toString()
    }.getOrDefault(this.substringBefore('?'))
}
