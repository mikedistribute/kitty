package com.kitty.agent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.kitty.agent.R
import com.kitty.agent.core.virtualdisplay.ProjectionTokenStore
import com.kitty.agent.core.virtualdisplay.VirtualDisplayManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Anchors the MediaProjection lifetime on Android 14+, which requires projection to be
 * tied to a foreground service of type `mediaProjection`. The agent service runs as a
 * `specialUse` type and cannot host the projection itself.
 */
@AndroidEntryPoint
class KittyProjectionForegroundService : Service() {
    @Inject lateinit var projectionTokenStore: ProjectionTokenStore
    @Inject lateinit var virtualDisplayManager: VirtualDisplayManager

    private val notificationManager by lazy {
        getSystemService(NotificationManager::class.java)
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                0
            },
        )

        when (intent?.action) {
            ACTION_STOP -> {
                Log.i(TAG, "ACTION_STOP; tearing down virtual display.")
                virtualDisplayManager.stop()
                projectionTokenStore.clear()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val token = projectionTokenStore.take()
                if (token == null) {
                    Log.w(TAG, "Started without a stored projection token; stopping.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                Log.i(TAG, "Promoting projection token into VirtualDisplay.")
                val started = virtualDisplayManager.start(token)
                // The MediaProjection token is single-use on Android 12+, so consume it whether
                // start() succeeded or not — the user has to re-consent to retry.
                projectionTokenStore.clear()
                if (!started) {
                    Log.e(TAG, "VirtualDisplay start failed; stopping projection service.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                Log.i(TAG, "VirtualDisplay live: displayId=${virtualDisplayManager.displayId()}")
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        virtualDisplayManager.stop()
        super.onDestroy()
    }

    private fun notification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Kitty headless display")
            .setContentText("Kitty can run tasks without taking over your screen.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Kitty headless display",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Used while Kitty runs tasks on a private headless display."
            },
        )
    }

    companion object {
        private const val TAG = "Kitty.Projection"
        private const val CHANNEL_ID = "kitty_projection"
        private const val NOTIFICATION_ID = 2002
        private const val ACTION_STOP = "com.kitty.agent.action.STOP_PROJECTION"

        fun start(context: Context) {
            val intent = Intent(context, KittyProjectionForegroundService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, KittyProjectionForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
