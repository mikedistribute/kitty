package com.kitty.agent.core.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * Touch-transparent overlay that shows Kitty's current gesture as a blue touch point
 * with a short fading trail.
 */
@Singleton
class TouchVisualizationOverlayWindow @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val main = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService<WindowManager>()
    private var view: TouchVisualizationOverlayView? = null
    private var hideGeneration = 0
    private var warnedAboutPermission = false

    fun showTap(x: Float, y: Float) {
        runOnMain {
            ensureView()?.addTap(x, y)
            scheduleHide(IDLE_HIDE_DELAY_MS)
        }
    }

    fun showLongPress(x: Float, y: Float) {
        runOnMain {
            ensureView()?.addLongPress(x, y)
            scheduleHide(IDLE_HIDE_DELAY_MS + 250L)
        }
    }

    fun showSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
        runOnMain {
            ensureView()?.addSwipe(startX, startY, endX, endY, durationMs)
            scheduleHide(max(IDLE_HIDE_DELAY_MS, durationMs + TRAIL_FADE_MS))
        }
    }

    fun showScroll(up: Boolean, pixels: Int, durationMs: Long) {
        val metrics = context.resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val startY = if (up) metrics.heightPixels * 0.8f else metrics.heightPixels * 0.2f
        val endY = if (up) {
            (startY - pixels).coerceAtLeast(metrics.heightPixels * 0.08f)
        } else {
            (startY + pixels).coerceAtMost(metrics.heightPixels * 0.92f)
        }
        showSwipe(x, startY, x, endY, durationMs)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            main.post(block)
        }
    }

    private fun ensureView(): TouchVisualizationOverlayView? {
        view?.let { return it }
        if (!Settings.canDrawOverlays(context)) {
            if (!warnedAboutPermission) {
                warnedAboutPermission = true
                Log.w(TAG, "Overlay permission missing; skipping touch visualization.")
            }
            return null
        }
        val wm = windowManager ?: return null
        val overlayView = TouchVisualizationOverlayView(context)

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
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        return runCatching {
            wm.addView(overlayView, params)
            view = overlayView
            overlayView
        }.getOrElse { error ->
            Log.w(TAG, "Could not show touch visualization overlay.", error)
            null
        }
    }

    private fun scheduleHide(delayMs: Long) {
        val generation = ++hideGeneration
        main.postDelayed({
            if (generation == hideGeneration) hideOnMain()
        }, delayMs)
    }

    private fun hideOnMain() {
        val current = view ?: return
        val wm = windowManager ?: return
        runCatching { wm.removeViewImmediate(current) }
        view = null
    }

    private companion object {
        private const val TAG = "TouchVisualization"
        private const val IDLE_HIDE_DELAY_MS = 950L
        private const val TRAIL_FADE_MS = 420L
    }
}
