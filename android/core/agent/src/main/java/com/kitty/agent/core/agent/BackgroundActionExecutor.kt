package com.kitty.agent.core.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import com.kitty.agent.core.accessibility.AccessibilityGateway
import com.kitty.agent.core.model.ActionExecutionChannel
import com.kitty.agent.core.model.ActionResult
import com.kitty.agent.core.model.AgentAction
import com.kitty.agent.core.model.AgentActionType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import javax.inject.Inject

/**
 * Routes each [AgentAction] either to an Android intent or to the accessibility gateway,
 * targeting the default display.
 */
class BackgroundActionExecutor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val accessibilityGateway: AccessibilityGateway,
) {
    suspend fun execute(action: AgentAction): ActionResult {
        return when (action.type) {
            AgentActionType.OpenApp -> openApp(action)
            AgentActionType.OpenUrl -> openUrl(action)
            AgentActionType.ShareText -> shareText(action)
            AgentActionType.Dial -> dial(action)
            AgentActionType.ComposeEmail -> composeEmail(action)
            AgentActionType.Wait -> {
                delay(WAIT_DELAY_MS)
                ActionResult(
                    success = true,
                    message = "Waited for ${WAIT_DELAY_MS / 1000} seconds.",
                    channel = ActionExecutionChannel.Internal,
                )
            }
            AgentActionType.Done -> ActionResult(
                success = true,
                message = action.text ?: "Task marked done.",
                channel = ActionExecutionChannel.Internal,
            )
            AgentActionType.Tap,
            AgentActionType.TapAt,
            AgentActionType.LongPress,
            AgentActionType.TypeText,
            AgentActionType.ScrollUp,
            AgentActionType.ScrollDown,
            AgentActionType.Back,
            AgentActionType.Home,
            -> executeAccessibility(action)
        }
    }

    private suspend fun executeAccessibility(action: AgentAction): ActionResult {
        Log.d(TAG, "Accessibility ${action.type} starting on default display")
        val before = accessibilityGateway.signature()
        val result = accessibilityGateway.perform(action)
        if (!result.success) return result
        if (action.type == AgentActionType.Back || action.type == AgentActionType.Home) {
            return result
        }
        delay(VERIFY_DELAY_MS)
        val after = accessibilityGateway.signature()
        return if (before != after) {
            result.copy(message = "${result.message} Screen changed.")
        } else {
            result.copy(message = "${result.message} No screen change detected yet.")
        }
    }

    private fun openApp(action: AgentAction): ActionResult {
        val query = action.appPackageName?.takeIf { it.isNotBlank() }
            ?: return missing("Open app action needs appPackageName (package or label).")

        val resolved = resolvePackage(query)
        if (resolved == null) {
            Log.w(TAG, "Could not resolve \"$query\" to an installed app.")
            return ActionResult(
                success = false,
                message = "App \"$query\" is not installed. Try a different name, or scroll the app drawer.",
                channel = ActionExecutionChannel.AndroidIntent,
            )
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(resolved.packageName)
            ?: return ActionResult(
                success = false,
                message = "App ${resolved.label} (${resolved.packageName}) has no launcher activity.",
                channel = ActionExecutionChannel.AndroidIntent,
            )

        Log.i(TAG, "Resolved \"$query\" -> ${resolved.label} (${resolved.packageName}); launching.")
        return launchIntent(launchIntent, "Opened app ${resolved.label}.")
    }

    private data class ResolvedApp(val packageName: String, val label: String)

    /**
     * Resolve a Claude-supplied "open app" target. The model may pass either a package name
     * (com.whatsapp) or a friendly label (WhatsApp); we try both and short-circuit when the
     * value is a real package.
     */
    private fun resolvePackage(query: String): ResolvedApp? {
        val pm = context.packageManager
        val trimmed = query.trim()

        if (trimmed.contains('.')) {
            val direct = pm.getLaunchIntentForPackage(trimmed)
            if (direct != null) {
                val label = runCatching {
                    pm.getApplicationLabel(pm.getApplicationInfo(trimmed, 0)).toString()
                }.getOrDefault(trimmed)
                return ResolvedApp(trimmed, label)
            }
        }

        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
        }.getOrDefault(emptyList())

        Log.d(TAG, "resolvePackage: scanning ${installed.size} installed apps for \"$trimmed\".")

        installed.firstOrNull { info ->
            pm.getApplicationLabel(info).toString().equals(trimmed, ignoreCase = true)
        }?.let { return ResolvedApp(it.packageName, pm.getApplicationLabel(it).toString()) }

        installed.firstOrNull { info ->
            pm.getApplicationLabel(info).toString().contains(trimmed, ignoreCase = true)
        }?.let { return ResolvedApp(it.packageName, pm.getApplicationLabel(it).toString()) }

        installed.firstOrNull { info ->
            info.packageName.contains(trimmed, ignoreCase = true)
        }?.let { return ResolvedApp(it.packageName, pm.getApplicationLabel(it).toString()) }

        return null
    }

    private fun openUrl(action: AgentAction): ActionResult {
        val url = action.url?.takeIf { it.isNotBlank() }
            ?: return missing("Open URL action needs url.")
        val normalizedUrl = if (url.startsWith("http://") || url.startsWith("https://")) {
            url
        } else {
            "https://$url"
        }
        return launchIntent(
            Intent(Intent.ACTION_VIEW, Uri.parse(normalizedUrl)),
            "Opened URL $normalizedUrl.",
        )
    }

    private fun shareText(action: AgentAction): ActionResult {
        val text = action.text?.takeIf { it.isNotBlank() }
            ?: return missing("Share text action needs text.")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        return launchIntent(
            Intent.createChooser(intent, "Share with"),
            "Opened Android share sheet.",
        )
    }

    private fun dial(action: AgentAction): ActionResult {
        val phoneNumber = action.phoneNumber?.takeIf { it.isNotBlank() }
            ?: return missing("Dial action needs phoneNumber.")
        return launchIntent(
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phoneNumber")),
            "Opened dialer for $phoneNumber.",
        )
    }

    private fun composeEmail(action: AgentAction): ActionResult {
        val emailAddress = action.emailAddress?.takeIf { it.isNotBlank() }
            ?: return missing("Compose email action needs emailAddress.")
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:$emailAddress")
            putExtra(Intent.EXTRA_SUBJECT, action.subject.orEmpty())
            putExtra(Intent.EXTRA_TEXT, action.text.orEmpty())
        }
        return launchIntent(intent, "Opened email composer for $emailAddress.")
    }

    private fun launchIntent(intent: Intent, successMessage: String): ActionResult {
        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.fold(
            onSuccess = {
                Log.i(TAG, "Intent launched: action=${intent.action}")
                ActionResult(
                    success = true,
                    message = successMessage,
                    channel = ActionExecutionChannel.AndroidIntent,
                )
            },
            onFailure = { error ->
                Log.e(TAG, "Intent launch failed", error)
                ActionResult(
                    success = false,
                    message = error.message ?: "Could not launch Android intent.",
                    channel = ActionExecutionChannel.AndroidIntent,
                )
            },
        )
    }

    private fun missing(message: String): ActionResult {
        return ActionResult(
            success = false,
            message = message,
            channel = ActionExecutionChannel.AndroidIntent,
        )
    }

    private companion object {
        const val TAG = "Kitty.Executor"
        const val WAIT_DELAY_MS = 1_000L
        const val VERIFY_DELAY_MS = 500L
    }
}
