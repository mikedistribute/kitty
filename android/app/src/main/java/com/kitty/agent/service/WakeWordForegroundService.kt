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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.kitty.agent.MainActivity
import com.kitty.agent.R
import com.kitty.agent.core.analytics.Analytics
import com.kitty.agent.core.data.WakeWordSettingsRepository
import com.kitty.agent.core.model.PhoneTaskSource
import com.kitty.agent.core.overlay.IslandState
import com.kitty.agent.core.overlay.ListeningOverlayWindow
import com.kitty.agent.core.voice.SpeechCommandRecognizer
import com.kitty.agent.core.voice.WakeWordDetector
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class WakeWordForegroundService : Service() {
    @Inject lateinit var wakeWordDetector: WakeWordDetector
    @Inject lateinit var speechCommandRecognizer: SpeechCommandRecognizer
    @Inject lateinit var analytics: Analytics
    @Inject lateinit var listeningOverlay: ListeningOverlayWindow
    @Inject lateinit var wakeWordSettingsRepository: WakeWordSettingsRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var isCapturingCommand = false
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

        startAsForeground()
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

    private fun startAsForeground() {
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
        notificationManager.notify(
            NOTIFICATION_ID,
            notification("Kitty is listening", "Say the task you want Kitty to do."),
        )

        scope.launch {
            val command = try {
                wakeWordDetector.stopAndJoin()
                speechCommandRecognizer.listenOnce { partial ->
                    listeningOverlay.update(partial)
                }.trim()
            } finally {
                listeningOverlay.hide()
            }
            if (command.isNotBlank()) {
                analytics.track("voice_command_captured")
                AgentForegroundService.enqueue(
                    context = this@WakeWordForegroundService,
                    instruction = command,
                    source = PhoneTaskSource.WakeWord,
                )
                notificationManager.notify(
                    NOTIFICATION_ID,
                    notification("Kitty heard the task", command.take(240)),
                )
            } else {
                analytics.track("voice_command_empty")
                notificationManager.notify(
                    NOTIFICATION_ID,
                    notification("Kitty did not catch that", "Say the wake word and try again."),
                )
            }
            isCapturingCommand = false
            startWakeWordDetection()
        }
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
