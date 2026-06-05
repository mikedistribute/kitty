package com.kitty.agent.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PhoneTask(
    val id: String,
    val instruction: String,
    val source: PhoneTaskSource,
)

@Serializable
enum class PhoneTaskSource {
    @SerialName("manual")
    Manual,

    @SerialName("wake_word")
    WakeWord,

    @SerialName("trigger")
    Trigger,
}

@Serializable
data class PhoneTaskResult(
    val task: PhoneTask,
    val status: PhoneTaskStatus,
    /** Verbose on-screen status from the final step. Not spoken aloud. */
    val assistantText: String,
    /** Short spoken result line for TTS. Blank when the model gave none. */
    val spokenCompletion: String = "",
    val actionResults: List<ActionResult>,
    val stepsTaken: Int,
)

@Serializable
enum class PhoneTaskStatus {
    @SerialName("completed")
    Completed,

    @SerialName("failed")
    Failed,

    @SerialName("needs_user_visible_ui")
    NeedsUserVisibleUi,

    @SerialName("no_action")
    NoAction,
}
