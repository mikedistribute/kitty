package com.kitty.agent

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.kitty.agent.app.ui.KittyTheme
import com.kitty.agent.core.accessibility.KittyAccessibilityService
import com.kitty.agent.core.device.KittyNotificationListenerService
import com.kitty.agent.core.model.PhoneTaskSource
import com.kitty.agent.service.AgentForegroundService
import com.kitty.agent.service.WakeWordForegroundService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (requiredWakeWordPermissions().all { grants[it] == true || isGranted(it) }) {
            enableAlwaysListening()
        } else {
            viewModel.setMessage("Microphone and notification permissions are required for wake word listening.")
            viewModel.setAlwaysListening(false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPrerequisites()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    if (state.alwaysListening && requiredWakeWordPermissions().all(::isGranted)) {
                        WakeWordForegroundService.start(this@MainActivity)
                    }
                }
            }
        }
        setContent {
            KittyTheme {
                val state by viewModel.state.collectAsState()
                MainScreen(
                    state = state,
                    onDraftChange = viewModel::onDraftChange,
                    onSendTask = ::sendTypedTask,
                    onPlanClicked = viewModel::createSmokePlan,
                    onAlwaysListeningChanged = ::setAlwaysListening,
                    onAccessibilityClicked = ::openAccessibilitySettings,
                    onBatteryClicked = ::openBatterySettings,
                    onOverlayClicked = ::openOverlaySettings,
                    onNotificationsClicked = ::openNotificationAccessSettings,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPrerequisites()
    }

    private fun refreshPrerequisites() {
        val wakeWordPermissionsGranted = requiredWakeWordPermissions().all(::isGranted)
        viewModel.updatePrerequisites(
            accessibilityEnabled = isAccessibilityServiceEnabled(),
            overlayGranted = Settings.canDrawOverlays(this),
            notificationAccessGranted = KittyNotificationListenerService.isAccessGranted(this),
        )
        viewModel.updateWakeWordPermissions(wakeWordPermissionsGranted)
        if (viewModel.state.value.alwaysListening && wakeWordPermissionsGranted) {
            WakeWordForegroundService.start(this)
        }
    }

    private fun sendTypedTask() {
        val instruction = viewModel.consumeDraft()
        if (instruction.isBlank()) {
            viewModel.setMessage("Type a task first.")
            return
        }
        sendTask(instruction)
    }

    private fun sendTask(instruction: String) {
        val cleanedInstruction = instruction.trim()
        if (cleanedInstruction.isBlank()) {
            viewModel.setMessage("Choose or type a task first.")
            return
        }
        if (!isAccessibilityServiceEnabled()) {
            viewModel.setMessage("Enable Kitty in Settings -> Accessibility so it can see the screen.")
            openAccessibilitySettings()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            viewModel.setMessage("Allow overlay so Kitty can show the listening glow.")
            openOverlaySettings()
            return
        }
        AgentForegroundService.enqueue(
            context = this,
            instruction = cleanedInstruction,
            source = PhoneTaskSource.Manual,
        )
        viewModel.onTaskSubmitted(cleanedInstruction)
        goHome()
    }

    private fun goHome() {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        startActivity(home)
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(this, KittyAccessibilityService::class.java)
        val expectedFlat = expected.flattenToString()
        val expectedShort = expected.flattenToShortString()
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        return enabled.split(':').any { entry ->
            entry.equals(expectedFlat, ignoreCase = true) ||
                entry.equals(expectedShort, ignoreCase = true)
        }
    }

    private fun setAlwaysListening(enabled: Boolean) {
        if (enabled) {
            requestWakeWordAndStart()
        } else {
            viewModel.setAlwaysListening(false)
            WakeWordForegroundService.stop(this)
            viewModel.setMessage("Always listening paused.")
        }
    }

    private fun requestWakeWordAndStart() {
        val missingPermissions = requiredWakeWordPermissions().filterNot(::isGranted)
        if (missingPermissions.isEmpty()) {
            enableAlwaysListening()
        } else {
            permissionLauncher.launch(missingPermissions.toTypedArray())
        }
    }

    private fun enableAlwaysListening() {
        viewModel.setAlwaysListening(true)
        WakeWordForegroundService.start(this)
        viewModel.updateWakeWordPermissions(true)
        viewModel.setMessage("Listening for Hey Jarvis.")
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openBatterySettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
        } else {
            Intent(Settings.ACTION_SETTINGS)
        }
        runCatching { startActivity(intent) }.onFailure {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun openNotificationAccessSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }.onFailure {
            viewModel.setMessage("Open Settings → Notification access and enable Kitty.")
            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    private fun openOverlaySettings() {
        if (Settings.canDrawOverlays(this)) {
            viewModel.setMessage("Overlay permission already granted.")
            return
        }
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }.onFailure {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun requiredWakeWordPermissions(): List<String> {
        return buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }
}

@Composable
private fun MainScreen(
    state: MainUiState,
    onDraftChange: (String) -> Unit,
    onSendTask: () -> Unit,
    onPlanClicked: () -> Unit,
    onAlwaysListeningChanged: (Boolean) -> Unit,
    onAccessibilityClicked: () -> Unit,
    onBatteryClicked: () -> Unit,
    onOverlayClicked: () -> Unit,
    onNotificationsClicked: () -> Unit,
) {
    var showSettings by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF061011),
                            Color(0xFF050707),
                            Color(0xFF0A0905),
                        ),
                    ),
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                TopChrome(
                    state = state,
                    onLogoClicked = { onAlwaysListeningChanged(!state.alwaysListening) },
                    onSettingsClicked = { showSettings = !showSettings },
                )

                PrerequisiteBanner(
                    accessibilityEnabled = state.accessibilityEnabled,
                    overlayGranted = state.overlayGranted,
                    notificationAccessGranted = state.notificationAccessGranted,
                    onAccessibilityClicked = onAccessibilityClicked,
                    onOverlayClicked = onOverlayClicked,
                    onNotificationsClicked = onNotificationsClicked,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    contentPadding = PaddingValues(top = 28.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (state.recentTasks.isNotEmpty()) {
                        item {
                            SectionTitle("Recent")
                        }
                        items(state.recentTasks) { task ->
                            TaskBubble(task)
                        }
                    }

                    if (showSettings) {
                        item {
                            SettingsButtons(
                                onPlanClicked = onPlanClicked,
                                alwaysListening = state.alwaysListening,
                                onAlwaysListeningChanged = onAlwaysListeningChanged,
                                onAccessibilityClicked = onAccessibilityClicked,
                                onBatteryClicked = onBatteryClicked,
                                onOverlayClicked = onOverlayClicked,
                                onNotificationsClicked = onNotificationsClicked,
                            )
                        }
                    }
                }

                BottomComposer(
                    draft = state.draft,
                    onDraftChange = onDraftChange,
                    onSend = onSendTask,
                )
            }
        }
    }
}

@Composable
private fun TopChrome(
    state: MainUiState,
    onLogoClicked: () -> Unit,
    onSettingsClicked: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Surface(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(42.dp)
                .clickable(onClick = onLogoClicked),
            shape = RoundedCornerShape(15.dp),
            color = Color(0xFF050707),
            border = BorderStroke(1.dp, Color(0x5538F5EA)),
            shadowElevation = 6.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_launcher),
                    contentDescription = "Kitty",
                    tint = Color.Unspecified,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(42.dp)
                .clickable(onClick = onSettingsClicked),
            shape = RoundedCornerShape(15.dp),
            color = Color(0xFF0B1010),
            border = BorderStroke(1.dp, Color(0x3338F5EA)),
            shadowElevation = 6.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings_24),
                    contentDescription = "Settings",
                    tint = Color.Unspecified,
                    modifier = Modifier.size(23.dp),
                )
            }
        }
    }
}

@Composable
private fun BottomComposer(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding(),
        color = Color(0xEE050707),
        shadowElevation = 14.dp,
    ) {
        ChatInput(
            draft = draft,
            onDraftChange = onDraftChange,
            onSend = onSend,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun PrerequisiteBanner(
    accessibilityEnabled: Boolean,
    overlayGranted: Boolean,
    notificationAccessGranted: Boolean,
    onAccessibilityClicked: () -> Unit,
    onOverlayClicked: () -> Unit,
    onNotificationsClicked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val allGood = accessibilityEnabled && overlayGranted && notificationAccessGranted
    val bg = if (allGood) Color(0x3326E8E0) else Color(0x33FFB020)
    val fg = if (allGood) Color(0xFF26E8E0) else Color(0xFFFFB020)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(bg, shape = RoundedCornerShape(18.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SetupChip(
                label = "Accessibility",
                granted = accessibilityEnabled,
                onFix = onAccessibilityClicked,
                fg = fg,
                modifier = Modifier.weight(1f),
            )
            SetupChip(
                label = "Overlay",
                granted = overlayGranted,
                onFix = onOverlayClicked,
                fg = fg,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SetupChip(
                label = "Notifications",
                granted = notificationAccessGranted,
                onFix = onNotificationsClicked,
                fg = fg,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun SetupChip(
    label: String,
    granted: Boolean,
    onFix: () -> Unit,
    fg: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clickable(enabled = !granted, onClick = onFix),
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF070B0B).copy(alpha = 0.82f),
        border = BorderStroke(1.dp, fg.copy(alpha = if (granted) 0.28f else 0.42f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (granted) "OK" else "Fix",
                color = fg,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = fg,
            )
        }
    }
}

@Composable
private fun ChatInput(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = onDraftChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text("Describe a phone task...") },
            shape = RoundedCornerShape(20.dp),
            singleLine = false,
            maxLines = 3,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color(0xFFEAF1F0),
                unfocusedTextColor = Color(0xFFEAF1F0),
                focusedContainerColor = Color(0xFF0B1010),
                unfocusedContainerColor = Color(0xFF0B1010),
                focusedBorderColor = Color(0xFF26E8E0),
                unfocusedBorderColor = Color(0x3326E8E0),
                cursorColor = Color(0xFF26E8E0),
                focusedPlaceholderColor = Color(0x88EAF1F0),
                unfocusedPlaceholderColor = Color(0x66EAF1F0),
            ),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                imeAction = ImeAction.Send,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onSend = { onSend() },
            ),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Button(
            onClick = onSend,
            modifier = Modifier.size(56.dp),
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF26E8E0),
                contentColor = Color(0xFF031616),
            ),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_send_24),
                contentDescription = "Run task",
                tint = Color.Unspecified,
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = Color(0xFFEAF1F0),
    )
}

@Composable
private fun TaskBubble(task: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = Color(0x2212D6CF),
                shape = RoundedCornerShape(16.dp),
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = task,
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFEAF1F0),
        )
    }
}

@Composable
private fun SettingsButtons(
    onPlanClicked: () -> Unit,
    alwaysListening: Boolean,
    onAlwaysListeningChanged: (Boolean) -> Unit,
    onAccessibilityClicked: () -> Unit,
    onBatteryClicked: () -> Unit,
    onOverlayClicked: () -> Unit,
    onNotificationsClicked: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onPlanClicked) {
            Text("Create smoke plan")
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF0B1010),
            border = BorderStroke(1.dp, Color(0x3326E8E0)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Always listening",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFEAF1F0),
                    )
                    Text(
                        text = "Say Hey Jarvis from anywhere.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFAAB7B5),
                    )
                }
                Switch(
                    checked = alwaysListening,
                    onCheckedChange = onAlwaysListeningChanged,
                )
            }
        }
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onAccessibilityClicked) {
            Text("Open accessibility settings")
        }
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onBatteryClicked) {
            Text("Allow background battery")
        }
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onOverlayClicked) {
            Text("Allow overlay")
        }
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onNotificationsClicked) {
            Text("Allow notification access")
        }
    }
}

