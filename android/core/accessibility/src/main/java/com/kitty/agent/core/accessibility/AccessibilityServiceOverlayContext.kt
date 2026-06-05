package com.kitty.agent.core.accessibility

import android.content.Context
import com.kitty.agent.core.overlay.AccessibilityOverlayContext
import javax.inject.Inject

class AccessibilityServiceOverlayContext @Inject constructor() :
    AccessibilityOverlayContext {
    override fun get(): Context? = AccessibilitySessionHolder.service
}
