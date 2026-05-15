package com.kitty.agent.core.overlay

import android.graphics.Color

/** What Kitty is currently doing — drives the dynamic-island label + accent color. */
enum class IslandState(val label: String, val accent: Int) {
    Listening("Listening", Color.rgb(38, 232, 224)),
    Thinking("Thinking", Color.rgb(231, 38, 232)),
    Speaking("Speaking", Color.rgb(255, 176, 32)),
}
