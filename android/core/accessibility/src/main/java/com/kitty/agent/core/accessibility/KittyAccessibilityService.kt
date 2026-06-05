package com.kitty.agent.core.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import com.kitty.agent.core.model.ElementBounds
import com.kitty.agent.core.model.ScreenElement
import com.kitty.agent.core.model.ScreenSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

class KittyAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "KittyAccessibilityService bound by system. Ready to read screens.")
        AccessibilitySessionHolder.service = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        Log.w(TAG, "KittyAccessibilityService unbound. Snapshots will be empty until re-enabled in Settings.")
        AccessibilitySessionHolder.clear()
        super.onDestroy()
    }

    /**
     * Builds a snapshot of the visible UI for a display. Retries up to 5 × 800ms when
     * `rootInActiveWindow` is null — the active window can be in transition right after a
     * `startActivity`, and the first read after launching an app is almost always null.
     */
    suspend fun currentSnapshot(displayId: Int = Display.DEFAULT_DISPLAY): ScreenSnapshot {
        var root: AccessibilityNodeInfo? = null
        repeat(SNAPSHOT_MAX_RETRIES) { attempt ->
            root = rootForDisplay(displayId)
            if (root != null) {
                if (attempt > 0) Log.d(TAG, "Got root after ${attempt + 1} attempts.")
                return@repeat
            }
            if (attempt < SNAPSHOT_MAX_RETRIES - 1) {
                Log.d(TAG, "rootInActiveWindow null on attempt ${attempt + 1}; retrying.")
                delay(SNAPSHOT_RETRY_DELAY_MS)
            }
        }

        val nodes = linkedMapOf<Int, AccessibilityNodeInfo>()
        val elements = mutableListOf<ScreenElement>()
        val hierarchy = StringBuilder()
        val rootNode = root

        if (rootNode != null) {
            walkForLlm(rootNode, indentLevel = 0, builder = hierarchy, nodes = nodes, elements = elements)
        } else {
            Log.w(TAG, "currentSnapshot: no root after retries on displayId=$displayId.")
        }

        AccessibilitySessionHolder.replaceNodes(displayId, nodes)
        val formatted = hierarchy.toString().trimEnd().ifBlank {
            "The screen is empty or has no interactive elements."
        }
        Log.d(TAG, "Snapshot displayId=$displayId package=${rootNode?.packageName} activity=${rootNode?.className} interactive=${elements.size}")

        return ScreenSnapshot(
            packageName = rootNode?.packageName?.toString(),
            activityName = rootNode?.className?.toString(),
            elements = elements,
            formattedHierarchy = formatted,
        )
    }

    /**
     * Cheap fingerprint of the current visible window. Compared before/after a tap to detect
     * whether the screen actually changed. If the signature is unchanged after an accessibility
     * click, the gateway escalates to a physical gesture.
     */
    fun windowSignature(): String {
        val root = rootInActiveWindow ?: return ""
        val builder = StringBuilder()
        appendSignature(root, builder)
        return builder.toString()
    }

    private fun appendSignature(node: AccessibilityNodeInfo, builder: StringBuilder) {
        builder.append(node.className).append('|')
            .append(node.viewIdResourceName.orEmpty()).append('|')
            .append(node.text).append('|')
            .append(node.contentDescription).append(';')
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { appendSignature(it, builder) }
        }
    }

    /**
     * Captures the current screen as a downscaled JPEG via the accessibility screenshot
     * API (Android 11+). No MediaProjection consent dialog is needed — the bound
     * accessibility permission already covers it. Returns null on older devices, when
     * the system throttles back-to-back captures, or on any failure.
     */
    suspend fun captureScreenshot(): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        val result = suspendCancellableCoroutine<ScreenshotResult?> { cont ->
            runCatching {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            if (cont.isActive) cont.resume(screenshot)
                        }

                        override fun onFailure(errorCode: Int) {
                            Log.w(TAG, "takeScreenshot failed code=$errorCode")
                            if (cont.isActive) cont.resume(null)
                        }
                    },
                )
            }.onFailure { error ->
                Log.e(TAG, "takeScreenshot threw", error)
                if (cont.isActive) cont.resume(null)
            }
        } ?: return null

        return withContext(Dispatchers.Default) { encodeScreenshot(result) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun encodeScreenshot(result: ScreenshotResult): ByteArray? {
        val buffer = result.hardwareBuffer
        return try {
            val raw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return null
            val software = raw.copy(Bitmap.Config.ARGB_8888, false)
            raw.recycle()
            if (software == null) return null
            val scaled = downscale(software)
            ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, out)
                scaled.recycle()
                if (scaled !== software) software.recycle()
                out.toByteArray()
            }
        } catch (error: Throwable) {
            Log.e(TAG, "Screenshot encode failed", error)
            null
        } finally {
            buffer.close()
        }
    }

    private fun downscale(bitmap: Bitmap): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= SCREENSHOT_MAX_EDGE_PX) return bitmap
        val scale = SCREENSHOT_MAX_EDGE_PX.toFloat() / longest
        val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }

    /** Dispatch a physical tap at screen coordinates. Returns true if the gesture completed. */
    suspend fun dispatchTap(x: Float, y: Float): Boolean = dispatchSinglePoint(x, y, durationMs = 60L)

    /** Dispatch a long press at screen coordinates. */
    suspend fun dispatchLongPress(x: Float, y: Float): Boolean = dispatchSinglePoint(x, y, durationMs = 600L)

    /**
     * Dispatch a Panda-style physical scroll gesture. `up=true` means the finger moves upward,
     * which is the gesture users make to move forward/down through most lists.
     */
    suspend fun dispatchScroll(up: Boolean, pixels: Int, durationMs: Long = 500L): Boolean {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val startY = if (up) metrics.heightPixels * 0.8f else metrics.heightPixels * 0.2f
        val endY = if (up) {
            (startY - pixels).coerceAtLeast(metrics.heightPixels * 0.08f)
        } else {
            (startY + pixels).coerceAtMost(metrics.heightPixels * 0.92f)
        }
        return dispatchSwipe(x, startY, x, endY, durationMs)
    }

    private suspend fun dispatchSinglePoint(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchBuiltGesture(gesture)
    }

    private suspend fun dispatchSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
    ): Boolean {
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchBuiltGesture(gesture)
    }

    private suspend fun dispatchBuiltGesture(gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            val ok = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(description: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }
                    override fun onCancelled(description: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!ok && cont.isActive) cont.resume(false)
        }
    }

    /** Type into whichever editable field is currently focused. */
    fun typeIntoFocused(text: String): Boolean {
        val focused = findFocusedEditable() ?: return false
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text,
            )
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findFocusedEditable(): AccessibilityNodeInfo? {
        val direct = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (direct != null && direct.isEditable) return direct
        val root = rootInActiveWindow ?: return null
        return walkForFocus(root)
    }

    private fun walkForFocus(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isFocused) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            walkForFocus(child)?.let { return it }
        }
        return null
    }

    private fun rootForDisplay(displayId: Int): AccessibilityNodeInfo? {
        if (displayId == Display.DEFAULT_DISPLAY) {
            return rootInActiveWindow
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return rootInActiveWindow

        val windowsByDisplay = runCatching { windowsOnAllDisplays }.getOrNull()
            ?: return rootInActiveWindow

        val windows: List<AccessibilityWindowInfo> = windowsByDisplay.get(displayId).orEmpty()
        return windows
            .sortedByDescending { it.layer }
            .firstNotNullOfOrNull { it.root }
            ?: rootInActiveWindow
    }

    /**
     * Walks the tree once and produces three things at once:
     *   - `nodes`: only INTERACTIVE nodes get sequential ids.
     *   - `elements`: same set, in `ScreenElement` form for downstream consumers.
     *   - `builder`: an indented hierarchy string for the LLM. Interactive nodes appear as
     *      "[id] text:\"…\" <resource-id> <extra info> <ClassName>". Non-interactive but
     *      semantically meaningful nodes appear as plain text at the same indent.
     *
     * Non-meaningful container nodes pass through without bumping the indent so the LLM
     * sees a compact, readable hierarchy.
     */
    private fun walkForLlm(
        node: AccessibilityNodeInfo,
        indentLevel: Int,
        builder: StringBuilder,
        nodes: MutableMap<Int, AccessibilityNodeInfo>,
        elements: MutableList<ScreenElement>,
    ) {
        if (!node.isVisibleToUser) return

        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        val visibleText = if (text.isNotBlank()) text else desc
        val resourceId = node.viewIdResourceName.orEmpty()
        val className = node.className?.toString().orEmpty()
        val isInteractive = isInteractive(node)
        val isSemantic = visibleText.isNotBlank() || resourceId.isNotBlank()
        val print = isInteractive || isSemantic

        if (print) {
            val indent = "\t".repeat(indentLevel)
            if (isInteractive) {
                val id = elements.size + 1
                nodes[id] = node
                elements += node.toScreenElement(id)
                val extra = describeFlags(node)
                val simpleClass = className.removePrefix("android.widget.").removePrefix("android.view.")
                builder.append(indent)
                    .append('[').append(id).append("] ")
                    .append("text:\"").append(visibleText.replace("\n", " ")).append("\" ")
                    .append('<').append(resourceId).append("> ")
                    .append('<').append(extra).append("> ")
                    .append('<').append(simpleClass).append(">\n")
            } else {
                builder.append(indent).append(visibleText.replace("\n", " ")).append('\n')
            }
        }

        val nextIndent = if (print) indentLevel + 1 else indentLevel
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            walkForLlm(child, nextIndent, builder, nodes, elements)
        }
    }

    private fun isInteractive(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEnabled) return false
        return node.isClickable ||
            node.isLongClickable ||
            node.isCheckable ||
            node.isScrollable ||
            node.isEditable ||
            node.isFocusable
    }

    private fun describeFlags(node: AccessibilityNodeInfo): String {
        val flags = mutableListOf<String>()
        if (node.isCheckable) flags += "checkable"
        if (node.isChecked) flags += "checked"
        if (node.isClickable) flags += "clickable"
        if (node.isEnabled) flags += "enabled"
        if (node.isFocusable) flags += "focusable"
        if (node.isFocused) flags += "focused"
        if (node.isScrollable) flags += "scrollable"
        if (node.isLongClickable) flags += "long clickable"
        if (node.isSelected) flags += "selected"
        if (node.isEditable) flags += "editable"
        return if (flags.isEmpty()) "" else "This element is ${flags.joinToString(", ")}."
    }

    private companion object {
        const val TAG = "Kitty.A11yService"
        const val SNAPSHOT_MAX_RETRIES = 5
        const val SNAPSHOT_RETRY_DELAY_MS = 800L
        const val SCREENSHOT_MAX_EDGE_PX = 1280
        const val SCREENSHOT_JPEG_QUALITY = 80
    }

    private fun AccessibilityNodeInfo.toScreenElement(id: Int): ScreenElement {
        val rect = Rect()
        getBoundsInScreen(rect)
        return ScreenElement(
            id = id,
            text = text?.toString(),
            contentDescription = contentDescription?.toString(),
            resourceName = viewIdResourceName,
            className = className?.toString(),
            bounds = ElementBounds(rect.left, rect.top, rect.right, rect.bottom),
            isClickable = isClickable,
            isEditable = isEditable,
            isScrollable = isScrollable,
        )
    }
}
