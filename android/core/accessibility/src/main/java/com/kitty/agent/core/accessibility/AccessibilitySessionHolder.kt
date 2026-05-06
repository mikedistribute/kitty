package com.kitty.agent.core.accessibility

import android.view.accessibility.AccessibilityNodeInfo
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

internal object AccessibilitySessionHolder {
    private var serviceRef: WeakReference<KittyAccessibilityService>? = null
    private val nodeCachePerDisplay = ConcurrentHashMap<Int, ConcurrentHashMap<Int, AccessibilityNodeInfo>>()

    var service: KittyAccessibilityService?
        get() = serviceRef?.get()
        set(value) {
            serviceRef = value?.let(::WeakReference)
        }

    fun replaceNodes(displayId: Int, nodes: Map<Int, AccessibilityNodeInfo>) {
        val cache = nodeCachePerDisplay.getOrPut(displayId) { ConcurrentHashMap() }
        cache.clear()
        cache.putAll(nodes)
    }

    fun node(displayId: Int, id: Int): AccessibilityNodeInfo? =
        nodeCachePerDisplay[displayId]?.get(id)

    fun nodes(displayId: Int): Map<Int, AccessibilityNodeInfo> =
        nodeCachePerDisplay[displayId]?.toMap().orEmpty()

    fun clear() {
        nodeCachePerDisplay.values.forEach { it.clear() }
        nodeCachePerDisplay.clear()
        serviceRef?.clear()
        serviceRef = null
    }
}
