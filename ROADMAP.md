# Kitty Roadmap

Kitty today is a **reactive ACT agent**: wake word → capture spoken task → screen
snapshot → Claude plans → execute action → repeat. It is good at one-shot intent
tasks (open app, call, text) and flakier at multi-step in-app automation.

The goal is a **real personal assistant** — one that also answers questions,
remembers the user, searches the web, plans ahead, keeps tabs on things, and can
generate small purpose-built Android apps.

---

## The keystone

Everything below depends on one change: Kitty must stop being single-mode.

Convert the agent from the current "return JSON or plain text" contract into a
**native Anthropic tool-use loop**. Phone actions become tools; new capabilities
become new tools. Claude routes each request itself.

**Loop ownership:** the **app** owns the conversation loop (only the device can
run phone actions). The **worker** is a thin Anthropic proxy — it forwards
tool-use, enables the `web_search` server tool, and adds prompt caching.

---

## Phases

### Phase 1 — Tool-use foundation + Q&A + web search  ✅ done
- Worker: thin proxy. Accepts Anthropic-shaped `{system, messages, tools}`,
  injects the `web_search` server tool + `cache_control`, returns the raw
  Anthropic response.
- App: rewrite `AgentRuntime.execute` as a tool-use loop — call worker, execute
  `tool_use` blocks, append `tool_result`, repeat until `end_turn`.
- Phone actions are exposed as tools. Q&A and web search require no extra code:
  a question simply ends with an `end_turn` text answer.
- Spoken `summary` / `completion` stay: first assistant text = summary, final
  text = completion.

### Phase 2 — Screenshot grounding  ✅ done
- Every turn sends a JPEG screenshot (accessibility screenshot API, no
  MediaProjection consent) alongside the a11y tree.
- New `tap_at` action taps by normalized 0–1000 coordinates read off the image.
- Old screenshots are pruned from history; only the current screen stays in context.

### Phase 3 — Memory integration
- External memory service plugged in as two client tools: `recall_memory`,
  `save_memory`.
- Relevant memories injected into the system prompt at task start.

### Phase 4 — Scheduling ("plan in the future")
- `schedule_task` tool + Room persistence + `AlarmManager`/`WorkManager`
  re-enqueueing `AgentForegroundService` tasks at the due time.

### Phase 5 — Proactive monitoring ("keep tabs")
- `NotificationListenerService` watching incoming notifications.
- User-defined watch rules that trigger Kitty tasks.

### Phase 6 — Kitty-generated visual apps
- Kitty generates small, single-purpose Android apps for repeatable things the
  user wants visualized.
- Requires: code generation → a remote build service → APK signing → install via
  the package installer (or a dynamic-UI runtime app that renders Kitty-authored
  layouts without a full build). Largest effort; design later.

---

## Phase 1 — implementation detail

### Worker (`worker/src/index.ts`)
- New/revamped endpoint accepting `{system, messages[], tools[], model?, max_tokens?}`
  already in Anthropic format.
- Appends the server tool `{"type": "web_search_20250305", "name": "web_search", "max_uses": 5}`.
- Adds `cache_control: {type: "ephemeral"}` to the system prompt and tool list.
- Forwards to `https://api.anthropic.com/v1/messages`, returns the response as-is.
- Drops `OUTPUT_CONTRACT` and `parseKittyResponse`.

### Models (`core/model`)
- The app keeps each assistant turn's raw `content` as a `JsonElement` and echoes
  it back verbatim — only `text`, `tool_use`, and `tool_result` are modelled.
- New: `AgentMessage` (role + JSON content), `ToolDefinition`, `AgentTurn`
  (parsed `stop_reason` + text + tool calls + raw content).

### Runtime (`core/agent/AgentRuntime.kt`)
- `execute()` becomes a tool-use loop:
  1. Seed `messages` with the user task + current screen snapshot.
  2. Call the worker.
  3. For each `tool_use`: map to an `AgentAction`, run via `BackgroundActionExecutor`,
     collect a `tool_result`.
  4. Append the assistant turn + a user turn of `tool_result`s; loop.
  5. Stop on `end_turn` (text answer) or `maxSteps`.
- Tool catalogue = the existing 13 phone actions; `done` is replaced by a normal
  `end_turn`.
