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

/**
 * Dynamic-island overlay window. Renders two pills at the top of the screen that hug
 * the camera cutout while Kitty is active.
 *
 * Touch-transparent: the user can keep tapping through it to interact with what's underneath.
 */
@Singleton
class ListeningOverlayWindow @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val main = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService<WindowManager>()
    private var view: ListeningOverlayView? = null

    fun show(state: IslandState = IslandState.Listening, label: String = state.label): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return showOnMain(state, label)
        var result = false
        val latch = java.util.concurrent.CountDownLatch(1)
        main.post {
            result = showOnMain(state, label)
            latch.countDown()
        }
        latch.await()
        return result
    }

    fun hide() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            hideOnMain()
        } else {
            main.post(::hideOnMain)
        }
    }

    /** Update the state (label + accent) on an already-shown overlay. No-op if hidden. */
    fun setState(state: IslandState, label: String? = null) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            view?.setState(state, label)
        } else {
            main.post { view?.setState(state, label) }
        }
    }

    /** Update just the visible label without changing the state/accent. */
    fun update(label: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            view?.setLabel(label)
        } else {
            main.post { view?.setLabel(label) }
        }
    }

    fun isShowing(): Boolean = view != null

    private fun showOnMain(state: IslandState, label: String): Boolean {
        if (view != null) {
            view?.setState(state, label)
            return true
        }
        if (!Settings.canDrawOverlays(context)) {
            Log.w(TAG, "Overlay permission missing; skipping listening overlay.")
            return false
        }
        val wm = windowManager ?: return false

        val overlayView = ListeningOverlayView(context, initialState = state, initialLabel = label)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        return runCatching {
            wm.addView(overlayView, params)
            view = overlayView
        }.isSuccess
    }

    private fun hideOnMain() {
        val current = view ?: return
        val wm = windowManager ?: return
        runCatching { wm.removeViewImmediate(current) }
        view = null
    }

    private companion object {
        const val TAG = "ListeningOverlayWindow"
    }
}
