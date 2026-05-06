package com.kitty.agent.core.analytics

import android.content.Context
import com.kitty.agent.core.model.AnalyticsProperties
import com.posthog.PostHog
import com.posthog.android.PostHogAndroid
import com.posthog.android.PostHogAndroidConfig

internal class PostHogAnalytics(
    context: Context,
    config: AnalyticsConfig,
) : Analytics {
    init {
        val postHogConfig = PostHogAndroidConfig(config.apiKey, config.host).apply {
            captureApplicationLifecycleEvents = true
            captureDeepLinks = true
            captureScreenViews = false
        }
        PostHogAndroid.setup(context.applicationContext, postHogConfig)
    }

    override fun identify(userId: String, properties: AnalyticsProperties) {
        PostHog.identify(userId, userProperties = properties)
    }

    override fun track(event: String, properties: AnalyticsProperties) {
        PostHog.capture(event, properties = properties)
    }
}

internal object NoOpAnalytics : Analytics {
    override fun identify(userId: String, properties: AnalyticsProperties) = Unit
    override fun track(event: String, properties: AnalyticsProperties) = Unit
}
