package com.kitty.agent.core.overlay

import android.content.Context

/**
 * Supplies the running AccessibilityService [Context] when one is bound. Used so the
 * dynamic island can be added as a `TYPE_ACCESSIBILITY_OVERLAY` (renders above the
 * status bar). Returns null when no service is connected, in which case callers fall
 * back to a `TYPE_APPLICATION_OVERLAY`.
 */
interface AccessibilityOverlayContext {
    fun get(): Context?
}
