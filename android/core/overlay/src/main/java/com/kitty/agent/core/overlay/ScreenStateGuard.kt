package com.kitty.agent.core.overlay

import android.content.Context
import android.os.PowerManager
import androidx.core.content.getSystemService

internal class ScreenStateGuard(private val context: Context) {
    private var wakeLock: PowerManager.WakeLock? = null

    fun acquire() {
        if (wakeLock?.isHeld == true) return
        val pm = context.getSystemService<PowerManager>() ?: return
        @Suppress("DEPRECATION")
        wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_DIM_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            WAKE_LOCK_TAG,
        ).apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    fun release() {
        val held = wakeLock ?: return
        if (held.isHeld) {
            runCatching { held.release() }
        }
        wakeLock = null
    }

    private companion object {
        const val WAKE_LOCK_TAG = "Kitty:InvisibleStage"
        const val WAKE_LOCK_TIMEOUT_MS = 30 * 60 * 1000L
    }
}
