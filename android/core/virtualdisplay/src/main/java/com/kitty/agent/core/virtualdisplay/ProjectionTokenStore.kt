package com.kitty.agent.core.virtualdisplay

import android.content.Intent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds the MediaProjection consent intent for the lifetime of one Kitty session.
 *
 * The system MediaProjection consent dialog returns an `Intent` (resultData) that can
 * be passed to `MediaProjectionManager.getMediaProjection(resultCode, resultData)` exactly
 * once per token. We hold the most recent token in memory and clear it when the session ends.
 */
@Singleton
class ProjectionTokenStore @Inject constructor() {
    @Volatile private var resultCode: Int = 0
    @Volatile private var resultData: Intent? = null

    fun store(resultCode: Int, resultData: Intent) {
        this.resultCode = resultCode
        this.resultData = resultData
    }

    fun take(): TokenSnapshot? {
        val data = resultData ?: return null
        return TokenSnapshot(resultCode, data)
    }

    fun clear() {
        resultCode = 0
        resultData = null
    }

    fun hasToken(): Boolean = resultData != null

    data class TokenSnapshot(val resultCode: Int, val data: Intent)
}
