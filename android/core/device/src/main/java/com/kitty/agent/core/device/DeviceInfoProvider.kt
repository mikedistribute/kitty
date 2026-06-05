package com.kitty.agent.core.device

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Answers questions about the phone's own state — battery, storage, screen,
 * device, time, network — by querying the system directly. No UI navigation,
 * and no runtime permissions: every read here is permission-free (network
 * reads use the install-time ACCESS_NETWORK_STATE / ACCESS_WIFI_STATE grants).
 */
@Singleton
class DeviceInfoProvider @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    /** Returns a digest for [category]; "all" or blank returns every category. */
    fun query(category: String?): String {
        val key = category?.lowercase()?.trim().orEmpty()
        return when (key) {
            "", "all" -> CATEGORIES.joinToString("\n") { cat ->
                "${cat.replaceFirstChar(Char::uppercase)}: ${read(cat)}"
            }
            in CATEGORIES -> read(key)
            else -> "Unknown category '$category'. Available: ${CATEGORIES.joinToString(", ")}, all."
        }
    }

    private fun read(category: String): String = when (category) {
        "battery" -> battery()
        "storage" -> storage()
        "screen" -> screen()
        "device" -> device()
        "time" -> time()
        "network" -> network()
        else -> "n/a"
    }

    private fun battery(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val status = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tempC = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)?.let { it / 10f } ?: 0f
        return buildString {
            append(if (level >= 0) "$level%" else "unknown")
            append(if (charging) ", charging" else ", not charging")
            if (tempC > 0f) append(", ").append(String.format(Locale.US, "%.1f°C", tempC))
        }
    }

    private fun storage(): String {
        val stat = StatFs(Environment.getDataDirectory().absolutePath)
        val total = stat.totalBytes
        val free = stat.availableBytes
        val used = total - free
        val pct = if (total > 0L) (used * 100L / total).toInt() else 0
        return "${formatBytes(used)} used of ${formatBytes(total)} ($pct%), ${formatBytes(free)} free"
    }

    private fun screen(): String {
        val brightnessPct = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) * 100 / 255
        }.getOrNull()
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val dark = night == Configuration.UI_MODE_NIGHT_YES
        return buildString {
            append(if (brightnessPct != null) "brightness $brightnessPct%" else "brightness unknown")
            append(", dark mode ").append(if (dark) "on" else "off")
        }
    }

    private fun device(): String =
        "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), " +
            "${Build.MANUFACTURER} ${Build.MODEL}"

    private fun time(): String {
        val formatted = SimpleDateFormat("EEE yyyy-MM-dd HH:mm z", Locale.getDefault()).format(Date())
        return "$formatted (${TimeZone.getDefault().id})"
    }

    private fun network(): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val transport = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiOn = wifi?.isWifiEnabled == true
        return buildString {
            append(if (online) "connected via $transport" else "no internet connection")
            append(", Wi-Fi ").append(if (wifiOn) "on" else "off")
        }
    }

    private fun formatBytes(bytes: Long): String =
        if (bytes >= 1_000_000_000L) {
            String.format(Locale.US, "%.1f GB", bytes / 1_000_000_000.0)
        } else {
            String.format(Locale.US, "%.0f MB", bytes / 1_000_000.0)
        }

    private companion object {
        val CATEGORIES = listOf("battery", "storage", "screen", "device", "time", "network")
    }
}
