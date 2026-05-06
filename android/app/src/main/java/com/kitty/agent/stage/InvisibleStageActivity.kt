package com.kitty.agent.stage

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import androidx.core.content.getSystemService

/**
 * Transparent activity that exists only to satisfy two Android constraints:
 *  1. Foreground services cannot dismiss the keyguard or turn the screen on by themselves.
 *  2. To launch another activity onto a virtual display from a service, the service must
 *     either be the device-default-launcher or proxy through a real Activity context.
 *
 * The service starts this activity, which immediately wakes the screen, requests keyguard
 * dismissal, optionally forwards a launch intent, and then finishes.
 */
class InvisibleStageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }

        getSystemService<KeyguardManager>()?.let { km ->
            if (km.isKeyguardLocked && !km.isDeviceSecure) {
                @Suppress("DEPRECATION")
                km.requestDismissKeyguard(this, null)
            }
        }

        val forwardIntent = IntentCompat.getParcelableExtra(intent, EXTRA_FORWARD_INTENT, Intent::class.java)
        if (forwardIntent != null) {
            forwardIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(forwardIntent) }
        }

        Handler(Looper.getMainLooper()).postDelayed(::finish, FINISH_DELAY_MS)
    }

    companion object {
        private const val FINISH_DELAY_MS = 200L
        private const val EXTRA_FORWARD_INTENT = "com.kitty.agent.extra.FORWARD_INTENT"

        fun start(context: Context, forwardIntent: Intent? = null) {
            val intent = Intent(context, InvisibleStageActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                if (forwardIntent != null) {
                    putExtra(EXTRA_FORWARD_INTENT, forwardIntent)
                }
            }
            context.startActivity(intent)
        }
    }
}
