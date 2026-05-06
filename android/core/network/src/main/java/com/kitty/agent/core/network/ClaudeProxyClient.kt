package com.kitty.agent.core.network

import com.kitty.agent.core.model.ClaudeCompletionRequest
import com.kitty.agent.core.model.ClaudeCompletionResponse

interface ClaudeProxyClient {
    suspend fun complete(request: ClaudeCompletionRequest): ClaudeCompletionResponse
}
