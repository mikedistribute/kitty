package com.kitty.agent.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
enum class ClaudeRole {
    @SerialName("user")
    User,

    @SerialName("assistant")
    Assistant,
}

/**
 * One turn in the agent conversation. [content] is a raw JSON value — either a
 * plain string or an array of Anthropic content blocks (text / tool_use /
 * tool_result). Assistant turns are echoed back verbatim, so the app never needs
 * to model every block type.
 */
@Serializable
data class AgentMessage(
    val role: ClaudeRole,
    val content: JsonElement,
)

/** A client-side tool Claude can call. The worker also adds the web_search server tool. */
@Serializable
data class ToolDefinition(
    val name: String,
    val description: String,
    @SerialName("input_schema")
    val inputSchema: JsonElement,
)

/** Request body for the worker's `/v1/claude/messages` tool-use proxy. */
@Serializable
data class AgentCompletionRequest(
    val system: String,
    val messages: List<AgentMessage>,
    val tools: List<ToolDefinition>,
    val model: String = "claude-sonnet-4-5-20250929",
    @SerialName("max_tokens")
    val maxTokens: Int = 2048,
)

/** Native Anthropic Messages response — only the fields Kitty reads. */
@Serializable
data class AgentCompletionResponse(
    @SerialName("stop_reason")
    val stopReason: String? = null,
    val content: List<JsonElement> = emptyList(),
)

/** A `tool_use` block parsed out of an [AgentCompletionResponse]. */
data class ToolCall(
    val id: String,
    val name: String,
    val input: JsonObject,
)

/** Result of a one-shot `plan()` call — used by the debug "what's on screen" view. */
@Serializable
data class AgentRunResult(
    val task: String,
    val snapshotElementCount: Int,
    val assistantText: String,
    val proposedActions: List<AgentAction>,
)
