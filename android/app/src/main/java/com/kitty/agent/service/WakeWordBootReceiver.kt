package com.kitty.agent.service

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.kitty.agent.core.data.WakeWordSettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class WakeWordBootReceiver : BroadcastReceiver() {
    @Inject lateinit var wakeWordSettingsRepository: WakeWordSettingsRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in RESUME_ACTIONS) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val shouldListen = wakeWordSettingsRepository.alwaysListening.first()
                if (shouldListen && context.hasWakeWordPermissions()) {
                    WakeWordForegroundService.start(context)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun Context.hasWakeWordPermissions(): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val hasNotifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        return hasMic && hasNotifications
    }

    private companion object {
        val RESUME_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
