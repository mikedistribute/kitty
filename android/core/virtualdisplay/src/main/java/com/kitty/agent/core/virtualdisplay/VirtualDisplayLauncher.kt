package com.kitty.agent.core.virtualdisplay

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VirtualDisplayLauncher @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val virtualDisplayManager: VirtualDisplayManager,
) {
    fun launchOnVirtualDisplay(intent: Intent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val displayId = virtualDisplayManager.displayId() ?: return false

        val options = ActivityOptions.makeBasic().apply {
            launchDisplayId = displayId
        }

        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_NEW_DOCUMENT,
        )

        return runCatching {
            context.startActivity(intent, options.toBundle())
        }.isSuccess
    }
}
