package com.kitty.agent.core.agent

import android.util.Log
import com.kitty.agent.core.overlay.InvisibleStageController
import com.kitty.agent.core.overlay.StageAcquisitionResult
import com.kitty.agent.core.overlay.StagingMode
import com.kitty.agent.core.virtualdisplay.VirtualDisplayManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks the per-task headless resources.
 *
 *   beginTask(mode)  — acquires the invisible overlay if [mode] is Invisible. Idempotent.
 *   endTask()        — releases the invisible overlay. Leaves projection alive.
 *   endSession()     — also releases the overlay. The MediaProjection-backed virtual display
 *                      lifecycle is owned by `KittyProjectionForegroundService`, not by this
 *                      class — Android 14+ requires `getMediaProjection` to be called from a
 *                      foreground service of type `mediaProjection`, which `SessionStaging`
 *                      is not.
 */
@Singleton
class SessionStaging @Inject constructor(
    private val invisibleStageController: InvisibleStageController,
    private val virtualDisplayManager: VirtualDisplayManager,
) {
    @Volatile var mode: StagingMode = StagingMode.Visible
        private set

    fun beginTask(requested: StagingMode) {
        mode = requested
        if (requested != StagingMode.Invisible) return
        when (val result = invisibleStageController.acquire()) {
            is StageAcquisitionResult.Failure -> {
                Log.w(TAG, "Falling back to visible mode: ${result.reason}")
                mode = StagingMode.Visible
            }
            StageAcquisitionResult.Success -> Unit
        }
    }

    fun endTask() {
        invisibleStageController.release()
        mode = StagingMode.Visible
    }

    fun endSession() {
        invisibleStageController.release()
        mode = StagingMode.Visible
    }

    fun isVirtualDisplayActive(): Boolean = virtualDisplayManager.isActive()

    fun virtualDisplayId(): Int? = virtualDisplayManager.displayId()

    fun isInvisibleStageActive(): Boolean = invisibleStageController.isAcquired()

    private companion object {
        const val TAG = "SessionStaging"
    }
}
