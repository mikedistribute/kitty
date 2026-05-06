package com.kitty.agent.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ScreenSnapshot(
    val packageName: String?,
    val activityName: String?,
    val elements: List<ScreenElement>,
    val isKeyboardVisible: Boolean = false,
    val formattedHierarchy: String = "",
)

@Serializable
data class ScreenElement(
    val id: Int,
    val text: String?,
    val contentDescription: String?,
    val resourceName: String?,
    val className: String?,
    val bounds: ElementBounds,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
)

@Serializable
data class ElementBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)
