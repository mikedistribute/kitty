package com.kitty.agent.core.agent

import com.kitty.agent.core.accessibility.AccessibilityGateway
import com.kitty.agent.core.analytics.Analytics
import com.kitty.agent.core.model.ActionResult
import com.kitty.agent.core.model.AgentRunResult
import com.kitty.agent.core.model.AgentActionType
import com.kitty.agent.core.model.ClaudeCompletionRequest
import com.kitty.agent.core.model.ClaudeMessage
import com.kitty.agent.core.model.ClaudeRole
import com.kitty.agent.core.model.PhoneTask
import com.kitty.agent.core.model.PhoneTaskResult
import com.kitty.agent.core.model.PhoneTaskStatus
import android.util.Log
import android.view.Display
import com.kitty.agent.core.network.ClaudeProxyClient
import javax.inject.Inject

class AgentRuntime @Inject constructor(
    private val accessibilityGateway: AccessibilityGateway,
    private val claudeProxyClient: ClaudeProxyClient,
    private val backgroundActionExecutor: BackgroundActionExecutor,
    private val sessionStaging: SessionStaging,
    private val analytics: Analytics,
) {
    private fun activeDisplayId(): Int =
        sessionStaging.virtualDisplayId() ?: Display.DEFAULT_DISPLAY

    suspend fun plan(task: String): AgentRunResult {
        analytics.track("agent_task_started", mapOf("entrypoint" to "manual"))

        val snapshot = accessibilityGateway.snapshot(activeDisplayId())
        val response = claudeProxyClient.complete(
            ClaudeCompletionRequest(
                system = SYSTEM_PROMPT,
                messages = listOf(
                    ClaudeMessage(
                        role = ClaudeRole.User,
                        content = buildUserPrompt(task, snapshot.elements.joinToString("\n") { element ->
                            "[${element.id}] text=${element.text.orEmpty()} desc=${element.contentDescription.orEmpty()} class=${element.className.orEmpty()} clickable=${element.isClickable} editable=${element.isEditable}"
                        }),
                    ),
                ),
            ),
        )

        analytics.track(
            "agent_plan_created",
            mapOf(
                "screen_element_count" to snapshot.elements.size,
                "proposed_action_count" to response.actions.size,
            ),
        )

        return AgentRunResult(
            task = task,
            snapshotElementCount = snapshot.elements.size,
            assistantText = response.text,
            proposedActions = response.actions,
        )
    }

    suspend fun execute(
        task: PhoneTask,
        maxSteps: Int = DEFAULT_MAX_STEPS,
        onStatus: ((String) -> Unit)? = null,
    ): PhoneTaskResult {
        Log.i(TAG, "execute() task=${task.id} source=${task.source} instruction=\"${task.instruction.take(120)}\" maxSteps=$maxSteps")
        analytics.track(
            "phone_task_started",
            mapOf("source" to task.source.name.lowercase()),
        )

        val actionResults = mutableListOf<ActionResult>()
        var assistantText = ""
        var status = PhoneTaskStatus.NoAction
        var stepsTaken = 0

        while (stepsTaken < maxSteps) {
            Log.d(TAG, "Step ${stepsTaken + 1}/$maxSteps: requesting plan from Claude.")
            val plan = planWithHistory(task.instruction, actionResults)
            assistantText = plan.assistantText
            stepsTaken++
            Log.i(TAG, "Plan received: ${plan.proposedActions.size} action(s) from ${plan.snapshotElementCount} screen element(s). assistantText=\"${plan.assistantText.take(200)}\"")
            if (plan.assistantText.isNotBlank()) {
                onStatus?.invoke(plan.assistantText)
            }

            if (plan.proposedActions.isEmpty()) {
                Log.w(TAG, "Loop end: Claude returned no actions on step $stepsTaken. assistantText=\"${plan.assistantText.take(200)}\"")
                status = PhoneTaskStatus.NoAction
                break
            }

            for (action in plan.proposedActions) {
                Log.d(TAG, "Executing action: type=${action.type} target=${action.targetElementId} pkg=${action.appPackageName} url=${action.url}")
                val result = backgroundActionExecutor.execute(action)
                actionResults += result
                Log.i(TAG, "Action ${action.type} -> success=${result.success} channel=${result.channel} message=\"${result.message.take(160)}\"")

                if (action.type == AgentActionType.Done) {
                    status = PhoneTaskStatus.Completed
                    Log.i(TAG, "Loop end: Claude emitted done after step $stepsTaken.")
                    return finalResult(task, status, assistantText, actionResults, stepsTaken)
                }

                if (!result.success) {
                    analytics.track(
                        "phone_task_action_failed",
                        mapOf(
                            "action_type" to action.type.name,
                            "channel" to result.channel.name,
                        ),
                    )
                    // Every failure is recoverable: Claude sees the failure in execution_history
                    // and decides what to do next (different element, different action, give up
                    // by emitting done). The only hard exit is hitting maxSteps.
                    Log.i(TAG, "Action failed but recoverable; re-planning with failure in history.")
                    break
                }
            }
        }
        Log.w(TAG, "Loop end: hit maxSteps=$maxSteps without a done action. Marking ${if (actionResults.any { it.success }) "Completed" else "Failed"}.")

        if (status == PhoneTaskStatus.NoAction && actionResults.isNotEmpty()) {
            status = PhoneTaskStatus.Completed
        }

        return finalResult(task, status, assistantText, actionResults, stepsTaken)
    }

    private suspend fun planWithHistory(
        task: String,
        actionResults: List<ActionResult>,
    ): AgentRunResult {
        val displayId = activeDisplayId()
        val snapshot = accessibilityGateway.snapshot(displayId)
        Log.d(TAG, "Snapshot displayId=$displayId package=${snapshot.packageName} activity=${snapshot.activityName} elements=${snapshot.elements.size}")
        val screenText = snapshot.formattedHierarchy.ifBlank {
            "The screen is empty or has no interactive elements."
        }
        val response = runCatching {
            claudeProxyClient.complete(
                ClaudeCompletionRequest(
                    system = SYSTEM_PROMPT,
                    messages = listOf(
                        ClaudeMessage(
                            role = ClaudeRole.User,
                            content = buildUserPrompt(
                                task = task,
                                screen = screenText,
                                history = actionResults.joinToString("\n") { result ->
                                    "${result.channel}: ${result.message} success=${result.success}"
                                },
                            ),
                        ),
                    ),
                ),
            )
        }.onFailure { error ->
            Log.e(TAG, "Claude proxy call failed", error)
        }.getOrThrow()

        Log.d(TAG, "Claude proxy returned ${response.actions.size} action(s).")

        analytics.track(
            "agent_plan_created",
            mapOf(
                "screen_element_count" to snapshot.elements.size,
                "proposed_action_count" to response.actions.size,
            ),
        )

        return AgentRunResult(
            task = task,
            snapshotElementCount = snapshot.elements.size,
            assistantText = response.text,
            proposedActions = response.actions,
        )
    }

    private fun buildUserPrompt(
        task: String,
        screen: String,
        history: String = "",
    ): String {
        return """
            <task>
            $task
            </task>

            <execution_history>
            ${history.ifBlank { "No actions have been executed yet." }}
            </execution_history>

            <screen>
            $screen
            </screen>
        """.trimIndent()
    }

    private fun finalResult(
        task: PhoneTask,
        status: PhoneTaskStatus,
        assistantText: String,
        actionResults: List<ActionResult>,
        stepsTaken: Int,
    ): PhoneTaskResult {
        analytics.track(
            "phone_task_finished",
            mapOf(
                "status" to status.name,
                "steps_taken" to stepsTaken,
                "action_count" to actionResults.size,
            ),
        )
        return PhoneTaskResult(
            task = task,
            status = status,
            assistantText = assistantText,
            actionResults = actionResults,
            stepsTaken = stepsTaken,
        )
    }

    private companion object {
        const val TAG = "Kitty.Runtime"
        const val DEFAULT_MAX_STEPS = 15
        const val SYSTEM_PROMPT = """
            You are Kitty, an Android phone action agent.

            The <screen> block lists the visible interactive elements as an indented hierarchy.
            Each interactive element is rendered as:
                [id] text:"..." <resource-id> <flags> <ClassName>
            where `id` is the integer to pass as `targetElementId`. Plain text lines are
            non-interactive captions and CANNOT be tapped — never use those as targets.
            Indentation reflects parent/child nesting.

            Action vocabulary and required fields:
              - tap            : targetElementId
              - long_press     : targetElementId
              - type_text      : targetElementId (the input field) + text. Kitty taps the field,
                                 then types into the focused editor.
              - scroll_up      : optional targetElementId and amount. Swipes upward to move
                                 forward/down through lists, Panda-style.
              - scroll_down    : optional targetElementId and amount. Swipes downward to move
                                 backward/up through lists.
              - back / home    : no fields
              - open_app       : appPackageName — either the package (com.whatsapp) or the
                                 friendly label (WhatsApp). Kitty resolves either.
              - open_url       : url
              - share_text     : text
              - dial           : phoneNumber
              - compose_email  : emailAddress, subject, text
              - wait           : no fields
              - done           : optional text — emit when the user's task is satisfied.

            Routing rule: prefer direct intents (open_app, open_url, dial, compose_email) when
            they can do the job. Use accessibility actions to drive UI inside an opened app.

            Recovery: <execution_history> records past actions, including failures. Never
            repeat a failed action verbatim — adjust (different element, different package,
            different intent) or mark `done` with a clear explanation.

            Persistence: keep going until the task is actually finished. Real tasks take many
            steps (open app → tap search → type query → tap result → tap input → type message
            → tap send → done). Only emit `done` when you have actually completed what the user
            asked for, or when you genuinely cannot proceed and need to explain why.
        """
    }
}
