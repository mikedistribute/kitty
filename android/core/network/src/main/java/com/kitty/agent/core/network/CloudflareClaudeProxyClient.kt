package com.kitty.agent.core.network

import android.util.Log
import com.kitty.agent.core.model.AgentCompletionRequest
import com.kitty.agent.core.model.AgentCompletionResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import javax.inject.Inject

internal class CloudflareClaudeProxyClient @Inject constructor(
    private val config: ClaudeProxyConfig,
    private val httpClient: HttpClient,
) : ClaudeProxyClient {
    override suspend fun send(request: AgentCompletionRequest): AgentCompletionResponse {
        check(config.baseUrl.isNotBlank()) {
            "KITTY_CLAUDE_PROXY_BASE_URL is not configured."
        }

        val endpoint = "${config.baseUrl.trimEnd('/')}/v1/claude/messages"
        val started = System.currentTimeMillis()
        Log.d(TAG, "POST $endpoint messages=${request.messages.size} tools=${request.tools.size}")
        return try {
            val response = httpClient.post(endpoint) {
                contentType(ContentType.Application.Json)
                header("X-Kitty-Platform", "android")
                setBody(request)
            }.body<AgentCompletionResponse>()
            Log.i(
                TAG,
                "Claude proxy response: stop=${response.stopReason} blocks=${response.content.size} " +
                    "elapsedMs=${System.currentTimeMillis() - started}",
            )
            response
        } catch (error: Throwable) {
            Log.e(TAG, "Claude proxy POST failed after ${System.currentTimeMillis() - started}ms", error)
            throw error
        }
    }

    private companion object {
        const val TAG = "Kitty.Proxy"
    }
}
