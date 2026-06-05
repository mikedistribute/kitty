package com.kitty.agent.core.accessibility

import android.view.Display
import com.kitty.agent.core.model.ActionResult
import com.kitty.agent.core.model.AgentAction
import com.kitty.agent.core.model.ScreenSnapshot

interface AccessibilityGateway {
    suspend fun snapshot(displayId: Int = Display.DEFAULT_DISPLAY): ScreenSnapshot
    suspend fun perform(action: AgentAction, displayId: Int = Display.DEFAULT_DISPLAY): ActionResult
    suspend fun signature(displayId: Int = Display.DEFAULT_DISPLAY): String

    /** Captures the current screen as a JPEG, or null when unavailable. */
    suspend fun screenshot(): ByteArray?
}
