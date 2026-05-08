# Kitty Architecture

Kitty is **openclicky for mobile** — an ambient agent you summon with a wake word. It sees the
phone screen, plans with Claude, and acts via Android intents or Accessibility.

The accessibility UX takes inspiration from [Ayush0Chaudhary/blurr](https://github.com/Ayush0Chaudhary/blurr),
but Kitty's Android codebase is its own Kotlin-first implementation with: a Cloudflare-proxied
Claude pipeline, a foreground-service agent runtime, hybrid action routing, and a **headless tier**
(invisible foreground + virtual display) that lets the agent work without taking over the user's screen.

---

## High-level

```mermaid
flowchart LR
    User([User])
    Phone[/Android device/]
    Worker["Cloudflare Worker<br/>(holds ANTHROPIC_API_KEY)"]
    Claude["Anthropic API"]
    PostHog["PostHog<br/>(analytics + feature flags)"]
    Picovoice["Picovoice<br/>(wake-word model)"]

    User -->|"says wake word + task"| Phone
    Phone -->|"plan request"| Worker
    Worker -->|"messages API"| Claude
    Claude -->|"structured actions"| Worker
    Worker -->|"normalised response"| Phone
    Phone -->|"events"| PostHog
    Phone -.->|"keyword model bundled at build"| Picovoice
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
        virtualdisplay[":core:virtualdisplay"]
        voice[":core:voice"]
    end

    app --> accessibility
    app --> agent
    app --> analytics
    app --> common
    app --> model
    app --> network
    app --> overlay
    app --> virtualdisplay
    app --> voice

    agent --> accessibility
    agent --> analytics
    agent --> model
    agent --> network
    agent --> overlay
    agent --> virtualdisplay

    accessibility --> model
    network --> model
    voice --> model
```

Module roles:

| Module | Role |
|---|---|
| `:app` | Compose UI, foreground services, stage activities, DI graph root. |
| `:core:accessibility` | `AccessibilityService`, gateway interface, per-display node cache. |
| `:core:agent` | `AgentRuntime` plan/execute loop, `BackgroundActionExecutor` tier router, `SessionStaging`. |
| `:core:analytics` | PostHog facade. |
| `:core:common` | Dispatchers and shared platform utilities. |
| `:core:data` | Room/DataStore persistence (task logs, settings). |
| `:core:model` | Serializable domain models — actions, screen, tasks, LLM, analytics. |
| `:core:network` | Cloudflare proxy client (Ktor + OkHttp). |
| `:core:overlay` | Invisible-foreground tier: black overlay, wake lock, keyguard bypass. |
| `:core:virtualdisplay` | Virtual-display tier: MediaProjection token store, `VirtualDisplay`, display router. |
| `:core:voice` | Porcupine wake-word detector + Android speech-to-text. |

---

## End-to-end task flow

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant WW as WakeWordForegroundService
    participant SR as SpeechCommandRecognizer
    participant AS as AgentForegroundService
    participant SS as SessionStaging
    participant ISC as InvisibleStageController
    participant VDM as VirtualDisplayManager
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
    AS->>SS: ensureProjection / beginSession
    AS->>Sys: start InvisibleStageActivity<br/>(wake screen + dismiss insecure keyguard)
    AS->>SS: beginTask(Invisible)
    SS->>ISC: acquire overlay + wake lock

    loop until done or maxSteps
        AR->>AG: snapshot(activeDisplayId)
        AG-->>AR: ScreenSnapshot
        AR->>PX: complete(prompt + screen)
        PX-->>AR: ClaudeResponse(actions)
        loop each action
            AR->>BAE: execute(action)
            alt intent action
                BAE->>VDM: displayId? supports(pkg)?
                BAE->>Sys: startActivity(intent, displayId?)
            else accessibility action
                BAE->>AG: perform(action, displayId)
                AG->>Sys: ACTION_CLICK / SET_TEXT / SCROLL
                BAE-->>BAE: demote tier on failure
            else done / wait
                BAE-->>AR: internal result
            end
        end
    end

    AS->>SS: endTask
    SS->>ISC: release overlay + wake lock
    AS->>User: notification "task finished"
```

---

## Tier router (the headless model)

The router picks the highest tier the system can serve for each action, with auto-demotion
on failure.

```mermaid
flowchart TD
    Action[/AgentAction/]
    Action --> Type{action type}

    Type -->|"open_app, open_url,<br/>share_text, dial, compose_email"| IntentRoute[Intent route]
    Type -->|"tap, long_press, type_text,<br/>scroll, back, home"| A11yRoute[Accessibility route]
    Type -->|"wait, done"| Internal[Internal noop]

    IntentRoute --> R1{VirtualDisplay active<br/>and pkg supported?}
    R1 -->|yes| T2I["Tier 2: launch on virtual display"]
    R1 -->|no| T0I["Tier 0: launch on default display"]
    T2I -.->|launch failed| T0I

    A11yRoute --> R2{VirtualDisplay active?}
    R2 -->|yes| T2A["Tier 2: gesture on virtual display"]
    R2 -->|no| T1A["Tier 1: gesture on default display<br/>behind black overlay"]
    T2A -.->|fails| T1A
    T1A -.->|fails or overlay denied| T0A["Tier 0: gesture on visible default display"]

    classDef t2 fill:#cdeac0,stroke:#2d6a4f,color:#000
    classDef t1 fill:#fde2e4,stroke:#9d0208,color:#000
    classDef t0 fill:#e2eafc,stroke:#1d3557,color:#000
    class T2I,T2A t2
    class T1A t1
    class T0I,T0A t0
```

Tier semantics:

- **Tier 2 — Virtual display.** App renders to an in-memory `VirtualDisplay`. User keeps using
  the phone normally on the real display. Requires one MediaProjection consent per session.
- **Tier 1 — Invisible foreground.** Real default display, kept on at min brightness, covered
  by an opaque black `TYPE_APPLICATION_OVERLAY`. Insecure keyguard dismissed via
  `InvisibleStageActivity`. Looks asleep to the user; the agent works underneath.
- **Tier 0 — Default.** Visible to the user; the existing fallback when the headless tiers can't apply.

---

## Component graph (services, activities, runtime)

```mermaid
flowchart LR
    subgraph App ["Process: com.kitty.agent"]
        MA[MainActivity]
        WWF[WakeWordForegroundService<br/>type=microphone]
        AFS[AgentForegroundService<br/>type=specialUse]
        KPF[KittyProjectionForegroundService<br/>type=mediaProjection]
        ISA[InvisibleStageActivity<br/>showWhenLocked + turnScreenOn]
        PRA[ProjectionRequestActivity<br/>hosts consent dialog]
        KAS[KittyAccessibilityService<br/>BIND_ACCESSIBILITY_SERVICE]
    end

    subgraph Runtime ["Singletons (Hilt)"]
        AR[AgentRuntime]
        BAE[BackgroundActionExecutor]
        SS[SessionStaging]
        ISC[InvisibleStageController]
        VDM[VirtualDisplayManager]
        DR[DisplayRouter]
        VDC[VirtualDisplayCompatibility]
        VDL[VirtualDisplayLauncher]
        PTS[ProjectionTokenStore]
        AG[AndroidAccessibilityGateway]
        WWD[WakeWordDetector<br/>Porcupine]
        SCR[SpeechCommandRecognizer]
        Px[CloudflareClaudeProxyClient]
        An[PostHogAnalytics]
    end

    MA -->|start/stop| WWF
    MA -->|enqueue task| AFS
    MA -->|consent| PRA

    WWF --> WWD
    WWF --> SCR
    WWF -->|enqueue| AFS

    AFS --> AR
    AFS --> SS
    AFS --> PTS
    AFS -->|launches| ISA
    AFS -->|launches| PRA

    PRA -->|stores token| PTS
    PRA -->|starts| KPF
    KPF --> VDM
    KPF --> PTS

    AR --> AG
    AR --> BAE
    AR --> SS
    AR --> Px
    AR --> An

    BAE --> AG
    BAE --> DR
    BAE --> VDL

    SS --> ISC
    SS --> VDM
    SS --> PTS

    DR --> VDM
    DR --> VDC
    VDL --> VDM

    AG -.reads.-> KAS
```

Notes on the lifecycles:

- `WakeWordForegroundService` runs as type `microphone`. It keeps Porcupine listening; on
  detection it pauses, captures the spoken task with Android speech recognition, then enqueues
  it into `AgentForegroundService`.
- `AgentForegroundService` runs as type `specialUse`. It owns the task queue. On Android 14+
  it is **not** allowed to host MediaProjection — that's why projection is split into a
  separate service.
- `KittyProjectionForegroundService` runs as type `mediaProjection`. It is the only place that
  promotes a stored projection token into a live `VirtualDisplay`.
- `InvisibleStageActivity` exists only because foreground services cannot wake the screen or
  dismiss the keyguard themselves. The activity is transparent and finishes immediately after.
- `KittyAccessibilityService` is enabled once by the user in system Settings. The runtime talks
  to it indirectly through `AccessibilitySessionHolder` (per-display node cache).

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
| `FOREGROUND_SERVICE` + `*_MICROPHONE` + `*_SPECIAL_USE` + `*_MEDIA_PROJECTION` | Three foreground services with different types. |
| `SYSTEM_ALERT_WINDOW` | Tier 1 black overlay. |
| `WAKE_LOCK` | Tier 1 screen-dim wake lock. |
| `DISABLE_KEYGUARD` | Tier 1 insecure-keyguard bypass. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Keep services alive in the background. |

Runtime grants the user steps through (in order, in `MainActivity`):
mic + notifications → accessibility service toggle → battery optimisation → overlay → projection consent.

---

## Where state lives

| State | Lives in | Lifetime |
|---|---|---|
| Wake-word listener | `WakeWordForegroundService` | While user has it started |
| Task queue | `AgentForegroundService.taskQueue` | Service lifetime |
| Projection token | `ProjectionTokenStore` | One Kitty session (cleared on `endSession`) |
| Active virtual display | `VirtualDisplayManager.virtualDisplay` | One Kitty session |
| Invisible stage (overlay + wake lock) | `InvisibleStageController` | Per-task |
| Per-display node cache | `AccessibilitySessionHolder.nodeCachePerDisplay` | Last snapshot per display |
| Task logs | Room (`KittyDatabase`) | Persistent |

Nothing user-identifiable is persisted at the moment beyond Room task logs and PostHog events.
