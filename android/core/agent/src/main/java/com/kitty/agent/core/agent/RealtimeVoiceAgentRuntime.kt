package com.kitty.agent.core.agent

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.kitty.agent.core.accessibility.AccessibilityGateway
import com.kitty.agent.core.analytics.Analytics
import com.kitty.agent.core.device.DeviceInfoProvider
import com.kitty.agent.core.device.NotificationReader
import com.kitty.agent.core.model.ActionResult
import com.kitty.agent.core.model.AgentAction
import com.kitty.agent.core.model.ToolDefinition
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class RealtimeVoiceAgentRuntime @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val config: RealtimeVoiceConfig,
    private val accessibilityGateway: AccessibilityGateway,
    private val backgroundActionExecutor: BackgroundActionExecutor,
    private val deviceInfoProvider: DeviceInfoProvider,
    private val notificationReader: NotificationReader,
    private val analytics: Analytics,
    private val json: Json,
) {
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val httpClient = client.newBuilder()
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    private val tools = listOf(
        AgentTools.controlPhone,
        AgentTools.searchWeb,
        AgentTools.getDeviceInfo,
        AgentTools.getNotifications,
    )

    @SuppressLint("MissingPermission")
    suspend fun execute(onStatus: (RealtimeVoiceStage, String) -> Unit): RealtimeVoiceAgentResult? =
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { continuation ->
                if (!config.enabled) {
                    Log.w(TAG, "Realtime voice agent disabled.")
                    continuation.resume(null)
                    return@suspendCancellableCoroutine
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    Log.w(TAG, "Realtime voice agent disabled: RECORD_AUDIO permission is missing.")
                    continuation.resume(null)
                    return@suspendCancellableCoroutine
                }

                val session = runCatching { fetchSession() }
                    .onFailure { Log.e(TAG, "Realtime session request failed.", it) }
                    .getOrNull()
                if (session == null || session.token.isBlank() || session.websocketUrl.isBlank()) {
                    Log.w(
                        TAG,
                        "Realtime session unusable: hasToken=${!session?.token.isNullOrBlank()} url=${session?.websocketUrl}.",
                    )
                    continuation.resume(null)
                    return@suspendCancellableCoroutine
                }
                Log.i(
                    TAG,
                    "Realtime session ready provider=${session.provider} model=${session.model} " +
                        "url=${session.websocketUrl} tokenPrefix=${session.token.take(6)}.",
                )

                analytics.track("realtime_voice_agent_started", mapOf("model" to session.model, "provider" to session.provider))

                val completed = AtomicBoolean(false)
                val actionResults = Collections.synchronizedList(mutableListOf<ActionResult>())
                val processedCalls = Collections.synchronizedSet(mutableSetOf<String>())
                val latestTranscript = AtomicReference("")
                val latestAssistantText = AtomicReference("")
                val recorderRef = AtomicReference<AudioRecord?>()
                val playerRef = AtomicReference<AudioTrack?>()
                // Wall-clock time the currently-queued playback will finish. The mic is
                // muted until then (+ a tail) so the speaker can't echo into the mic.
                val playbackEndMs = AtomicLong(0L)
                val webSocketRef = AtomicReference<WebSocket?>()
                val audioExecutor = Executors.newSingleThreadExecutor()
                val playbackExecutor = Executors.newSingleThreadExecutor()
                val controlExecutor = Executors.newSingleThreadScheduledExecutor()
                val startedAtMs = System.currentTimeMillis()

                fun stopAudio() {
                    val recorder = recorderRef.getAndSet(null)
                    runCatching { recorder?.stop() }
                    runCatching { recorder?.release() }
                    audioExecutor.shutdownNow()
                    val player = playerRef.getAndSet(null)
                    runCatching { player?.pause() }
                    runCatching { player?.flush() }
                    runCatching { player?.release() }
                    playbackExecutor.shutdownNow()
                }

                fun complete(result: RealtimeVoiceAgentResult?) {
                    if (!completed.compareAndSet(false, true)) return
                    controlExecutor.shutdownNow()
                    stopAudio()
                    webSocketRef.getAndSet(null)?.let { socket ->
                        runCatching { socket.send("""{"type":"input_audio_buffer.clear"}""") }
                        runCatching { socket.close(1000, "done") }
                    }
                    analytics.track(
                        "realtime_voice_agent_finished",
                        mapOf(
                            "completed" to (result?.completed ?: false),
                            "action_count" to (result?.actionResults?.size ?: 0),
                            "elapsed_ms" to (System.currentTimeMillis() - startedAtMs),
                        ),
                    )
                    if (continuation.isActive) continuation.resume(result)
                }

                // The session is a continuous conversation. We don't end it after one
                // reply; instead each turn re-arms an inactivity timer, and the session
                // closes only after the user has been silent for INACTIVITY_MS.
                val inactivityRef = AtomicReference<ScheduledFuture<*>?>()
                fun finalResult(): RealtimeVoiceAgentResult =
                    RealtimeVoiceAgentResult(
                        completed = true,
                        message = latestAssistantText.get().trim().ifBlank { "Done." },
                        actionResults = actionResults.toList(),
                    )
                fun bumpInactivity() {
                    if (completed.get()) return
                    runCatching {
                        val future = controlExecutor.schedule(
                            {
                                Log.i(TAG, "Realtime conversation idle; ending session.")
                                complete(finalResult())
                            },
                            INACTIVITY_MS,
                            TimeUnit.MILLISECONDS,
                        )
                        inactivityRef.getAndSet(future)?.cancel(false)
                    }
                }

                val listener = object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        try {
                            Log.i(TAG, "Realtime agent WebSocket opened provider=${session.provider} model=${session.model}.")
                            webSocketRef.set(webSocket)
                            playerRef.set(createAudioPlayer())
                            webSocket.send(sessionUpdateEvent(session).toString())
                            webSocket.send(screenContextEvent().toString())
                            onStatus(RealtimeVoiceStage.Listening, "Listening")
                            audioExecutor.execute {
                                streamMicrophone(
                                    webSocket = webSocket,
                                    recorderRef = recorderRef,
                                    completed = completed,
                                    muteUntilMs = playbackEndMs,
                                    onAudioFailure = { message ->
                                        Log.w(TAG, message)
                                        complete(null)
                                    },
                                )
                            }
                            bumpInactivity()
                        } catch (t: Throwable) {
                            Log.e(TAG, "Realtime onOpen handler crashed: ${t.message}", t)
                            complete(null)
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val event = runCatching { JSONObject(text) }.getOrNull() ?: return
                        try {
                        when (val type = event.optString("type")) {
                            "session.created",
                            "session.updated",
                            -> Log.d(TAG, "Realtime event=$type")

                            "input_audio_buffer.speech_started" -> {
                                Log.d(TAG, "Realtime detected user speech.")
                                // Barge-in: drop any audio Kitty is still speaking so the
                                // user can interrupt her mid-sentence.
                                playerRef.get()?.let { runCatching { it.pause(); it.flush(); it.play() } }
                                // Start a fresh turn: clear last turn's text.
                                latestTranscript.set("")
                                latestAssistantText.set("")
                                bumpInactivity()
                                onStatus(RealtimeVoiceStage.Listening, "Listening")
                            }

                            "input_audio_buffer.speech_stopped",
                            "input_audio_buffer.committed",
                            -> onStatus(RealtimeVoiceStage.Thinking, "Thinking")

                            "conversation.item.input_audio_transcription.delta" -> {
                                val delta = event.optString("delta")
                                if (delta.isNotBlank()) {
                                    val merged = latestTranscript.get() + delta
                                    latestTranscript.set(merged)
                                    onStatus(RealtimeVoiceStage.Listening, merged)
                                }
                            }

                            "conversation.item.input_audio_transcription.done",
                            "conversation.item.input_audio_transcription.completed",
                            -> {
                                val transcript = event.optString("transcript")
                                    .ifBlank { event.optString("text") }
                                    .trim()
                                if (transcript.isNotBlank()) {
                                    latestTranscript.set(transcript)
                                    onStatus(RealtimeVoiceStage.Listening, transcript)
                                }
                            }

                            "response.output_text.delta",
                            "response.text.delta",
                            "response.output_audio_transcript.delta",
                            -> {
                                val delta = event.optString("delta")
                                if (delta.isNotBlank()) {
                                    val merged = latestAssistantText.get() + delta
                                    latestAssistantText.set(merged)
                                    onStatus(RealtimeVoiceStage.Speaking, merged)
                                }
                            }

                            "response.output_audio.delta" -> {
                                val b64 = event.optString("delta")
                                val player = playerRef.get()
                                if (b64.isNotBlank() && player != null) {
                                    val pcm = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                                    if (pcm != null) {
                                        // Advance the playout clock so the mic stays muted
                                        // for as long as this chunk will take to play.
                                        val chunkMs = (pcm.size / BYTES_PER_SAMPLE) * 1000L / SAMPLE_RATE
                                        val base = maxOf(playbackEndMs.get(), System.currentTimeMillis())
                                        playbackEndMs.set(base + chunkMs)
                                        playbackExecutor.execute {
                                            runCatching { player.write(pcm, 0, pcm.size) }
                                        }
                                    }
                                }
                            }

                            "response.function_call_arguments.done" -> {
                                handleFunctionCall(session, webSocket, event, actionResults, processedCalls, onStatus)
                                bumpInactivity()
                            }

                            "response.output_item.done" -> {
                                event.optJSONObject("item")?.let { item ->
                                    handleFunctionCall(session, webSocket, item, actionResults, processedCalls, onStatus)
                                }
                                bumpInactivity()
                            }

                            "response.done" -> {
                                // One assistant turn finished. Run any tool calls carried in
                                // the final payload, then stay connected for the next turn.
                                handleResponseDone(session, webSocket, event, actionResults, processedCalls, onStatus)
                                onStatus(RealtimeVoiceStage.Listening, "Listening")
                                bumpInactivity()
                            }

                            "error",
                            "invalid_request_error",
                            -> {
                                Log.e(TAG, "Realtime error: ${event.toString().take(LOG_BODY_LIMIT)}")
                                complete(
                                    if (actionResults.isEmpty()) {
                                        null
                                    } else {
                                        RealtimeVoiceAgentResult(false, "I ran into a realtime error.", actionResults.toList())
                                    },
                                )
                            }
                        }
                        } catch (t: Throwable) {
                            Log.e(TAG, "Realtime onMessage handler crashed: ${t.message}", t)
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        val body = runCatching { response?.body?.string() }.getOrNull().orEmpty()
                        Log.w(
                            TAG,
                            "Realtime agent WebSocket failure status=${response?.code} message=${t.message} " +
                                "body=${body.take(LOG_BODY_LIMIT)}.",
                            t,
                        )
                        complete(
                            if (actionResults.isEmpty()) {
                                null
                            } else {
                                RealtimeVoiceAgentResult(false, "I lost the realtime connection.", actionResults.toList())
                            },
                        )
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        Log.i(TAG, "Realtime agent WebSocket closed code=$code reason=$reason.")
                        if (actionResults.isNotEmpty()) {
                            complete(RealtimeVoiceAgentResult(false, latestAssistantText.get(), actionResults.toList()))
                        }
                    }
                }

                // No OpenAI-Beta header: it forces the retired beta API shape
                // ("beta_api_shape_disabled"). The GA realtime API is the default.
                val request = Request.Builder()
                    .url(session.websocketUrl)
                    .header("Authorization", "Bearer ${session.token}")
                    .header("Content-Type", "application/json")
                    .build()
                Log.i(TAG, "Opening realtime WebSocket to ${session.websocketUrl}.")
                webSocketRef.set(client.newWebSocket(request, listener))

                // Hard cap on a single conversation so a stuck session can't run forever.
                controlExecutor.schedule({
                    Log.w(TAG, "Realtime conversation hit max duration actions=${actionResults.size}.")
                    complete(finalResult())
                }, SESSION_TIMEOUT_MS, TimeUnit.MILLISECONDS)

                continuation.invokeOnCancellation { complete(null) }
            }
        }

    private fun fetchSession(): RealtimeSession {
        val endpoint = config.kittyWorkerBaseUrl.trimEnd('/') + "/v1/realtime/session"
        val payload = JSONObject().apply {
            put("model", config.model)
            if (config.voice.isNotBlank()) put("voice", config.voice)
        }.toString()
        val request = Request.Builder()
            .url(endpoint)
            .post(payload.toRequestBody(JSON_TYPE))
            .header("X-Kitty-Platform", "android")
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            Log.i(TAG, "Realtime session response code=${response.code} bytes=${body.length}.")
            if (!response.isSuccessful) {
                Log.w(TAG, "Realtime session request failed body=${body.take(LOG_BODY_LIMIT)}.")
                throw IllegalStateException("Realtime session request failed: ${response.code}")
            }
            val json = JSONObject(body)
            return RealtimeSession(
                provider = json.optString("provider").ifBlank { providerForModel(config.model) },
                model = json.optString("model").ifBlank { config.model },
                voice = json.optString("voice").ifBlank { config.voice },
                websocketUrl = json.optString("websocketUrl"),
                token = json.optString("token"),
            )
        }
    }

    private fun sessionUpdateEvent(session: RealtimeSession): JSONObject {
        return if (session.provider.equals("xai", ignoreCase = true)) {
            xaiSessionUpdate(session)
        } else {
            openAiSessionUpdate(session)
        }
    }

    private fun openAiSessionUpdate(session: RealtimeSession): JSONObject =
        JSONObject().apply {
            put("type", "session.update")
            put(
                "session",
                JSONObject().apply {
                    put("type", "realtime")
                    put("model", session.model)
                    put("instructions", REALTIME_INSTRUCTIONS)
                    put("output_modalities", JSONArray().put("audio"))
                    put("tools", realtimeTools())
                    put("tool_choice", "auto")
                    put(
                        "audio",
                        JSONObject().apply {
                            put(
                                "input",
                                JSONObject().apply {
                                    put(
                                        "format",
                                        JSONObject().apply {
                                            put("type", "audio/pcm")
                                            put("rate", SAMPLE_RATE)
                                        },
                                    )
                                    put(
                                        "turn_detection",
                                        JSONObject().apply {
                                            put("type", "semantic_vad")
                                            put("create_response", true)
                                            put("interrupt_response", true)
                                        },
                                    )
                                },
                            )
                            put(
                                "output",
                                JSONObject().apply {
                                    if (session.voice.isNotBlank()) put("voice", session.voice)
                                    put(
                                        "format",
                                        JSONObject().apply {
                                            put("type", "audio/pcm")
                                            put("rate", SAMPLE_RATE)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }

    private fun xaiSessionUpdate(session: RealtimeSession): JSONObject =
        JSONObject().apply {
            put("type", "session.update")
            put(
                "session",
                JSONObject().apply {
                    put("instructions", REALTIME_INSTRUCTIONS)
                    if (session.voice.isNotBlank()) put("voice", session.voice)
                    put("tools", realtimeTools())
                    put(
                        "turn_detection",
                        JSONObject().apply {
                            put("type", "server_vad")
                            put("silence_duration_ms", 700)
                            put("prefix_padding_ms", 333)
                        },
                    )
                    put(
                        "audio",
                        JSONObject().apply {
                            put(
                                "input",
                                JSONObject().apply {
                                    put(
                                        "format",
                                        JSONObject().apply {
                                            put("type", "audio/pcm")
                                            put("rate", SAMPLE_RATE)
                                        },
                                    )
                                },
                            )
                            put(
                                "output",
                                JSONObject().apply {
                                    put(
                                        "format",
                                        JSONObject().apply {
                                            put("type", "audio/pcm")
                                            put("rate", SAMPLE_RATE)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }

    private fun realtimeTools(): JSONArray =
        JSONArray().apply {
            tools.forEach { put(realtimeTool(it)) }
        }

    private fun realtimeTool(tool: ToolDefinition): JSONObject =
        JSONObject().apply {
            put("type", "function")
            put("name", tool.name)
            put("description", tool.description)
            put("parameters", JSONObject(tool.inputSchema.toString()))
        }

    private fun screenContextEvent(): JSONObject =
        JSONObject().apply {
            put("type", "conversation.item.create")
            put(
                "item",
                JSONObject().apply {
                    put("type", "message")
                    put("role", "user")
                    put(
                        "content",
                        JSONArray().put(
                            JSONObject().apply {
                                put("type", "input_text")
                                put("text", initialScreenContext())
                            },
                        ),
                    )
                },
            )
        }

    private fun initialScreenContext(): String {
        val screen = runBlocking { accessibilityGateway.snapshot() }.formattedHierarchy
            .ifBlank { "The screen is empty or has no interactive elements." }
        return """
            The user is about to speak a phone-control task. Use this current Android screen:

            <screen>
            $screen
            </screen>
        """.trimIndent()
    }

    private fun handleResponseDone(
        session: RealtimeSession,
        webSocket: WebSocket,
        event: JSONObject,
        actionResults: MutableList<ActionResult>,
        processedCalls: MutableSet<String>,
        onStatus: (RealtimeVoiceStage, String) -> Unit,
    ): RealtimeVoiceAgentResult? {
        val output = event.optJSONObject("response")?.optJSONArray("output") ?: return null
        for (index in 0 until output.length()) {
            val item = output.optJSONObject(index) ?: continue
            handleFunctionCall(session, webSocket, item, actionResults, processedCalls, onStatus)?.let { return it }
        }
        return null
    }

    private fun handleFunctionCall(
        session: RealtimeSession,
        webSocket: WebSocket,
        event: JSONObject,
        actionResults: MutableList<ActionResult>,
        processedCalls: MutableSet<String>,
        onStatus: (RealtimeVoiceStage, String) -> Unit,
    ): RealtimeVoiceAgentResult? {
        val name = event.optString("name").trim()
        if (name.isBlank()) return null
        val callId = event.optString("call_id").ifBlank { event.optString("id") }.trim()
        val callKey = callId.ifBlank { "${name}:${event.optString("arguments").hashCode()}" }
        if (!processedCalls.add(callKey)) return null

        val args = parseArguments(event)
        return when (name) {
            AgentTools.CONTROL_PHONE -> {
                onStatus(
                    RealtimeVoiceStage.Thinking,
                    args.stringField("type")?.let(::phoneActionLabel) ?: "Using phone",
                )
                val result = runControlPhone(args)
                actionResults += result
                sendToolOutput(webSocket, callId, result.toToolOutput(updatedScreenContext()))
                webSocket.send(responseCreateEvent().toString())
                null
            }
            AgentTools.SEARCH_WEB -> {
                onStatus(RealtimeVoiceStage.Thinking, "Searching web")
                sendToolOutput(webSocket, callId, runSearchWeb(args, session))
                webSocket.send(responseCreateEvent().toString())
                null
            }
            AgentTools.GET_DEVICE_INFO -> {
                onStatus(RealtimeVoiceStage.Thinking, "Reading device")
                val category = args.stringField("category") ?: "all"
                val info = runCatching { deviceInfoProvider.query(category) }
                    .getOrElse { "Could not read device info: ${it.message}" }
                sendToolOutput(webSocket, callId, JSONObject().put("result", info).toString())
                webSocket.send(responseCreateEvent().toString())
                null
            }
            AgentTools.GET_NOTIFICATIONS -> {
                onStatus(RealtimeVoiceStage.Thinking, "Reading notifications")
                val digest = runCatching { notificationReader.readActive() }
                    .getOrElse { "Could not read notifications: ${it.message}" }
                sendToolOutput(webSocket, callId, JSONObject().put("result", digest).toString())
                webSocket.send(responseCreateEvent().toString())
                null
            }
            else -> {
                sendToolOutput(
                    webSocket,
                    callId,
                    JSONObject()
                        .put("error", "Unknown tool '$name'.")
                        .put("screen", updatedScreenContext())
                        .toString(),
                )
                webSocket.send(responseCreateEvent().toString())
                null
            }
        }
    }

    private fun phoneActionLabel(type: String): String = when (type) {
        "tap", "tap_at" -> "Tapping"
        "long_press" -> "Holding"
        "type_text" -> "Typing"
        "back" -> "Going back"
        "home" -> "Going home"
        "open_app" -> "Opening app"
        "open_url" -> "Opening link"
        "share_text" -> "Sharing"
        "dial" -> "Opening dialer"
        "compose_email" -> "Composing email"
        "scroll_up", "scroll_down" -> "Scrolling"
        "wait" -> "Waiting"
        "done" -> "Finishing"
        else -> "Using phone"
    }

    private fun runControlPhone(args: JsonObject): ActionResult {
        val action = runCatching { json.decodeFromJsonElement<AgentAction>(args) }
            .onFailure { Log.e(TAG, "Could not decode realtime control_phone input: $args", it) }
            .getOrNull()
            ?: return ActionResult(false, "Invalid control_phone input.")

        Log.i(TAG, "Realtime tool ${action.type} target=${action.targetElementId} pkg=${action.appPackageName}")
        return runCatching { runBlocking { backgroundActionExecutor.execute(action) } }
            .onFailure { Log.e(TAG, "Realtime control_phone failed", it) }
            .getOrElse { ActionResult(false, it.message ?: "Could not execute phone action.") }
    }

    private fun runSearchWeb(args: JsonObject, session: RealtimeSession): String {
        val query = args.stringField("query")?.trim().orEmpty()
        if (query.isBlank()) {
            return JSONObject()
                .put("error", "search_web requires a non-empty query.")
                .toString()
        }

        val endpoint = config.kittyWorkerBaseUrl.trimEnd('/') + "/v1/search/web"
        val locale = Locale.getDefault()
        val payload = JSONObject().apply {
            put("query", query)
            put("realtimeProvider", session.provider)
            put("realtimeModel", session.model)
            args.booleanField("externalWebAccess")?.let { put("externalWebAccess", it) }
            args.stringArrayField("allowedDomains")?.takeIf { it.isNotEmpty() }?.let { domains ->
                put(
                    "allowedDomains",
                    JSONArray().apply { domains.forEach(::put) },
                )
            }
            locale.country.trim().takeIf { it.length == 2 }?.let { put("country", it) }
            put("timezone", TimeZone.getDefault().id)
        }.toString()

        val request = Request.Builder()
            .url(endpoint)
            .post(payload.toRequestBody(JSON_TYPE))
            .header("X-Kitty-Platform", "android")
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                Log.i(TAG, "Realtime search response code=${response.code} bytes=${body.length}.")
                if (!response.isSuccessful) {
                    JSONObject()
                        .put("error", "Web search failed.")
                        .put("status", response.code)
                        .put("details", body.take(LOG_BODY_LIMIT))
                        .toString()
                } else {
                    body.ifBlank {
                        JSONObject()
                            .put("answer", "")
                            .put("sources", JSONArray())
                            .toString()
                    }
                }
            }
        }.getOrElse { error ->
            Log.e(TAG, "Realtime search_web failed", error)
            JSONObject()
                .put("error", "Could not search the web: ${error.message ?: "unknown error"}")
                .toString()
        }
    }

    private fun sendToolOutput(webSocket: WebSocket, callId: String, output: String) {
        if (callId.isBlank()) return
        webSocket.send(
            JSONObject().apply {
                put("type", "conversation.item.create")
                put(
                    "item",
                    JSONObject().apply {
                        put("type", "function_call_output")
                        put("call_id", callId)
                        put("output", output)
                    },
                )
            }.toString(),
        )
    }

    private fun responseCreateEvent(): JSONObject =
        JSONObject().apply {
            put("type", "response.create")
            put(
                "response",
                JSONObject().apply {
                    put("output_modalities", JSONArray().put("audio"))
                },
            )
        }

    private fun parseArguments(event: JSONObject): JsonObject {
        val raw = event.opt("arguments")
        val text = when (raw) {
            is JSONObject -> raw.toString()
            is String -> raw
            else -> "{}"
        }
        return runCatching { json.parseToJsonElement(text).jsonObject }
            .onFailure { Log.e(TAG, "Could not parse realtime tool arguments: $text", it) }
            .getOrDefault(JsonObject(emptyMap()))
    }

    private fun updatedScreenContext(): String {
        val screen = runBlocking { accessibilityGateway.snapshot() }.formattedHierarchy
            .ifBlank { "The screen is empty or has no interactive elements." }
        return screen
    }

    private fun ActionResult.toToolOutput(screen: String): String =
        JSONObject()
            .put("success", success)
            .put("message", message)
            .put("channel", channel.name)
            .put("screen", screen)
            .toString()

    /** Best-effort hardware echo cancellation + noise suppression on the mic session. */
    private fun enableEchoControls(audioSessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(audioSessionId)?.enabled = true }
                .onFailure { Log.w(TAG, "AcousticEchoCanceler unavailable: ${it.message}") }
        }
        if (NoiseSuppressor.isAvailable()) {
            runCatching { NoiseSuppressor.create(audioSessionId)?.enabled = true }
                .onFailure { Log.w(TAG, "NoiseSuppressor unavailable: ${it.message}") }
        }
    }

    /** PCM16 mono player for the model's streamed speech (gpt-realtime native audio). */
    private fun createAudioPlayer(): AudioTrack? = runCatching {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, CHUNK_SAMPLES * BYTES_PER_SAMPLE * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
        Log.i(TAG, "Realtime audio player started sampleRate=$SAMPLE_RATE minBuf=$minBuf.")
        track
    }.onFailure { Log.e(TAG, "Could not create realtime audio player: ${it.message}", it) }.getOrNull()

    @SuppressLint("MissingPermission")
    private fun streamMicrophone(
        webSocket: WebSocket,
        recorderRef: AtomicReference<AudioRecord?>,
        completed: AtomicBoolean,
        muteUntilMs: AtomicLong,
        onAudioFailure: (String) -> Unit,
    ) {
        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize == AudioRecord.ERROR || minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
            onAudioFailure("Realtime microphone min buffer size is invalid: $minBufferSize.")
            return
        }

        val recorder = AudioRecord(
            // VOICE_COMMUNICATION engages the platform echo canceller / noise suppressor
            // so Kitty's own speech (played full-duplex) doesn't feed back into the mic.
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBufferSize, CHUNK_SAMPLES * BYTES_PER_SAMPLE * 2),
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onAudioFailure("Realtime microphone AudioRecord failed to initialize.")
            return
        }
        recorderRef.set(recorder)
        enableEchoControls(recorder.audioSessionId)

        runCatching { recorder.startRecording() }.getOrElse { error ->
            onAudioFailure("Realtime microphone recording failed to start: ${error.message}.")
            return
        }
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            recorder.release()
            recorderRef.compareAndSet(recorder, null)
            onAudioFailure("Realtime microphone did not enter recording state.")
            return
        }

        Log.i(TAG, "Realtime microphone streaming started sampleRate=$SAMPLE_RATE minBufferSize=$minBufferSize.")
        val samples = ShortArray(CHUNK_SAMPLES)
        try {
            while (!completed.get()) {
                val read = recorder.read(samples, 0, samples.size)
                if (read <= 0) continue
                // Half-duplex: while Kitty is speaking (and a short drain tail after),
                // discard mic input instead of sending it, so her own voice from the
                // speaker never reaches the server and makes her interrupt herself.
                if (System.currentTimeMillis() < muteUntilMs.get() + MIC_TAIL_MS) continue
                webSocket.send(
                    JSONObject().apply {
                        put("type", "input_audio_buffer.append")
                        put("audio", samples.toBase64Pcm16(read))
                    }.toString(),
                )
            }
        } catch (t: Throwable) {
            onAudioFailure("Realtime microphone loop crashed: ${t.message}")
        }
    }

    private fun ShortArray.toBase64Pcm16(sampleCount: Int): String {
        val byteBuffer = ByteBuffer
            .allocate(sampleCount * BYTES_PER_SAMPLE)
            .order(ByteOrder.LITTLE_ENDIAN)
        repeat(sampleCount) { index -> byteBuffer.putShort(this[index]) }
        return Base64.encodeToString(byteBuffer.array(), Base64.NO_WRAP)
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.booleanField(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.let { primitive ->
            primitive.contentOrNull?.toBooleanStrictOrNull()
        }

    private fun JsonObject.stringArrayField(key: String): List<String>? =
        (this[key] as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { element ->
                (element as? JsonPrimitive)
                    ?.contentOrNull
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }

    private data class RealtimeSession(
        val provider: String,
        val model: String,
        val voice: String,
        val websocketUrl: String,
        val token: String,
    )

    private fun providerForModel(model: String): String =
        if (model.trim().startsWith("grok-", ignoreCase = true)) "xai" else "openai"

    private companion object {
        const val TAG = "Kitty.RealtimeAgent"
        const val SAMPLE_RATE = 24_000
        const val CHUNK_SAMPLES = 2_400
        const val BYTES_PER_SAMPLE = 2
        // Conversation runs until the user has been silent this long...
        const val INACTIVITY_MS = 15_000L
        // ...or this hard cap, whichever comes first.
        const val SESSION_TIMEOUT_MS = 300_000L
        // Extra time the mic stays muted after queued audio finishes, to let the
        // speaker fully drain before we listen again (half-duplex echo guard).
        const val MIC_TAIL_MS = 400L
        const val LOG_BODY_LIMIT = 500
        const val REALTIME_INSTRUCTIONS = """
            # Role and Objective
            You are Kitty, a realtime voice assistant that controls the user's Android
            phone by calling tools. This is a continuous spoken conversation.

            # Personality and Tone
            Warm, calm, and efficient. Keep spoken replies to 1-2 short sentences.

            # Language
            Respond only in English.

            # Preambles
            Before you call a tool, say a brief line about what you're doing
            (e.g. "Opening Slack…", "Let me check that."). Only state an action is done
            after the tool call actually succeeds.

            # Tools
            - control_phone: perform ONE UI action at a time. After each action, read the
              returned result and the fresh screen, then decide the next action. Never
              invent element IDs; use only IDs present in the screen tree.
            - search_web: use for current facts, news, prices, schedules, local info, or
              anything likely to have changed. Do not invent current information.
            - get_device_info, get_notifications: read device state when asked.
            Prefer direct actions (open_app, open_url, dial, compose_email, share_text)
            over tap/type/scroll whenever possible.

            # Conversation Flow
            Handle the request, briefly confirm the outcome out loud, then wait for the
            next request. Do not end the conversation yourself; stay ready for follow-ups.
        """
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

enum class RealtimeVoiceStage {
    Listening,
    Thinking,
    Speaking,
}

data class RealtimeVoiceAgentResult(
    val completed: Boolean,
    val message: String,
    val actionResults: List<ActionResult>,
)
