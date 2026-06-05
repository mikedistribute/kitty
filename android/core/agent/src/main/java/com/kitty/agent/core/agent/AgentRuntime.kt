package com.kitty.agent.core.agent

import android.util.Base64
import android.util.Log
import com.kitty.agent.core.accessibility.AccessibilityGateway
import com.kitty.agent.core.analytics.Analytics
import com.kitty.agent.core.device.DeviceInfoProvider
import com.kitty.agent.core.device.NotificationReader
import com.kitty.agent.core.model.ActionResult
import com.kitty.agent.core.model.AgentAction
import com.kitty.agent.core.model.AgentCompletionRequest
import com.kitty.agent.core.model.AgentMessage
import com.kitty.agent.core.model.AgentRunResult
import com.kitty.agent.core.model.ClaudeRole
import com.kitty.agent.core.model.PhoneTask
import com.kitty.agent.core.model.PhoneTaskResult
import com.kitty.agent.core.model.PhoneTaskStatus
import com.kitty.agent.core.model.ScreenSnapshot
import com.kitty.agent.core.model.ToolCall
import com.kitty.agent.core.network.ClaudeProxyClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject

/**
 * Drives the agent as a native Anthropic tool-use loop.
 *
 * The app owns the conversation: each turn is sent to the worker, Claude either
 * answers (questions, optionally via the web_search server tool) or calls
 * `control_phone`. Phone actions run on-device and their result, the fresh
 * screen tree, and a screenshot go back as a `tool_result`. Older screenshots
 * are pruned from history so only the current screen is ever in context.
 */
class AgentRuntime @Inject constructor(
    private val accessibilityGateway: AccessibilityGateway,
    private val claudeProxyClient: ClaudeProxyClient,
    private val backgroundActionExecutor: BackgroundActionExecutor,
    private val deviceInfoProvider: DeviceInfoProvider,
    private val notificationReader: NotificationReader,
    private val analytics: Analytics,
    private val json: Json,
) {
    /** Client tools offered to Claude every turn. */
    private val tools = listOf(
        AgentTools.controlPhone,
        AgentTools.getDeviceInfo,
        AgentTools.getNotifications,
    )
    /** One-shot plan for the debug "what's on screen" view. */
    suspend fun plan(task: String): AgentRunResult {
        analytics.track("agent_task_started", mapOf("entrypoint" to "manual"))

        val snapshot = accessibilityGateway.snapshot()
        val turn = claudeProxyClient.send(
            AgentCompletionRequest(
                system = SYSTEM_PROMPT,
                messages = listOf(userMessage(initialPrompt(task, snapshot), accessibilityGateway.screenshot())),
                tools = tools,
            ),
        )
        val actions = extractToolCalls(turn.content).mapNotNull { decodeAction(it.input) }
        return AgentRunResult(
            task = task,
            snapshotElementCount = snapshot.elements.size,
            assistantText = extractText(turn.content),
            proposedActions = actions,
        )
    }

    /**
     * Runs a task to completion.
     *
     * [onSummary] fires at most once, with Claude's short spoken intro from the
     * first turn. The spoken result is returned as [PhoneTaskResult.spokenCompletion].
     */
    suspend fun execute(
        task: PhoneTask,
        maxSteps: Int = DEFAULT_MAX_STEPS,
        onSummary: ((String) -> Unit)? = null,
    ): PhoneTaskResult {
        Log.i(TAG, "execute() task=${task.id} source=${task.source} instruction=\"${task.instruction.take(120)}\"")
        analytics.track("phone_task_started", mapOf("source" to task.source.name.lowercase()))

        val messages = mutableListOf<AgentMessage>()
        messages += userMessage(
            initialPrompt(task.instruction, accessibilityGateway.snapshot()),
            accessibilityGateway.screenshot(),
        )

        val actionResults = mutableListOf<ActionResult>()
        var spokenSummary = ""
        var spokenCompletion = ""
        var steps = 0

        while (steps < maxSteps) {
            steps++
            val turn = runCatching {
                claudeProxyClient.send(
                    AgentCompletionRequest(
                        system = SYSTEM_PROMPT,
                        messages = prunedForRequest(messages),
                        tools = tools,
                    ),
                )
            }.onFailure { Log.e(TAG, "Claude proxy call failed on turn $steps", it) }.getOrThrow()

            val assistantText = extractText(turn.content)
            val toolCalls = extractToolCalls(turn.content)
            Log.i(
                TAG,
                "Turn $steps: stop=${turn.stopReason} toolCalls=${toolCalls.size} " +
                    "text=\"${assistantText.take(160)}\"",
            )

            // The first spoken line is the intro. Surfaced once, for TTS.
            if (spokenSummary.isBlank() && assistantText.isNotBlank()) {
                spokenSummary = assistantText
                onSummary?.invoke(assistantText)
            }

            // Echo the assistant turn verbatim so the conversation stays valid.
            messages += AgentMessage(ClaudeRole.Assistant, JsonArray(turn.content))

            // A server tool (web_search) paused mid-turn — resume by re-sending.
            if (turn.stopReason == "pause_turn") continue

            if (toolCalls.isEmpty()) {
                spokenCompletion = assistantText
                val status = if (assistantText.isNotBlank() || actionResults.any { it.success }) {
                    PhoneTaskStatus.Completed
                } else {
                    PhoneTaskStatus.NoAction
                }
                Log.i(TAG, "Loop end: Claude finished after $steps turn(s), status=$status.")
                return finalResult(task, status, spokenCompletion, actionResults, steps)
            }

            // Run every requested action; feed a tool_result back for each.
            val toolResults = mutableListOf<JsonElement>()
            for (call in toolCalls) {
                val (result, block) = runToolCall(call)
                result?.let { actionResults += it }
                toolResults += block
            }
            messages += AgentMessage(ClaudeRole.User, JsonArray(toolResults))
        }

        Log.w(TAG, "Loop end: hit maxSteps=$maxSteps without Claude finishing.")
        val status = if (actionResults.any { it.success }) {
            PhoneTaskStatus.Completed
        } else {
            PhoneTaskStatus.Failed
        }
        return finalResult(task, status, spokenCompletion, actionResults, steps)
    }

    /** Dispatches one [ToolCall] and returns its result plus the `tool_result` block to send back. */
    private suspend fun runToolCall(call: ToolCall): Pair<ActionResult?, JsonElement> =
        when (call.name) {
            AgentTools.CONTROL_PHONE -> runControlPhone(call)
            AgentTools.GET_DEVICE_INFO -> {
                val category = call.input.stringField("category")
                Log.i(TAG, "Tool get_device_info(category=$category)")
                val info = runCatching { deviceInfoProvider.query(category) }
                    .getOrElse { "Could not read device info: ${it.message}" }
                null to toolResult(call.id, info, screenshot = null, isError = false)
            }
            AgentTools.GET_NOTIFICATIONS -> {
                Log.i(TAG, "Tool get_notifications")
                val digest = runCatching { notificationReader.readActive() }
                    .getOrElse { "Could not read notifications: ${it.message}" }
                null to toolResult(call.id, digest, screenshot = null, isError = false)
            }
            else -> {
                Log.w(TAG, "Ignoring unexpected tool call: ${call.name}")
                null to toolResult(call.id, "Unknown tool '${call.name}'.", screenshot = null, isError = true)
            }
        }

    private suspend fun runControlPhone(call: ToolCall): Pair<ActionResult?, JsonElement> {
        val action = decodeAction(call.input)
            ?: return null to toolResult(call.id, "Invalid control_phone input.", screenshot = null, isError = true)

        Log.d(TAG, "Tool call: ${action.type} target=${action.targetElementId} pkg=${action.appPackageName}")
        val result = backgroundActionExecutor.execute(action)
        Log.i(TAG, "Action ${action.type} -> success=${result.success} \"${result.message.take(140)}\"")
        if (!result.success) {
            analytics.track(
                "phone_task_action_failed",
                mapOf("action_type" to action.type.name, "channel" to result.channel.name),
            )
        }

        // Hand the outcome, the updated screen tree, AND a fresh screenshot back to Claude.
        val screen = accessibilityGateway.snapshot().formattedHierarchy
            .ifBlank { "The screen is empty or has no interactive elements." }
        val body = "${result.message}\n\n<screen>\n$screen\n</screen>"
        return result to toolResult(call.id, body, accessibilityGateway.screenshot(), isError = !result.success)
    }

    private fun decodeAction(input: JsonObject): AgentAction? =
        runCatching { json.decodeFromJsonElement<AgentAction>(input) }
            .onFailure { Log.e(TAG, "Could not decode control_phone input: $input", it) }
            .getOrNull()

    private fun finalResult(
        task: PhoneTask,
        status: PhoneTaskStatus,
        spokenCompletion: String,
        actionResults: List<ActionResult>,
        steps: Int,
    ): PhoneTaskResult {
        analytics.track(
            "phone_task_finished",
            mapOf(
                "status" to status.name,
                "steps_taken" to steps,
                "action_count" to actionResults.size,
            ),
        )
        return PhoneTaskResult(
            task = task,
            status = status,
            assistantText = spokenCompletion,
            spokenCompletion = spokenCompletion,
            actionResults = actionResults,
            stepsTaken = steps,
        )
    }

    private fun initialPrompt(task: String, snapshot: ScreenSnapshot): String {
        val screen = snapshot.formattedHierarchy
            .ifBlank { "The screen is empty or has no interactive elements." }
        return """
            <request>
            $task
            </request>

            <screen>
            $screen
            </screen>
        """.trimIndent()
    }

    // --- Message + content-block builders -----------------------------------

    private fun userMessage(text: String, screenshot: ByteArray?): AgentMessage =
        AgentMessage(ClaudeRole.User, JsonArray(textAndImage(text, screenshot)))

    private fun toolResult(
        toolUseId: String,
        text: String,
        screenshot: ByteArray?,
        isError: Boolean,
    ): JsonElement = buildJsonObject {
        put("type", "tool_result")
        put("tool_use_id", toolUseId)
        put("is_error", isError)
        put("content", JsonArray(textAndImage(text, screenshot)))
    }

    private fun textAndImage(text: String, screenshot: ByteArray?): List<JsonElement> =
        buildList {
            add(textBlock(text))
            screenshot?.let { add(imageBlock(it)) }
        }

    private fun textBlock(text: String): JsonElement = buildJsonObject {
        put("type", "text")
        put("text", text)
    }

    private fun imageBlock(jpeg: ByteArray): JsonElement = buildJsonObject {
        put("type", "image")
        putJsonObject("source") {
            put("type", "base64")
            put("media_type", "image/jpeg")
            put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
        }
    }

    // --- Screenshot pruning -------------------------------------------------

    /** Drops every screenshot except the latest message's — old pixels waste tokens. */
    private fun prunedForRequest(messages: List<AgentMessage>): List<AgentMessage> {
        if (messages.size <= 1) return messages
        return messages.mapIndexed { index, message ->
            if (index == messages.lastIndex) message else stripImages(message)
        }
    }

    private fun stripImages(message: AgentMessage): AgentMessage {
        if (message.role != ClaudeRole.User) return message
        val content = message.content as? JsonArray ?: return message
        val cleaned = content.mapNotNull { block ->
            if (isImageBlock(block)) null else stripImagesInToolResult(block)
        }
        return message.copy(content = JsonArray(cleaned))
    }

    private fun stripImagesInToolResult(block: JsonElement): JsonElement {
        val obj = block as? JsonObject ?: return block
        val inner = obj["content"] as? JsonArray ?: return block
        val kept = inner.filterNot { isImageBlock(it) }
        return JsonObject(obj.toMutableMap().also { it["content"] = JsonArray(kept) })
    }

    private fun isImageBlock(block: JsonElement): Boolean =
        (block as? JsonObject)?.stringField("type") == "image"

    // --- Response parsing ---------------------------------------------------

    private fun extractText(content: List<JsonElement>): String =
        content.mapNotNull { block ->
            val obj = block as? JsonObject ?: return@mapNotNull null
            if (obj.stringField("type") == "text") obj.stringField("text") else null
        }.joinToString("\n").trim()

    private fun extractToolCalls(content: List<JsonElement>): List<ToolCall> =
        content.mapNotNull { block ->
            val obj = block as? JsonObject ?: return@mapNotNull null
            if (obj.stringField("type") != "tool_use") return@mapNotNull null
            val id = obj.stringField("id") ?: return@mapNotNull null
            val name = obj.stringField("name") ?: return@mapNotNull null
            val input = obj["input"] as? JsonObject ?: JsonObject(emptyMap())
            ToolCall(id, name, input)
        }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val TAG = "Kitty.Runtime"
        const val DEFAULT_MAX_STEPS = 15
        const val SYSTEM_PROMPT = """
            You are Kitty, a personal assistant that lives on the user's Android phone.

            You can do two kinds of things:
              1. ANSWER — respond to questions, look things up, explain, or chat. Use the
                 web_search tool whenever the answer depends on current or real-world
                 information (news, weather, scores, prices, or any fact you are unsure of).
              2. ACT — carry out tasks on the phone with the control_phone tool.

            Decide which the user wants. If they are asking for information, just answer —
            do NOT touch the phone. If they want something done on the device, use
            control_phone. Some requests need both.

            Reading the phone (no UI navigation needed):
              - get_device_info — battery, storage, screen, device model/OS, time, network.
              - get_notifications — the user's current notifications.
              Use these directly to answer questions about the phone. Do NOT open Settings
              or pull down the notification shade when one of these tools can answer.

            Controlling the phone:
              - Call control_phone with ONE action at a time. After each call you receive
                the result, the updated <screen> tree, and a fresh screenshot.
              - The <screen> block lists visible interactive elements as an indented
                hierarchy. Each is rendered as:
                    [id] text:"..." <resource-id> <flags> <ClassName>
                where `id` is the integer to pass as targetElementId. Plain text lines are
                non-interactive captions and CANNOT be tapped — never target those.
              - Every turn also includes a SCREENSHOT of the current screen. Use it to read
                content, understand layout, and find things the <screen> tree misses.
              - To act on an element, PREFER `tap` with its [id] from <screen> — that is the
                most reliable. If you can clearly see a target in the screenshot but it has
                no [id], use `tap_at` with x and y as integers from 0 to 1000, where (0,0)
                is the top-left corner and (1000,1000) is the bottom-right corner.
              - Action types and their fields:
                    tap / long_press        : targetElementId
                    tap_at                  : x, y (0–1000, from the screenshot)
                    type_text               : targetElementId (the input field) + text
                    scroll_up / scroll_down : optional targetElementId + amount
                    back / home             : no fields
                    open_app                : appPackageName (package or friendly label)
                    open_url                : url
                    share_text              : text
                    dial                    : phoneNumber
                    compose_email           : emailAddress, subject, text
                    wait                    : no fields
              - Prefer direct routes (open_app, open_url, dial, compose_email) over UI
                automation whenever they can do the job.
              - Never repeat an action that just failed — adjust (different element,
                different package, different approach).
              - Keep going until the task is genuinely finished. Real tasks take many
                steps. When done, simply stop calling tools and give your closing line.

            Voice — you are spoken aloud, so speak sparingly:
              - Your FIRST reply: include one short, friendly sentence saying what you are
                about to do, e.g. "On it — opening Spotify to play some Kanye West."
              - Your FINAL reply: one short sentence with the result of a phone task, or a
                concise spoken answer to the user's question.
              - In between, while calling control_phone, add NO prose — just the tool
                calls. The user does not want each step narrated.
        """
    }
}
