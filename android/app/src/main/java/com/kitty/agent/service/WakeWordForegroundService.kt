package com.kitty.agent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.kitty.agent.core.agent.RealtimeVoiceAgentRuntime
import com.kitty.agent.core.agent.RealtimeVoiceStage
import com.kitty.agent.MainActivity
import com.kitty.agent.R
import com.kitty.agent.core.analytics.Analytics
import com.kitty.agent.core.data.WakeWordSettingsRepository
import com.kitty.agent.core.model.PhoneTaskSource
import com.kitty.agent.core.overlay.IslandState
import com.kitty.agent.core.overlay.ListeningOverlayWindow
import com.kitty.agent.core.voice.WakeWordDetector
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class WakeWordForegroundService : Service() {
    @Inject lateinit var wakeWordDetector: WakeWordDetector
    @Inject lateinit var realtimeVoiceAgentRuntime: RealtimeVoiceAgentRuntime
    @Inject lateinit var analytics: Analytics
    @Inject lateinit var listeningOverlay: ListeningOverlayWindow
    @Inject lateinit var wakeWordSettingsRepository: WakeWordSettingsRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var isCapturingCommand = false
    private var commandJob: Job? = null
    private val notificationManager by lazy {
        getSystemService(NotificationManager::class.java)
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CoroutineScope(Dispatchers.IO).launch {
                wakeWordSettingsRepository.setAlwaysListening(false)
            }
            stopSelf()
            return START_NOT_STICKY
        }

        if (!startAsForeground()) {
            // targetSDK 36 forbids starting a microphone foreground service while the
            // app isn't in a mic-eligible state (e.g. a background START_STICKY restart).
            // Stop cleanly instead of crashing; it will start again from the foreground.
            stopSelf()
            return START_NOT_STICKY
        }
        startWakeWordDetection()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        wakeWordDetector.stop()
        listeningOverlay.hide()
        analytics.track("wake_word_service_stopped")
        super.onDestroy()
    }

    private fun startAsForeground(): Boolean {
        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification("Kitty is listening", "Say the wake word to start the agent."),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    0
                },
            )
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Could not start microphone foreground service: ${t.message}", t)
            false
        }
    }

    private fun startWakeWordDetection() {
        runCatching {
            wakeWordDetector.start {
                onWakeWordDetected()
            }
            analytics.track("wake_word_service_started")
        }.onFailure { error ->
            notificationManager.notify(
                NOTIFICATION_ID,
                notification("Wake word unavailable", error.message ?: "Could not start microphone wake word detection."),
            )
            stopSelf()
        }
    }

    private fun onWakeWordDetected() {
        if (isCapturingCommand) return
        isCapturingCommand = true
        analytics.track("wake_word_detected")
        wakeWordDetector.stop()
        listeningOverlay.show(IslandState.Listening)
        listeningOverlay.setOnTap { switchToTyping() }
        notificationManager.notify(
            NOTIFICATION_ID,
            notification("Kitty is listening", "Say the task, or tap the island to type instead."),
        )

        commandJob = scope.launch {
            try {
                wakeWordDetector.stopAndJoin()

                val realtimeResult = runCatching {
                    realtimeVoiceAgentRuntime.execute { stage, label ->
                        listeningOverlay.setState(stage.toIslandState(), label)
                    }
                }.onFailure { Log.w(TAG, "Realtime voice agent failed.", it) }
                    .getOrNull()

                if (realtimeResult != null) {
                    val message = realtimeResult.message.ifBlank {
                        if (realtimeResult.completed) "All done." else "I stopped before finishing."
                    }
                    analytics.track(
                        "realtime_voice_task_finished",
                        mapOf(
                            "completed" to realtimeResult.completed,
                            "action_count" to realtimeResult.actionResults.size,
                        ),
                    )
                    listeningOverlay.setState(IslandState.Speaking, message)
                    notificationManager.notify(
                        NOTIFICATION_ID,
                        notification("Kitty finished", message.take(240)),
                    )
                    delay(RESULT_LINGER_MS)
                } else {
                    // OpenAI Realtime is the only voice path now. If it can't produce a
                    // result, prompt a retry instead of falling back to a second STT.
                    analytics.track("realtime_voice_no_result")
                    listeningOverlay.setState(IslandState.Speaking, "I didn't catch that")
                    notificationManager.notify(
                        NOTIFICATION_ID,
                        notification("Kitty did not catch that", "Say the wake word and try again, or tap the island to type."),
                    )
                    delay(RESULT_LINGER_MS)
                }
            } finally {
                listeningOverlay.hide()
            }
            finishCapture()
        }
    }

    /**
     * Tap on the island: cancel the live voice/mic capture and swap in a focusable
     * text field so the user can type the task instead. The typed task runs through the
     * same background agent path as a spoken one.
     */
    private fun switchToTyping() {
        val job = commandJob ?: return
        commandJob = null
        listeningOverlay.setOnTap(null)
        analytics.track("wake_word_switch_to_typing")
        scope.launch {
            runCatching { job.cancelAndJoin() }
            listeningOverlay.showInput(
                onSubmit = { text ->
                    if (text.isNotBlank()) {
                        analytics.track("typed_command_captured")
                        AgentForegroundService.enqueue(
                            context = this@WakeWordForegroundService,
                            instruction = text,
                            source = PhoneTaskSource.WakeWord,
                        )
                        notificationManager.notify(
                            NOTIFICATION_ID,
                            notification("Kitty heard the task", text.take(240)),
                        )
                    } else {
                        analytics.track("typed_command_empty")
                    }
                    finishCapture()
                },
                onCancel = { finishCapture() },
            )
        }
    }

    private fun finishCapture() {
        commandJob = null
        listeningOverlay.setOnTap(null)
        listeningOverlay.hide()
        isCapturingCommand = false
        startWakeWordDetection()
    }

    private fun RealtimeVoiceStage.toIslandState(): IslandState = when (this) {
        RealtimeVoiceStage.Listening -> IslandState.Listening
        RealtimeVoiceStage.Thinking -> IslandState.Thinking
        RealtimeVoiceStage.Speaking -> IslandState.Speaking
    }

    private fun notification(title: String, text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, WakeWordForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .addAction(R.drawable.ic_launcher, "Stop listening", stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Kitty wake word",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps Kitty listening for the wake word."
            },
        )
    }

    companion object {
        private const val CHANNEL_ID = "kitty_wake_word"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.kitty.agent.action.STOP_WAKE_WORD"
        private const val TAG = "Kitty.WakeWord"
        private const val RESULT_LINGER_MS = 2400L

        fun start(context: Context) {
            val intent = Intent(context, WakeWordForegroundService::class.java)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, WakeWordForegroundService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
