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
import com.kitty.agent.MainActivity
import com.kitty.agent.R
import com.kitty.agent.core.agent.AgentRuntime
import com.kitty.agent.core.analytics.Analytics
import com.kitty.agent.core.model.PhoneTask
import com.kitty.agent.core.model.PhoneTaskSource
import com.kitty.agent.core.model.PhoneTaskStatus
import com.kitty.agent.core.overlay.IslandState
import com.kitty.agent.core.overlay.ListeningOverlayWindow
import com.kitty.agent.core.voice.TextToSpeechClient
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject

@AndroidEntryPoint
class AgentForegroundService : Service() {
    @Inject lateinit var agentRuntime: AgentRuntime
    @Inject lateinit var analytics: Analytics
    @Inject lateinit var listeningOverlay: ListeningOverlayWindow
    @Inject lateinit var textToSpeech: TextToSpeechClient

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val taskQueue = ConcurrentLinkedQueue<PhoneTask>()
    private var processorJob: Job? = null
    private val notificationManager by lazy {
        getSystemService(NotificationManager::class.java)
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Log.i(TAG, "ACTION_STOP received; clearing queue.")
                taskQueue.clear()
                listeningOverlay.hide()
                textToSpeech.stop()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val task = intent.toPhoneTask()
                Log.i(TAG, "Enqueuing task ${task.id} from ${task.source}: \"${task.instruction.take(120)}\"")
                taskQueue.add(task)
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification("Kitty is queued", "Queued ${taskQueue.size} background task(s)."),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    } else {
                        0
                    },
                )
                processQueueIfNeeded()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        listeningOverlay.hide()
        textToSpeech.stop()
        super.onDestroy()
    }

    private fun processQueueIfNeeded() {
        if (processorJob?.isActive == true) return

        processorJob = scope.launch {
            analytics.track("agent_foreground_service_started")
            Log.i(TAG, "Processor loop started. Queue size=${taskQueue.size}.")
            while (true) {
                val task = taskQueue.poll() ?: break
                Log.i(TAG, "Picking task ${task.id} (queue remaining=${taskQueue.size}).")
                notificationManager.notify(
                    NOTIFICATION_ID,
                    notification("Kitty is working", task.instruction.take(240)),
                )

                listeningOverlay.show(IslandState.Thinking)
                Log.i(TAG, "Running task on default display.")

                // Spoken once, when the agent announces what it's about to do.
                var spokenSummary: String? = null
                var summaryJob: Job? = null
                val result = runCatching {
                    agentRuntime.execute(task) { summary ->
                        if (spokenSummary == null && summary.isNotBlank()) {
                            spokenSummary = summary
                            listeningOverlay.setState(IslandState.Speaking, summary)
                            summaryJob = scope.launch {
                                speakSafely(summary)
                                listeningOverlay.setState(IslandState.Thinking)
                            }
                        }
                    }
                }
                if (result.isFailure) {
                    Log.e(TAG, "Task ${task.id} threw", result.exceptionOrNull())
                } else {
                    val r = result.getOrNull()
                    Log.i(TAG, "Task ${task.id} finished status=${r?.status} steps=${r?.stepsTaken} actions=${r?.actionResults?.size}")
                }

                val resultText = result.fold(
                    onSuccess = { taskResult ->
                        taskResult.spokenCompletion.ifBlank { fallbackCompletion(taskResult.status) }
                    },
                    onFailure = { "Sorry, I ran into a problem finishing that." },
                )

                notificationManager.notify(
                    NOTIFICATION_ID,
                    notification("Kitty task finished", resultText.take(240)),
                )

                // Let the spoken intro finish before the result takes over the island.
                summaryJob?.join()

                // Show the result on screen; speak it unless the intro already said it.
                listeningOverlay.setState(IslandState.Speaking, resultText)
                if (resultText.isNotBlank() && resultText != spokenSummary) {
                    speakSafely(resultText)
                }
                delay(RESULT_LINGER_MS)
                listeningOverlay.hide()
            }

            stopSelf()
        }
    }

    private suspend fun speakSafely(text: String) {
        runCatching { textToSpeech.speak(text) }
            .onFailure { Log.w(TAG, "TTS speak failed", it) }
    }

    /** Short spoken line for when the model didn't supply its own `completion`. */
    private fun fallbackCompletion(status: PhoneTaskStatus): String = when (status) {
        PhoneTaskStatus.Completed -> "All done."
        PhoneTaskStatus.Failed -> "Sorry, I couldn't finish that one."
        PhoneTaskStatus.NeedsUserVisibleUi -> "I've gone as far as I can — you'll need to finish on screen."
        PhoneTaskStatus.NoAction -> "There was nothing for me to do."
    }

    private fun Intent?.toPhoneTask(): PhoneTask {
        val source = this?.getStringExtra(EXTRA_SOURCE)?.let { rawSource ->
            runCatching { PhoneTaskSource.valueOf(rawSource) }.getOrNull()
        } ?: PhoneTaskSource.Manual

        return PhoneTask(
            id = this?.getStringExtra(EXTRA_TASK_ID) ?: UUID.randomUUID().toString(),
            instruction = this?.getStringExtra(EXTRA_TASK) ?: DEFAULT_WAKE_TASK,
            source = source,
        )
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
            Intent(this, AgentForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setOngoing(false)
            .addAction(R.drawable.ic_launcher, "Stop", stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Kitty agent tasks",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Background phone-control agent task status."
            },
        )
    }

    companion object {
        private const val CHANNEL_ID = "kitty_agent_tasks"
        private const val NOTIFICATION_ID = 2001
        private const val ACTION_STOP = "com.kitty.agent.action.STOP_AGENT"
        private const val EXTRA_TASK = "com.kitty.agent.extra.TASK"
        private const val EXTRA_TASK_ID = "com.kitty.agent.extra.TASK_ID"
        private const val EXTRA_SOURCE = "com.kitty.agent.extra.SOURCE"
        private const val TAG = "Kitty.AgentService"
        /** How long the finished-task result stays on screen after it's spoken. */
        private const val RESULT_LINGER_MS = 3500L
        private const val DEFAULT_WAKE_TASK =
            "The wake word was detected. Inspect the current visible screen and prepare to help the user control the phone."

        fun startFromWakeWord(context: Context) {
            enqueue(context, DEFAULT_WAKE_TASK, PhoneTaskSource.WakeWord)
        }

        fun enqueue(
            context: Context,
            instruction: String,
            source: PhoneTaskSource = PhoneTaskSource.Manual,
        ) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                putExtra(EXTRA_TASK_ID, UUID.randomUUID().toString())
                putExtra(EXTRA_TASK, instruction)
                putExtra(EXTRA_SOURCE, source.name)
            }
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }
    }
}
