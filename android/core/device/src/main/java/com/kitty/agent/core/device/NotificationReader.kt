package com.kitty.agent.core.device

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Formats the phone's active notifications into a short digest the agent can
 * read aloud or reason over.
 */
@Singleton
class NotificationReader @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    /** Whether the user has granted Kitty notification access. */
    fun isAccessGranted(): Boolean = KittyNotificationListenerService.isAccessGranted(context)

    /**
     * A human-readable digest of the current notifications, or a clear message
     * when access is missing, the listener has not connected, or there are none.
     */
    fun readActive(): String {
        if (!isAccessGranted()) {
            return "Notification access is not granted. Ask the user to enable Kitty under " +
                "Settings → Notification access."
        }
        val active = KittyNotificationListenerService.activeNotifications()
            ?: return "Notification access is granted but the listener has not connected yet. " +
                "Ask the user to try again in a moment."

        val lines = mutableListOf<String>()
        for (sbn in active) {
            if (sbn.packageName == context.packageName) continue
            val line = formatNotification(sbn) ?: continue
            lines += "${lines.size + 1}. $line"
            if (lines.size >= MAX_NOTIFICATIONS) break
        }
        return if (lines.isEmpty()) {
            "There are no active notifications right now."
        } else {
            lines.joinToString("\n")
        }
    }

    private fun formatNotification(sbn: StatusBarNotification): String? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val body = bigText.ifBlank { text }
        if (title.isBlank() && body.isBlank()) return null

        return buildString {
            append(appLabel(sbn.packageName))
            if (title.isNotBlank()) append(": ").append(title)
            if (body.isNotBlank()) append(" — ").append(body.take(BODY_LIMIT))
            val whenMs = notification.`when`
            if (whenMs > 0L) append(" (").append(relativeTime(whenMs)).append(")")
        }
    }

    private fun appLabel(packageName: String): String =
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault(packageName.substringAfterLast('.'))

    private fun relativeTime(whenMs: Long): String {
        val diff = System.currentTimeMillis() - whenMs
        if (diff < 60_000L) return "just now"
        val minutes = diff / 60_000L
        if (minutes < 60L) return "${minutes}m ago"
        val hours = minutes / 60L
        if (hours < 24L) return "${hours}h ago"
        return "${hours / 24L}d ago"
    }

    private companion object {
        const val MAX_NOTIFICATIONS = 20
        const val BODY_LIMIT = 160
    }
}
