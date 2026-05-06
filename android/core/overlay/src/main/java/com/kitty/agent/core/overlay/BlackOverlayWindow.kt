package com.kitty.agent.core.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.content.getSystemService

internal class BlackOverlayWindow(private val context: Context) {
    private val windowManager = context.getSystemService<WindowManager>()
    private var view: View? = null

    fun show(): Boolean {
        if (view != null) return true
        if (!Settings.canDrawOverlays(context)) {
            Log.w(TAG, "Overlay permission not granted; cannot show invisible stage.")
            return false
        }
        val wm = windowManager ?: return false

        val overlay = View(context).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = false
            keepScreenOn = true
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.OPAQUE,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            screenBrightness = MIN_BRIGHTNESS
        }

        return runCatching {
            wm.addView(overlay, params)
            view = overlay
        }.isSuccess
    }

    fun hide() {
        val current = view ?: return
        val wm = windowManager ?: return
        runCatching { wm.removeViewImmediate(current) }
        view = null
    }

    fun isShowing(): Boolean = view != null

    private companion object {
        const val TAG = "BlackOverlayWindow"
        const val MIN_BRIGHTNESS = 0.01f
    }
}
