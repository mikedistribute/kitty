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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.kitty.agent.app.ui.KittyTheme
import com.kitty.agent.core.accessibility.KittyAccessibilityService
import com.kitty.agent.core.model.PhoneTaskSource
import com.kitty.agent.service.AgentForegroundService
import com.kitty.agent.service.WakeWordForegroundService
import com.kitty.agent.stage.ProjectionRequestActivity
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
                    onExampleTask = ::sendTask,
                    onPlanClicked = viewModel::createSmokePlan,
                    onAlwaysListeningChanged = ::setAlwaysListening,
                    onAccessibilityClicked = ::openAccessibilitySettings,
                    onBatteryClicked = ::openBatterySettings,
                    onOverlayClicked = ::openOverlaySettings,
                    onHeadlessClicked = ::requestHeadlessDisplay,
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

    private fun requestHeadlessDisplay() {
        ProjectionRequestActivity.launch(this)
        viewModel.setMessage("Approve the screen capture prompt to enable headless mode.")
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
    onExampleTask: (String) -> Unit,
    onPlanClicked: () -> Unit,
    onAlwaysListeningChanged: (Boolean) -> Unit,
    onAccessibilityClicked: () -> Unit,
    onBatteryClicked: () -> Unit,
    onOverlayClicked: () -> Unit,
    onHeadlessClicked: () -> Unit,
) {
    var showSettings by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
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
                onAccessibilityClicked = onAccessibilityClicked,
                onOverlayClicked = onOverlayClicked,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                contentPadding = PaddingValues(top = 18.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item {
                    Spacer(modifier = Modifier.height(120.dp))
                }

                item {
                    TaskExamples(
                        examples = remember { defaultTaskExamples },
                        onExampleTask = onExampleTask,
                    )
                }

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
                            onHeadlessClicked = onHeadlessClicked,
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
            color = Color(0xFFEFF6FF),
            border = BorderStroke(1.dp, Color(0xFFD6E4FF)),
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

        DynamicIsland(
            state = state,
            modifier = Modifier.align(Alignment.Center),
        )

        Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(42.dp)
                .clickable(onClick = onSettingsClicked),
            shape = RoundedCornerShape(15.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, Color(0xFFD6E4FF)),
            shadowElevation = 1.dp,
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
private fun DynamicIsland(
    state: MainUiState,
    modifier: Modifier = Modifier,
) {
    val blueGradient = Brush.linearGradient(
        colors = listOf(Color(0xFF2563EB), Color(0xFF38BDF8)),
    )
    Surface(
        modifier = modifier.width(176.dp),
        shape = RoundedCornerShape(999.dp),
        color = Color.Transparent,
        shadowElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier
                .background(blueGradient, RoundedCornerShape(999.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(Color.White.copy(alpha = 0.95f), RoundedCornerShape(999.dp)),
            )
            Text(
                text = islandStatus(state),
                color = Color.White,
                maxLines = 1,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private fun islandStatus(state: MainUiState): String {
    return when {
        !state.wakeWordPermissionsGranted -> "setup needed"
        state.alwaysListening -> "listening..."
        state.message.contains("required", ignoreCase = true) -> "setup needed"
        state.message.contains("Enable", ignoreCase = true) -> "setup needed"
        else -> "streaming..."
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
        color = MaterialTheme.colorScheme.background,
        shadowElevation = 8.dp,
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
    onAccessibilityClicked: () -> Unit,
    onOverlayClicked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val allGood = accessibilityEnabled && overlayGranted
    val bg = if (allGood) Color(0xFFEFF6FF) else Color(0xFFFFF7ED)
    val fg = if (allGood) Color(0xFF1E3A8A) else Color(0xFF9A3412)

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
        color = Color.White.copy(alpha = 0.62f),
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
private fun TaskExamples(
    examples: List<TaskExample>,
    onExampleTask: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle("Tasks")
        examples.forEach { example ->
            TaskExampleRow(example = example, onClick = { onExampleTask(example.instruction) })
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun TaskExampleRow(
    example: TaskExample,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, Color(0xFFD6E4FF)),
        shadowElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(Color(0xFFEFF6FF), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(example.iconRes),
                    contentDescription = null,
                    tint = Color.Unspecified,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = example.instruction,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun TaskBubble(task: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = Color(0xFFEFF6FF),
                shape = RoundedCornerShape(16.dp),
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = task,
            style = MaterialTheme.typography.bodyMedium,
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
    onHeadlessClicked: () -> Unit,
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
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, Color(0xFFD6E4FF)),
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
                    )
                    Text(
                        text = "Say Hey Jarvis from anywhere.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onHeadlessClicked) {
            Text("Enable headless display")
        }
    }
}

private data class TaskExample(
    @param:DrawableRes val iconRes: Int,
    val instruction: String,
)

private val defaultTaskExamples = listOf(
    TaskExample(
        iconRes = R.drawable.ic_battery_24,
        instruction = "Check battery level.",
    ),
    TaskExample(
        iconRes = R.drawable.ic_app_24,
        instruction = "Open Chrome.",
    ),
    TaskExample(
        iconRes = R.drawable.ic_link_24,
        instruction = "Open example.com.",
    ),
    TaskExample(
        iconRes = R.drawable.ic_share_24,
        instruction = "Share the text: Hello from Kitty.",
    ),
    TaskExample(
        iconRes = R.drawable.ic_phone_24,
        instruction = "Dial 1234567890.",
    ),
    TaskExample(
        iconRes = R.drawable.ic_touch_24,
        instruction = "Open WhatsApp and prepare to send hi to Mom.",
    ),
)
