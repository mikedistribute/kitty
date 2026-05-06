package com.kitty.agent.core.analytics

import com.kitty.agent.core.model.AnalyticsProperties

interface Analytics {
    fun identify(userId: String, properties: AnalyticsProperties = emptyMap())
    fun track(event: String, properties: AnalyticsProperties = emptyMap())
}
