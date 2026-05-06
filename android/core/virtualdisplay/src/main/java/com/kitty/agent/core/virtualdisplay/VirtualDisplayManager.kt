package com.kitty.agent.core.virtualdisplay

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the MediaProjection + VirtualDisplay for a Kitty session.
 *
 * Lifecycle:
 *   start(token)  -> MediaProjection + VirtualDisplay + ImageReader live
 *   stop()        -> torn down, displayId becomes invalid
 *   isActive()    -> true between start() and stop()
 *
 * `displayId()` is the integer to pass to `ActivityOptions.setLaunchDisplayId(...)` and
 * `GestureDescription.Builder().setDisplayId(...)` so that activities render onto, and
 * gestures dispatch onto, the in-memory display.
 */
@Singleton
class VirtualDisplayManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val projectionManager = context.getSystemService<MediaProjectionManager>()
    private val displayManager = context.getSystemService<DisplayManager>()

    @Volatile private var projection: MediaProjection? = null
    @Volatile private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var imageReader: ImageReader? = null

    fun isActive(): Boolean = virtualDisplay != null

    fun displayId(): Int? = virtualDisplay?.display?.displayId

    fun latestImageReader(): ImageReader? = imageReader

    @Synchronized
    fun start(token: ProjectionTokenStore.TokenSnapshot): Boolean {
        if (isActive()) return true
        val pm = projectionManager ?: return false
        val mp = runCatching { pm.getMediaProjection(token.resultCode, token.data) }
            .getOrNull() ?: run {
                Log.w(TAG, "MediaProjectionManager.getMediaProjection returned null.")
                return false
            }

        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stop()
            }
        }, null)

        val metrics = primaryDisplayMetrics()
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        val reader = ImageReader.newInstance(
            width,
            height,
            android.graphics.PixelFormat.RGBA_8888,
            2,
        )

        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION

        val vd = runCatching {
            mp.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                width,
                height,
                density,
                flags,
                reader.surface,
                null,
                null,
            )
        }.getOrNull()

        if (vd == null) {
            reader.close()
            mp.stop()
            Log.w(TAG, "createVirtualDisplay returned null.")
            return false
        }

        projection = mp
        virtualDisplay = vd
        imageReader = reader
        return true
    }

    @Synchronized
    fun stop() {
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { projection?.stop() }
        virtualDisplay = null
        imageReader = null
        projection = null
    }

    private fun primaryDisplayMetrics(): DisplayMetrics {
        val wm = context.getSystemService<WindowManager>()
        val metrics = DisplayMetrics()
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
        } else if (wm != null) {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
        } else {
            metrics.setTo(context.resources.displayMetrics)
        }
        return metrics
    }

    private companion object {
        const val TAG = "VirtualDisplayManager"
        const val VIRTUAL_DISPLAY_NAME = "KittyHeadlessStage"
    }
}
