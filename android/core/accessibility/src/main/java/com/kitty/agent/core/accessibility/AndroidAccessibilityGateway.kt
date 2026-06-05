package com.kitty.agent.core.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.kitty.agent.core.model.ActionExecutionChannel
import com.kitty.agent.core.model.ActionResult
import com.kitty.agent.core.model.AgentAction
import com.kitty.agent.core.model.AgentActionType
import com.kitty.agent.core.model.ScreenSnapshot
import com.kitty.agent.core.overlay.TouchVisualizationOverlayWindow
import kotlinx.coroutines.delay
import javax.inject.Inject

class AndroidAccessibilityGateway @Inject constructor(
    private val touchVisualization: TouchVisualizationOverlayWindow,
) : AccessibilityGateway {
    override suspend fun snapshot(displayId: Int): ScreenSnapshot {
        val service = AccessibilitySessionHolder.service
        if (service == null) {
            Log.w(TAG, "Accessibility service not bound; returning empty snapshot. Has the user enabled Kitty in Settings?")
            return ScreenSnapshot(
                packageName = null,
                activityName = null,
                elements = emptyList(),
            )
        }
        return service.currentSnapshot(displayId)
    }

    override suspend fun signature(displayId: Int): String {
        return AccessibilitySessionHolder.service?.windowSignature().orEmpty()
    }

    override suspend fun screenshot(): ByteArray? {
        val service = AccessibilitySessionHolder.service
        if (service == null) {
            Log.w(TAG, "Accessibility service not bound; cannot capture screenshot.")
            return null
        }
        return service.captureScreenshot()
    }

    override suspend fun perform(action: AgentAction, displayId: Int): ActionResult {
        return when (action.type) {
            AgentActionType.Tap -> performClick(action, displayId)
            AgentActionType.TapAt -> performTapAt(action)
            AgentActionType.LongPress -> performLongClick(action, displayId)
            AgentActionType.TypeText -> performTextInput(action, displayId)
            AgentActionType.ScrollUp -> performScroll(
                action = action,
                displayId = displayId,
                scrollAction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
                direction = ScrollDirection.Up,
            )
            AgentActionType.ScrollDown -> performScroll(
                action = action,
                displayId = displayId,
                scrollAction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
                direction = ScrollDirection.Down,
            )
            AgentActionType.Back -> performGlobalAction("back") {
                AccessibilitySessionHolder.service?.performGlobalAction(
                    AccessibilityService.GLOBAL_ACTION_BACK,
                ) == true
            }
            AgentActionType.Home -> performGlobalAction("home") {
                AccessibilitySessionHolder.service?.performGlobalAction(
                    AccessibilityService.GLOBAL_ACTION_HOME,
                ) == true
            }
            AgentActionType.Wait -> ActionResult(
                success = true,
                message = "Wait requested.",
                channel = ActionExecutionChannel.Internal,
            )
            AgentActionType.OpenApp -> ActionResult(
                success = false,
                message = "Open app should be handled by the intents layer.",
                channel = ActionExecutionChannel.AndroidIntent,
            )
            AgentActionType.OpenUrl,
            AgentActionType.ShareText,
            AgentActionType.Dial,
            AgentActionType.ComposeEmail,
            -> ActionResult(
                success = false,
                message = "${action.type} should be handled by the intents layer.",
                channel = ActionExecutionChannel.AndroidIntent,
            )
            AgentActionType.Done -> ActionResult(
                success = true,
                message = "Task marked done.",
                channel = ActionExecutionChannel.Internal,
            )
        }
    }

    /**
     * Tap with escalation:
     *   1. AccessibilityNodeInfo.performAction(ACTION_CLICK)
     *   2. Wait 100ms, diff window signature.
     *   3. If unchanged, dispatch a physical tap at the node's center.
     * Many apps (RecyclerView items, custom Composables, Flutter, web views) silently
     * ignore accessibility clicks but respond to dispatchGesture taps.
     */
    private suspend fun performClick(action: AgentAction, displayId: Int): ActionResult {
        val node = node(action.targetElementId, displayId) ?: return missingTarget(action, displayId)
        val service = AccessibilitySessionHolder.service ?: return serviceMissing()
        val text = visibleText(node)
        val center = nodeCenter(node)
        if (center != null) {
            touchVisualization.showTap(center.first.toFloat(), center.second.toFloat())
        }

        val before = service.windowSignature()
        val accessibilityClicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        delay(POST_TAP_SETTLE_MS)
        val after = service.windowSignature()
        val changed = before != after && before.isNotEmpty()

        if (accessibilityClicked && changed) {
            Log.i(TAG, "Tap [${action.targetElementId}] '$text' via accessibility; screen changed.")
            return ActionResult(
                success = true,
                message = "Tapped '$text' via accessibility.",
                channel = ActionExecutionChannel.Accessibility,
            )
        }

        if (center == null) {
            Log.w(TAG, "Tap on '$text' had no effect and node has no bounds; cannot escalate.")
            return ActionResult(
                success = false,
                message = "Tap on '$text' did not change the screen and the node has no bounds.",
                channel = ActionExecutionChannel.Accessibility,
            )
        }

        Log.i(TAG, "Accessibility tap on [${action.targetElementId}] '$text' changed nothing — escalating to physical tap at (${center.first}, ${center.second}).")
        val gestureOk = service.dispatchTap(center.first.toFloat(), center.second.toFloat())
        delay(POST_GESTURE_SETTLE_MS)

        return ActionResult(
            success = gestureOk,
            message = if (gestureOk) {
                "Tapped '$text' (escalated to physical gesture)."
            } else {
                "Physical tap on '$text' was cancelled by the system."
            },
            channel = ActionExecutionChannel.Accessibility,
        )
    }

    /**
     * Taps a normalized 0–1000 coordinate read off the screenshot. Used when Claude can
     * see a target in the image that the accessibility tree does not expose as a node.
     */
    private suspend fun performTapAt(action: AgentAction): ActionResult {
        val service = AccessibilitySessionHolder.service ?: return serviceMissing()
        val nx = action.x
        val ny = action.y
        if (nx == null || ny == null) {
            return ActionResult(
                success = false,
                message = "tap_at needs x and y as integers from 0 to 1000.",
                channel = ActionExecutionChannel.Accessibility,
            )
        }
        val metrics = service.resources.displayMetrics
        val px = nx.coerceIn(0, 1000) / 1000f * metrics.widthPixels
        val py = ny.coerceIn(0, 1000) / 1000f * metrics.heightPixels
        touchVisualization.showTap(px, py)

        val ok = service.dispatchTap(px, py)
        delay(POST_GESTURE_SETTLE_MS)
        return ActionResult(
            success = ok,
            message = if (ok) {
                "Tapped screen point ($nx, $ny)."
            } else {
                "Physical tap at ($nx, $ny) was cancelled by the system."
            },
            channel = ActionExecutionChannel.Accessibility,
        )
    }

    private suspend fun performLongClick(action: AgentAction, displayId: Int): ActionResult {
        val node = node(action.targetElementId, displayId) ?: return missingTarget(action, displayId)
        val service = AccessibilitySessionHolder.service ?: return serviceMissing()
        val text = visibleText(node)
        val center = nodeCenter(node)
        if (center != null) {
            touchVisualization.showLongPress(center.first.toFloat(), center.second.toFloat())
        }

        if (node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
            return ActionResult(
                success = true,
                message = "Long-pressed '$text' via accessibility.",
                channel = ActionExecutionChannel.Accessibility,
            )
        }
        val physicalCenter = center ?: return ActionResult(
            success = false,
            message = "Long press failed and node has no bounds.",
            channel = ActionExecutionChannel.Accessibility,
        )
        val ok = service.dispatchLongPress(physicalCenter.first.toFloat(), physicalCenter.second.toFloat())
        return ActionResult(
            success = ok,
            message = if (ok) "Long-pressed '$text' (physical)." else "Long press cancelled.",
            channel = ActionExecutionChannel.Accessibility,
        )
    }

    /**
     * Tap target → wait for IME → type into focused field. The action is expected to provide
     * a target element id pointing to the input field.
     */
    private suspend fun performTextInput(action: AgentAction, displayId: Int): ActionResult {
        val targetId = action.targetElementId
        val text = action.text.orEmpty()
        val service = AccessibilitySessionHolder.service ?: return serviceMissing()

        if (targetId != null) {
            val node = node(targetId, displayId) ?: return missingTarget(action, displayId)
            nodeCenter(node)?.let { center ->
                touchVisualization.showTap(center.first.toFloat(), center.second.toFloat())
            }
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(POST_FOCUS_SETTLE_MS)
        }

        val typed = service.typeIntoFocused(text)
        if (!typed) {
            Log.w(TAG, "typeIntoFocused failed; no editable field is focused.")
            return ActionResult(
                success = false,
                message = "Could not find a focused editable field. Tap an input first.",
                channel = ActionExecutionChannel.Accessibility,
            )
        }
        return ActionResult(
            success = true,
            message = "Typed \"${text.take(40)}\" into focused field.",
            channel = ActionExecutionChannel.Accessibility,
        )
    }

    private suspend fun performScroll(
        action: AgentAction,
        displayId: Int,
        scrollAction: Int,
        direction: ScrollDirection,
    ): ActionResult {
        val service = AccessibilitySessionHolder.service ?: return serviceMissing()
        val node = node(action.targetElementId, displayId)
            ?: firstScrollableNode(displayId)

        val before = service.windowSignature()
        val amount = action.amount?.coerceIn(MIN_SCROLL_PIXELS, MAX_SCROLL_PIXELS)
            ?: DEFAULT_SCROLL_PIXELS
        touchVisualization.showScroll(direction == ScrollDirection.Up, amount, SCROLL_GESTURE_DURATION_MS)
        val accessibilitySuccess = node?.performAction(scrollAction) == true
        delay(POST_SCROLL_SETTLE_MS)
        val after = service.windowSignature()
        if (accessibilitySuccess && before.isNotEmpty() && before != after) {
            return ActionResult(
                success = true,
                message = "Scrolled ${direction.label} via accessibility on display $displayId.",
                channel = ActionExecutionChannel.Accessibility,
            )
        }

        Log.i(TAG, "Accessibility scroll ${direction.label} did not change the screen; escalating to physical swipe amount=$amount.")
        val success = service.dispatchScroll(direction == ScrollDirection.Up, amount, SCROLL_GESTURE_DURATION_MS)
        delay(POST_GESTURE_SETTLE_MS)
        return ActionResult(
            success = success,
            message = if (success) {
                "Scrolled ${direction.label} with physical swipe."
            } else {
                "Scroll ${direction.label} failed; Android cancelled the gesture."
            },
            channel = ActionExecutionChannel.Accessibility,
        )
    }

    private fun node(id: Int?, displayId: Int): AccessibilityNodeInfo? {
        val targetId = id ?: return null
        return AccessibilitySessionHolder.node(displayId, targetId)
            ?: AccessibilitySessionHolder.node(Display.DEFAULT_DISPLAY, targetId)
    }

    private fun firstScrollableNode(displayId: Int): AccessibilityNodeInfo? {
        val onDisplay = AccessibilitySessionHolder.nodes(displayId).values.firstOrNull { it.isScrollable }
        if (onDisplay != null) return onDisplay
        return AccessibilitySessionHolder.nodes(Display.DEFAULT_DISPLAY).values.firstOrNull { it.isScrollable }
    }

    private fun nodeCenter(node: AccessibilityNodeInfo): Pair<Int, Int>? {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty) return null
        return rect.centerX() to rect.centerY()
    }

    private fun visibleText(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString().orEmpty()
        if (text.isNotBlank()) return text
        val desc = node.contentDescription?.toString().orEmpty()
        return desc
    }

    private fun performGlobalAction(name: String, block: () -> Boolean): ActionResult {
        val success = block()
        return ActionResult(
            success = success,
            message = "Global action '$name' ${if (success) "sent" else "failed"}.",
            channel = ActionExecutionChannel.Accessibility,
        )
    }

    private fun missingTarget(action: AgentAction, displayId: Int): ActionResult {
        Log.w(TAG, "No cached node for target ${action.targetElementId} on display $displayId. Cache size on display=${AccessibilitySessionHolder.nodes(displayId).size}")
        return ActionResult(
            success = false,
            message = "No cached accessibility node for target ${action.targetElementId} on display $displayId.",
            channel = ActionExecutionChannel.Accessibility,
        )
    }

    private fun serviceMissing(): ActionResult = ActionResult(
        success = false,
        message = "Accessibility service is not bound. Enable Kitty in Settings → Accessibility.",
        channel = ActionExecutionChannel.Accessibility,
    )

    private companion object {
        const val TAG = "Kitty.Gateway"
        const val POST_TAP_SETTLE_MS = 120L
        const val POST_GESTURE_SETTLE_MS = 200L
        const val POST_FOCUS_SETTLE_MS = 220L
        const val POST_SCROLL_SETTLE_MS = 180L
        const val SCROLL_GESTURE_DURATION_MS = 500L
        const val DEFAULT_SCROLL_PIXELS = 700
        const val MIN_SCROLL_PIXELS = 250
        const val MAX_SCROLL_PIXELS = 1_600
    }

    private enum class ScrollDirection(val label: String) {
        Up("up"),
        Down("down"),
    }
}
