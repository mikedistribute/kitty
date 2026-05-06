package com.kitty.agent.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ClaudeCompletionRequest(
    val system: String,
    val messages: List<ClaudeMessage>,
    val model: String = "claude-sonnet-4-5-20250929",
    @SerialName("max_tokens")
    val maxTokens: Int = 1024,
)

@Serializable
data class ClaudeMessage(
    val role: ClaudeRole,
    val content: String,
)

@Serializable
enum class ClaudeRole {
    @SerialName("user")
    User,

    @SerialName("assistant")
    Assistant,
}

@Serializable
data class ClaudeCompletionResponse(
    val text: String,
    val actions: List<AgentAction> = emptyList(),
)

@Serializable
data class AgentRunResult(
    val task: String,
    val snapshotElementCount: Int,
    val assistantText: String,
    val proposedActions: List<AgentAction>,
)
