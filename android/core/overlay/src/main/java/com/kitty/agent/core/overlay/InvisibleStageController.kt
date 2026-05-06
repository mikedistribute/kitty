package com.kitty.agent.core.overlay

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

enum class StageAcquisitionFailure {
    OverlayPermissionMissing,
    KeyguardSecuredAndLocked,
    Unknown,
}

sealed interface StageAcquisitionResult {
    data object Success : StageAcquisitionResult
    data class Failure(val reason: StageAcquisitionFailure) : StageAcquisitionResult
}

@Singleton
class InvisibleStageController @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val keyguardBypass: KeyguardBypass,
) {
    private val main = Handler(Looper.getMainLooper())
    private val overlay = BlackOverlayWindow(context)
    private val screenGuard = ScreenStateGuard(context)

    @Volatile private var acquired = false

    fun isAcquired(): Boolean = acquired

    fun canAcquire(): StageAcquisitionResult {
        if (!Settings.canDrawOverlays(context)) {
            return StageAcquisitionResult.Failure(StageAcquisitionFailure.OverlayPermissionMissing)
        }
        if (!keyguardBypass.canBypass()) {
            return StageAcquisitionResult.Failure(StageAcquisitionFailure.KeyguardSecuredAndLocked)
        }
        return StageAcquisitionResult.Success
    }

    fun acquire(): StageAcquisitionResult {
        val precheck = canAcquire()
        if (precheck !is StageAcquisitionResult.Success) return precheck
        if (acquired) return StageAcquisitionResult.Success

        screenGuard.acquire()
        val shown = runOnMain { overlay.show() }
        if (!shown) {
            screenGuard.release()
            return StageAcquisitionResult.Failure(StageAcquisitionFailure.Unknown)
        }
        acquired = true
        return StageAcquisitionResult.Success
    }

    fun release() {
        if (!acquired) return
        runOnMain { overlay.hide() }
        screenGuard.release()
        acquired = false
    }

    private fun <T> runOnMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: T? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        main.post {
            result = block()
            latch.countDown()
        }
        latch.await()
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
