package com.kitty.agent.core.overlay

import android.app.KeyguardManager
import android.content.Context
import androidx.core.content.getSystemService

class KeyguardBypass(private val context: Context) {
    private val keyguard = context.getSystemService<KeyguardManager>()

    fun isLocked(): Boolean = keyguard?.isKeyguardLocked == true

    fun isSecured(): Boolean = keyguard?.isDeviceSecure == true

    fun canBypass(): Boolean = !isSecured() || !isLocked()
}
