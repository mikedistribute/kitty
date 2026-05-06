# Kitty Android

Kitty is **openclicky for mobile** — an ambient Claude-powered agent you summon with a wake word.
The product feel is borrowed from [openclicky](https://github.com/jasonkneen/openclicky) (desktop)
and the code is built on top of the [blurr](https://github.com/Ayush0Chaudhary/blurr) accessibility
foundation, extended with background work, an agent runtime, and a headless tier.

See:
- [`../ARCHITECTURE.md`](../ARCHITECTURE.md) — module map, sequence diagrams, tier router, component graph.
- [`../RUN_ON_ANDROID.md`](../RUN_ON_ANDROID.md) — end-to-end setup to install on a device.
- [`../TODO_MULTI_AGENT.md`](../TODO_MULTI_AGENT.md) — deferred multi-agent design notes.

Kitty starts as a Kotlin-first Android app for phone action through Android Accessibility.

The first architecture decision is intentionally boring in the right places: Android owns perception and execution, Claude lives behind a Cloudflare proxy, and product analytics flow through PostHog. The app should not ship Anthropic secrets or build agent logic directly into Activities.

## Modules

```text
/
├── android/                    # Kotlin Android app
│   ├── app                     # Compose shell, navigation, app-level DI/config
│   └── core/
│       ├── accessibility       # AccessibilityService and Android screen/action gateway
│       ├── agent               # Sense -> plan -> act runtime
│       ├── analytics           # Product analytics facade backed by PostHog
│       ├── common              # Dispatchers and shared platform utilities
│       ├── data                # Room/DataStore persistence boundary
│       ├── model               # Kotlin serializable domain models
│       └── network             # Cloudflare proxy client for Claude
└── worker/                     # Cloudflare Worker proxy for Claude
```

## Stack Decisions

- Kotlin-only source and Gradle Kotlin DSL.
- Jetpack Compose for UI.
- Hilt for dependency injection.
- Kotlin coroutines and Flow for async state.
- Claude through a Cloudflare Worker proxy only.
- PostHog Android SDK for analytics and feature flags.
- Room and DataStore prepared for local memory, task logs, and settings.
- AccessibilityService isolated behind a gateway so the agent can be tested with fake screen snapshots.
- Foreground wake-word service using the bundled OpenWakeWord model asset.
- Foreground agent service that starts from wake-word activation and runs the first screen-inspection plan.
- Queue-based phone task runner that can continue after the app leaves the foreground.
- Hybrid action routing: direct Android intent actions first, accessibility UI automation only when needed.

## Local Setup

Copy `local.properties.example` to `local.properties` and fill:

```properties
KITTY_CLAUDE_PROXY_BASE_URL=https://your-worker.workers.dev
KITTY_POSTHOG_API_KEY=phc_...
KITTY_POSTHOG_HOST=https://us.i.posthog.com
```

Secrets for Claude and AssemblyAI belong in Cloudflare, never in the Android project.

## Wake Word

The app has a `core:voice` module with an ONNX Runtime wake detector configured
for the bundled `app/src/main/assets/hey_jarvis_v0.1.onnx` OpenWakeWord model,
plus the local `melspectrogram.onnx` and `embedding_model.onnx` preprocessing
models. There is no third-party wake-word account, dashboard, or API key in the
Android setup.

The wake-word listener is a microphone foreground service. Starting it must be user initiated and requires microphone permission; Android 13+ also asks for notification permission so the foreground-service notification is visible.

Once the user enables Always Listening in the app, Kitty stores that preference locally and keeps the wake-word foreground service active. The app also attempts to resume listening after app launch, package update, and phone reboot when the required permissions are still granted. The notification's Stop listening action pauses the saved Always Listening preference.

## Background Tasks

Kitty uses a foreground service for active phone-control work. That is intentional: Android allows long-running user-visible work from the background through foreground services, while UI automation still fundamentally operates on the current visible UI.

Current task flow:

1. Wake word or UI button enqueues a `PhoneTask`.
2. After a wake word, Kitty pauses wake listening and captures the spoken task with AssemblyAI Streaming STT through the Cloudflare Worker, falling back to Android speech recognition when the Worker is unavailable.
3. `AgentForegroundService` runs one task at a time.
4. `AgentRuntime` asks Claude for the next structured action.
5. `BackgroundActionExecutor` routes the action:
   - `open_app` goes through Android package launch intents.
   - `open_url`, `share_text`, `dial`, and `compose_email` go through Android intents.
   - `wait` and `done` are handled internally.
   - `tap`, `long_press`, `type_text`, `scroll_up`, `scroll_down`, `back`, and `home` use the accessibility gateway.
6. The foreground notification reports progress and final status.

This gives us the base for the hybrid architecture: background-capable direct actions first, visible UI control as fallback.
