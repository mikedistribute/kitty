package com.kitty.agent.core.device

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Lets Kitty read the phone's active notifications so it can answer questions
 * like "what did I miss?" without pulling down the notification shade.
 *
 * The user enables this once in Settings → Notification access. The system owns
 * the service lifecycle; the live instance is exposed statically so
 * [NotificationReader] can read from it.
 */
class KittyNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Log.i(TAG, "Notification listener connected.")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
        Log.i(TAG, "Notification listener disconnected.")
    }

    companion object {
        private const val TAG = "Kitty.NotifListener"

        @Volatile
        private var instance: KittyNotificationListenerService? = null

        /** True once the system has bound and connected the listener. */
        fun isConnected(): Boolean = instance != null

        /** True when the user has enabled Kitty under Settings → Notification access. */
        fun isAccessGranted(context: Context): Boolean {
            val expected = ComponentName(context, KittyNotificationListenerService::class.java)
                .flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ).orEmpty()
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }

        /** Current active notifications, or null when the listener is not connected. */
        fun activeNotifications(): Array<StatusBarNotification>? =
            runCatching { instance?.activeNotifications }
                .onFailure { Log.w(TAG, "Could not read active notifications", it) }
                .getOrNull()
    }
}
