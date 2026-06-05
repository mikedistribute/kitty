package com.kitty.agent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kitty.agent.core.agent.AgentRuntime
import com.kitty.agent.core.data.WakeWordSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MainUiState(
    val draft: String = "",
    val message: String = "Type a task and tap Send. Kitty will work in the background.",
    val recentTasks: List<String> = emptyList(),
    val accessibilityEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val notificationAccessGranted: Boolean = false,
    val alwaysListening: Boolean = false,
    val wakeWordPermissionsGranted: Boolean = false,
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val agentRuntime: AgentRuntime,
    private val wakeWordSettingsRepository: WakeWordSettingsRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MainUiState())
    val state: StateFlow<MainUiState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            wakeWordSettingsRepository.alwaysListening.collect { enabled ->
                mutableState.update { it.copy(alwaysListening = enabled) }
            }
        }
    }

    fun onDraftChange(value: String) {
        mutableState.update { it.copy(draft = value) }
    }

    fun consumeDraft(): String {
        val current = mutableState.value.draft.trim()
        if (current.isBlank()) return ""
        mutableState.update { it.copy(draft = "") }
        return current
    }

    fun onTaskSubmitted(instruction: String) {
        mutableState.update { state ->
            state.copy(
                message = "Sent: ${instruction.take(120)}",
                recentTasks = (listOf(instruction) + state.recentTasks).take(MAX_RECENT_TASKS),
            )
        }
    }

    fun createSmokePlan() {
        mutableState.update { it.copy(message = "Planning…") }
        viewModelScope.launch {
            runCatching {
                agentRuntime.plan("Tell me what is visible on screen and propose the next safe action.")
            }.onSuccess { result ->
                mutableState.update {
                    it.copy(
                        message = "Claude proxy returned ${result.proposedActions.size} action(s) from ${result.snapshotElementCount} visible element(s). ${result.assistantText}",
                    )
                }
            }.onFailure { error ->
                mutableState.update {
                    it.copy(message = error.message ?: "Planning failed.")
                }
            }
        }
    }

    fun setMessage(message: String) {
        mutableState.update { it.copy(message = message) }
    }

    fun updatePrerequisites(
        accessibilityEnabled: Boolean,
        overlayGranted: Boolean,
        notificationAccessGranted: Boolean,
    ) {
        mutableState.update {
            it.copy(
                accessibilityEnabled = accessibilityEnabled,
                overlayGranted = overlayGranted,
                notificationAccessGranted = notificationAccessGranted,
            )
        }
    }

    fun updateWakeWordPermissions(granted: Boolean) {
        mutableState.update { it.copy(wakeWordPermissionsGranted = granted) }
    }

    fun setAlwaysListening(enabled: Boolean) {
        viewModelScope.launch {
            wakeWordSettingsRepository.setAlwaysListening(enabled)
        }
    }

    private companion object {
        const val MAX_RECENT_TASKS = 5
    }
}
