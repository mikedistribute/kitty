package com.kitty.agent.core.virtualdisplay

import android.view.Display
import javax.inject.Inject
import javax.inject.Singleton

enum class DisplayTier {
    /** Tier 2: in-memory virtual display, user does not see the work. */
    Virtual,

    /** Tier 1: real default display, hidden behind a black overlay. */
    InvisibleForeground,

    /** Tier 0: real default display, visible to the user. */
    Default,
}

data class DisplayRoute(
    val tier: DisplayTier,
    val displayId: Int,
)

@Singleton
class DisplayRouter @Inject constructor(
    private val virtualDisplayManager: VirtualDisplayManager,
    private val compatibility: VirtualDisplayCompatibility,
) {
    /**
     * Pick the highest tier the system can serve right now for [packageName].
     * If [packageName] is unknown, falls back to invisible foreground (Tier 1).
     */
    fun route(packageName: String?): DisplayRoute {
        val virtualId = virtualDisplayManager.displayId()
        if (virtualId != null && compatibility.supports(packageName)) {
            return DisplayRoute(DisplayTier.Virtual, virtualId)
        }
        return DisplayRoute(DisplayTier.InvisibleForeground, Display.DEFAULT_DISPLAY)
    }
}
