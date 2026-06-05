package com.kitty.agent.core.network

import com.kitty.agent.core.model.AgentCompletionRequest
import com.kitty.agent.core.model.AgentCompletionResponse

interface ClaudeProxyClient {
    /** Sends one turn of the tool-use conversation and returns the native Anthropic response. */
    suspend fun send(request: AgentCompletionRequest): AgentCompletionResponse
}
