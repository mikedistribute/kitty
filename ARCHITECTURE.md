# Kitty Architecture

Kitty is **openclicky for mobile** — an ambient agent you summon with a wake word. It sees the
phone screen, plans with Claude, and acts via Android intents or Accessibility.

Kitty's Android codebase is its own Kotlin-first implementation with: a Cloudflare-proxied Claude
pipeline, a foreground-service agent runtime, and hybrid action routing (intents first, then UI
automation via Accessibility).

---

## High-level

```mermaid
flowchart LR
    User([User])
    Phone[/Android device/]
    Worker["Cloudflare Worker<br/>(holds ANTHROPIC_API_KEY)"]
    Claude["Anthropic API"]
    PostHog["PostHog<br/>(analytics + feature flags)"]

    User -->|"says wake word + task"| Phone
    Phone -->|"plan request"| Worker
    Worker -->|"messages API"| Claude
    Claude -->|"structured actions"| Worker
    Worker -->|"normalised response"| Phone
    Phone -->|"events"| PostHog
```

The Android app never holds an Anthropic key. All Claude traffic flows through the Cloudflare
Worker (`worker/`), which normalises the request/response shape Kitty expects.

---

## Module map

```mermaid
flowchart TB
    app[":app<br/>UI shell, services, activities"]

    subgraph core ["core/"]
        accessibility[":core:accessibility"]
        agent[":core:agent"]
        analytics[":core:analytics"]
        common[":core:common"]
        data[":core:data"]
        model[":core:model"]
        network[":core:network"]
        overlay[":core:overlay"]
        voice[":core:voice"]
    end

    app --> accessibility
    app --> agent
    app --> analytics
    app --> common
    app --> model
    app --> network
    app --> overlay
    app --> voice

    agent --> accessibility
    agent --> analytics
    agent --> model
    agent --> network

    accessibility --> model
    network --> model
    voice --> model
```

Module roles:

| Module | Role |
|---|---|
| `:app` | Compose UI, foreground services, DI graph root. |
| `:core:accessibility` | `AccessibilityService`, gateway interface, node cache. |
| `:core:agent` | `AgentRuntime` plan/execute loop, `BackgroundActionExecutor` action router. |
| `:core:analytics` | PostHog facade. |
| `:core:common` | Dispatchers and shared platform utilities. |
| `:core:data` | Room/DataStore persistence (task logs, settings). |
| `:core:model` | Serializable domain models — actions, screen, tasks, LLM, analytics. |
| `:core:network` | Cloudflare proxy client (Ktor + OkHttp). |
| `:core:overlay` | Listening overlay + touch-visualization overlay. |
| `:core:voice` | OpenWakeWord ONNX wake detector + Android/AssemblyAI speech-to-text. |

---

## End-to-end task flow

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant WW as WakeWordForegroundService
    participant SR as SpeechCommandRecognizer
    participant AS as AgentForegroundService
    participant AR as AgentRuntime
    participant AG as AccessibilityGateway
    participant PX as ClaudeProxyClient
    participant BAE as BackgroundActionExecutor
    participant Sys as Android System

    User->>WW: speaks wake word
    WW->>SR: listenOnce()
    SR-->>WW: transcribed task
    WW->>AS: enqueue(task)

    AS->>AS: startForeground(notification)

    loop until done or maxSteps
        AR->>AG: snapshot()
        AG-->>AR: ScreenSnapshot
        AR->>PX: complete(prompt + screen)
        PX-->>AR: ClaudeResponse(actions)
        loop each action
            AR->>BAE: execute(action)
            alt intent action
                BAE->>Sys: startActivity(intent)
            else accessibility action
                BAE->>AG: perform(action)
                AG->>Sys: ACTION_CLICK / SET_TEXT / SCROLL
            else done / wait
                BAE-->>AR: internal result
            end
        end
    end

    AS->>User: notification "task finished"
```

---

## Action router

`BackgroundActionExecutor` routes each `AgentAction` by type:

- **Intent route** — `open_app`, `open_url`, `share_text`, `dial`, `compose_email`: dispatched
  via `Context.startActivity(...)` on the default display.
- **Accessibility route** — `tap`, `long_press`, `type_text`, `scroll_up`, `scroll_down`,
  `back`, `home`: dispatched via the `AccessibilityGateway` to the visible default display.
- **Internal** — `wait`, `done`: handled in-process.

After each successful gesture, the executor diffs the accessibility snapshot signature before
and after to report whether the screen actually changed.

---

## Component graph (services, activities, runtime)

```mermaid
flowchart LR
    subgraph App ["Process: com.kitty.agent"]
        MA[MainActivity]
        WWF[WakeWordForegroundService<br/>type=microphone]
        AFS[AgentForegroundService<br/>type=specialUse]
        KAS[KittyAccessibilityService<br/>BIND_ACCESSIBILITY_SERVICE]
    end

    subgraph Runtime ["Singletons (Hilt)"]
        AR[AgentRuntime]
        BAE[BackgroundActionExecutor]
        AG[AndroidAccessibilityGateway]
        WWD[WakeWordDetector]
        SCR[SpeechCommandRecognizer]
        LO[ListeningOverlayWindow]
        TV[TouchVisualizationOverlayWindow]
        Px[CloudflareClaudeProxyClient]
        An[PostHogAnalytics]
    end

    MA -->|start/stop| WWF
    MA -->|enqueue task| AFS

    WWF --> WWD
    WWF --> SCR
    WWF -->|enqueue| AFS

    AFS --> AR
    AFS --> LO

    AR --> AG
    AR --> BAE
    AR --> Px
    AR --> An

    BAE --> AG
    AG -.reads.-> KAS
```

Service lifecycles:

- `WakeWordForegroundService` runs as type `microphone`. It keeps the wake-word detector
  listening; on detection it pauses, captures the spoken task, then enqueues into
  `AgentForegroundService`.
- `AgentForegroundService` runs as type `specialUse` and owns the task queue.
- `KittyAccessibilityService` is enabled once by the user in system Settings. The runtime
  talks to it indirectly through the accessibility session holder.

---

## Key data flow

```mermaid
flowchart LR
    Snap["ScreenSnapshot<br/>{packageName, activityName,<br/>elements[]}"]
    Plan["ClaudeCompletionRequest<br/>{system, messages, screen, history}"]
    Resp["ClaudeResponse<br/>{text, actions[]}"]
    Act["AgentAction<br/>{type, targetElementId, text,<br/>appPackageName, url, ...}"]
    Result["ActionResult<br/>{success, message, channel}"]
    PTR["PhoneTaskResult<br/>{status, assistantText,<br/>actionResults, stepsTaken}"]

    Snap --> Plan
    Plan --> Resp
    Resp --> Act
    Act --> Result
    Result --> PTR
    PTR -.feedback for next step.-> Plan
```

- Models are defined in `:core:model` and are `@Serializable` (kotlinx.serialization).
- `ActionExecutionChannel` (`Internal | AndroidIntent | Accessibility`) is recorded on every
  `ActionResult` so PostHog can break down success/failure by channel.

---

## Permissions

Declared in `app/src/main/AndroidManifest.xml`:

| Permission | Why |
|---|---|
| `INTERNET` | Cloudflare Worker calls. |
| `RECORD_AUDIO` | Wake word + speech recognition. |
| `POST_NOTIFICATIONS` | Foreground-service notifications (Android 13+). |
| `FOREGROUND_SERVICE` + `*_MICROPHONE` + `*_SPECIAL_USE` | Two foreground services with different types. |
| `SYSTEM_ALERT_WINDOW` | Listening / touch-visualization overlay. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Keep services alive in the background. |

Runtime grants the user steps through (in order, in `MainActivity`):
mic + notifications → accessibility service toggle → battery optimisation → overlay.

---

## Where state lives

| State | Lives in | Lifetime |
|---|---|---|
| Wake-word listener | `WakeWordForegroundService` | While user has it started |
| Task queue | `AgentForegroundService.taskQueue` | Service lifetime |
| Listening overlay | `ListeningOverlayWindow` | Per-task |
| Node cache | `AccessibilitySessionHolder` | Last snapshot |
| Task logs | Room (`KittyDatabase`) | Persistent |

Nothing user-identifiable is persisted at the moment beyond Room task logs and PostHog events.
