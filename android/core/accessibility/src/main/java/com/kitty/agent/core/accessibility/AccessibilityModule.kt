package com.kitty.agent.core.accessibility

import com.kitty.agent.core.overlay.AccessibilityOverlayContext
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AccessibilityModule {
    @Binds
    @Singleton
    abstract fun bindAccessibilityGateway(
        gateway: AndroidAccessibilityGateway,
    ): AccessibilityGateway

    @Binds
    @Singleton
    abstract fun bindAccessibilityOverlayContext(
        context: AccessibilityServiceOverlayContext,
    ): AccessibilityOverlayContext
}
