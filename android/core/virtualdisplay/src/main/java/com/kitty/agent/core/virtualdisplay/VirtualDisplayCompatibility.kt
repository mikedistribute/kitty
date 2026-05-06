package com.kitty.agent.core.virtualdisplay

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Registry of packages known to refuse rendering on a non-default display.
 *
 * DRM-protected apps (Netflix), banking apps with FLAG_SECURE, and apps with
 * launchMode="singleInstance" misbehave on virtual displays. The router demotes
 * those tasks to Tier 1.
 */
@Singleton
class VirtualDisplayCompatibility @Inject constructor() {
    private val knownIncompatible = setOf(
        "com.netflix.mediaclient",
        "com.disney.disneyplus",
        "com.amazon.avod.thirdpartyclient",
        "com.google.android.youtube.tv",
    )

    private val bankingPrefixes = setOf(
        "com.chase.",
        "com.bankofamerica.",
        "com.wellsfargo.",
        "com.usbank.",
        "com.citi.",
    )

    fun supports(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        if (packageName in knownIncompatible) return false
        if (bankingPrefixes.any { packageName.startsWith(it) }) return false
        return true
    }
}
