# Multi-Agent Support (deferred)

Today Kitty runs one agent at a time. Below is what needs to change to spawn N parallel agents.

## Blockers in the current code

1. **`AgentForegroundService` is a serial loop.**
   `processQueueIfNeeded()` polls the queue and runs each task to completion before pulling the next. To run N agents in parallel, swap the loop for N concurrent coroutines, each with its own agent id.

2. **All staging state is a process-global singleton.**
   - `SessionStaging` — `@Singleton`
   - `VirtualDisplayManager` — `@Singleton`, owns one `VirtualDisplay`
   - `InvisibleStageController` — `@Singleton`, owns one overlay window + one wake lock
   - `ProjectionTokenStore` — `@Singleton`
   - `AccessibilitySessionHolder` — `object`
   A second agent would stomp on every one of these.

3. **One MediaProjection per app.**
   Soft constraint, not a code blocker: Android only grants one projection consent per app session. Multiple `VirtualDisplay`s *can* be derived from a single projection (`MediaProjection.createVirtualDisplay` is callable multiple times), but they share a single user consent.

4. **Tier 1 has only one slot.**
   The real default display is shared with the user. At most one agent can use Tier 1 (invisible overlay) at a time. Additional concurrent agents must run on Tier 2 (virtual displays).

## Refactor sketch

- Introduce `AgentId` and a per-agent `AgentSession` value class.
- `SessionStaging` becomes `AgentSessionRegistry` keyed by `AgentId`. Per-agent it holds:
  its own `VirtualDisplay`, its own task queue, its own `Job`.
- `VirtualDisplayManager` keeps the single `MediaProjection` but exposes `acquireDisplay(agentId)` /
  `releaseDisplay(agentId)` returning a unique `displayId` per agent.
- `AccessibilitySessionHolder` is already a `Map<displayId, NodeCache>` — keep that, route by agent.
- `BackgroundActionExecutor` and `AgentRuntime` take an `AgentId` so display routing and screen
  reads target the right virtual display.
- `AgentForegroundService` runs N coroutines (one per agent), bounded by a max-parallelism config.
  Tier 1 is gated to one agent at a time via a mutex; the rest must be Tier 2.
- `MainActivity` / wake-word service: enqueue tasks against a specific agent id (e.g. one agent
  per persona, one per running task, or one per "tab").

## Estimated cost

Roughly one week. The hardest piece is reasoning about Tier 1 contention — only one agent can
use the real screen at a time, so the scheduler has to prefer Tier 2 placements when more than
one agent is active.

## Why not now

The product goal (openclicky-on-mobile) is single-agent: summon Kitty, watch it act, summon
again. Parallel agents are a power-user feature; ship the core feel first.
