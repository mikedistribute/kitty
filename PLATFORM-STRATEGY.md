# Kitty — Platform & Hardware Strategy

_Last updated: 2026-05-21_

This document captures the analysis of taking Kitty beyond stock Android: porting
to iPhone, the limits of "true" device control on iOS, and the question of
building a dedicated agentic OS and phone. It is a decision record, not a plan —
the conclusions here should be revisited only with new facts.

---

## 1. Can Kitty run on iPhone?

**Headline: Kitty's core does not port to iOS.** Android lets a third-party app
read and drive *other apps* via the Accessibility Service. iOS has no equivalent
— the sandbox forbids any app from reading another app's UI or injecting input.
Apple's accessibility API is for making *your own* app accessible and for
*Apple's* assistive tech, not cross-app automation. "An agent that sees and
operates your phone" is not buildable on a stock iPhone. What ports is the shell,
not the engine.

### Ports cleanly

| Feature | Why it ports |
|---|---|
| LLM brain, Cloudflare worker, tool-use loop | Pure logic + HTTP. Swift client, zero change to the worker. |
| STT (voice → text) | `SFSpeechRecognizer` on-device, or AssemblyAI over HTTP. |
| TTS (spoken replies) | `AVSpeechSynthesizer`, or ElevenLabs over HTTP. |
| Web search | Server-side via Anthropic — platform-agnostic. |
| Device info (battery, storage, model, OS, network, time) | `UIDevice`, volume `URLResourceValues`, `NWPathMonitor`. |
| Open apps / dial / email / URLs | `UIApplication.open` with URL schemes / universal links. |

### Does not port — and why

| Feature | Why it's blocked |
|---|---|
| Read other apps' screen (a11y tree) | No cross-app accessibility API. Sandbox. |
| Tap / type / scroll into other apps | No synthetic-input API for other apps. Sandbox. |
| Screenshot other apps | No programmatic system screenshot; ReplayKit is user-initiated and excludes secure content. |
| Always-on wake word | iOS won't grant indefinite background mic; wake-word is reserved for "Hey Siri". |
| Dynamic-island overlay | No "draw over other apps" permission exists on iOS. |
| Background agent service | No foreground-service equivalent; background execution is short, system-scheduled windows. |
| Read all notifications | No `NotificationListenerService` equivalent — an app can't see other apps' notifications. |
| Generate + install apps | Apps cannot install apps. |

### Workarounds — what an "iOS Kitty" would actually be

The un-portable parts have *sanctioned* substitutes — narrower, but real:

- **Controlling apps → orchestrate Shortcuts / App Intents.** Instead of synthetic
  taps, compose and run **Shortcuts** (`shortcuts://run-shortcut?name=…`) and
  invoke apps' published **App Intents**. Apple-blessed automation. Limit: only
  apps that publish intents, only the actions they publish.
- **Per-app actions → URL schemes / `x-callback-url`.** Deep links trigger
  specific actions; `x-callback-url` can return a result.
- **"Seeing the screen" → Share Sheet.** The user *shares* a screenshot or
  content into Kitty via a Share/Action Extension. Perception becomes
  user-pushed, not agent-pulled.
- **Wake word → ride Siri.** Expose Kitty as an App Intent so "Hey Siri, ask
  Kitty to…" hands off. Or map the Action Button / a Control Center control.
- **Overlay → Live Activities.** A Live Activity shows "Kitty working…".
  System-rendered, data-driven, rate-limited — fine for a status pill.
- **Background service → push + `BGTaskScheduler`.** Proactive/scheduled work
  becomes push-triggered or short scheduled windows.

**Verdict:** You cannot build "the exact same thing" on iPhone — the sandbox
structurally forbids the see-and-act core, and the EU's DMA changes did not open
the automation layer. What you *can* build is a different product: a voice
assistant that answers questions and orchestrates Shortcuts / App Intents.
iOS-Kitty would be ~40% of Android-Kitty's capability, and the missing 60% is
exactly the part that makes it special.

---

## 2. iOS "true control" — how it works, why it can't ship

iOS *does* have a system that can synthesize real taps and read any app's
accessibility tree: **XCUITest**, Apple's UI-testing framework.

- A **UI Test bundle is not an app.** It runs with elevated privileges. The
  synthetic input goes through a system daemon, **`testmanagerd`**, which talks
  to the accessibility daemon — *that daemon* holds the private entitlement to
  inject HID events system-wide.
- A normal app cannot connect to `testmanagerd`. The entitlement is **private —
  Apple/test-only**. There is no toggle, no permission prompt. iOS provides no
  mechanism for a user to grant an app this power.

**WebDriverAgent (WDA)** packages this: an XCUITest bundle whose "test" starts an
HTTP server on the device and never finishes. Anything — including another app
on the same device hitting `localhost` — can then POST WebDriver commands and
WDA executes them via the privileged path.

Why it still cannot be a product:

1. **Signing expires.** Free Apple ID → 7 days, then dead. Paid account → ~1
   year. No permanent self-signed apps.
2. **Launch needs the test infrastructure.** WDA is normally started by
   `xcodebuild test` from a paired computer; Apple keeps closing on-device
   launch tricks.
3. **App Review rejects it.** Any App Store app touching private
   frameworks/entitlements is rejected.

Dead ends: **jailbreak** (no public jailbreak for current iOS; unshippable),
**MDM** (manages config/policy — cannot read screens or inject taps).

So "true control" on iOS is a *testing* capability, viable for a lab / QA / your
own device, with a computer babysitting signing and launch. It is not, and will
not be, available to a consumer app.

---

## 3. The control ladder on Android

You do **not** need to build an OS to control an Android phone. Android ships the
control layer: the **Accessibility Service**. It reads any app's UI tree, injects
gestures, takes screenshots, and (with the notification listener) reads
notifications. That is what Kitty already uses.

| Rung | Power | Cost to user |
|---|---|---|
| Normal app | itself only | install |
| **Accessibility Service** ← Kitty | read + drive other apps, screenshots, notifications | one toggle |
| Shizuku / ADB-granted | shell-level: silent-ish install, raw input | one-time ADB command |
| Root | everything | unlock + root |
| System app in a custom ROM | true input injection, silent install, no toggle, immune to battery-killing | flash the whole OS |

A custom ROM buys the last ~10–15% (silent install, no user toggle, escape OEM
battery management, read `FLAG_SECURE` screens). It costs becoming an OS vendor:
per-device driver/HAL blobs, the Android-version + security-patch treadmill, and
**loss of Google Play certification** (uncertified ROM → Play Integrity fails →
banking apps, Wallet, some streaming refuse to run). Distribution becomes
flashing — consumer-hostile — unless you ship your own hardware.

Revealed answer from the field: every serious mobile-agent project — Kitty,
PokeClaw, DroidRun's portal — chose the Accessibility Service. None built an OS.

---

## 4. Building a new OS + new phone

### "New OS" is really an AOSP fork

Nobody writes a new OS from scratch — that is a 1,000-engineer, decade effort.
Every "AI phone," including Rabbit's "rabbit OS," is an **AOSP (Android) fork**
with a custom shell and the agent baked in as a system service. That part is
doable, and it is where true OS-level control lives.

### "New phone" makes it a hardware company

You do not build silicon — you go to an **ODM** (Wingtech, Huaqin, Longcheer)
for a reference design, customize, and commit to a production run:

- **Minimum order quantities of 10,000+ units** — pre-paid before a single sale.
- **Certification**: FCC, CE, SAR, carrier acceptance.
- **Capital**: realistically **$15–30M+** before first revenue, plus supply
  chain, RMA, warranty, support.
- **Ecosystem trap**: working apps require **Google Play**, which means a
  license agreement with Google + GMS certification. Without Play, banking,
  Wallet, ride-share, streaming break. With Play, your only differentiation is
  the agent layer — which you could have shipped as an app.

### The graveyard

Building a new phone has one of the worst success rates in tech.

| Who | Resources | Outcome |
|---|---|---|
| Humane Ai Pin (ex-Apple founders) | ~$230M raised | Launched 2024 → catastrophic reviews → sold to HP for parts, devices bricked, 2025 |
| Rabbit R1 | ~$30M | Shipped → exposed as essentially an Android app in a box → panned |
| Essential (Andy Rubin — created Android) | ~$300M | One phone, folded in 3 years |
| Amazon Fire Phone | Amazon's war chest | Dead in ~12 months |
| Windows Phone | Microsoft — tens of billions | Dead |
| Firefox OS / Ubuntu Touch / Tizen | Mozilla / Canonical / Samsung | Dead or niche |

The creator of Android, the richest companies on earth, and the best-funded
AI-hardware startup of 2024 all died in phones. The only new phone brands that
survived in 20 years (Xiaomi, OnePlus, Nothing) did not make a new OS — they
made Android skins competing on hardware and price, riding Google's ecosystem.

### The one honest argument for it

If the endgame genuinely requires uncompromised OS-level control, iOS will never
give it, and even Android's Accessibility Service is a revocable toggle subject
to OEM battery-killing. To ever ship the *uncompromised* agentic phone, you
eventually need your own hardware. That thesis is not wrong — but "eventually
need hardware" ≠ "build hardware now."

### Verdict & sequencing

**Building the OS + phone is not the right move now. It is a round-2 move.**

- The phone is the hardest, most capital-intensive, highest-failure thing in
  tech. It answers *"will people switch phones?"* — but the prerequisite
  question, *"do people want the agent at all?"*, is still unanswered.
- That first question costs ~$0 in hardware: Kitty is already an Android app,
  and the Accessibility Service already gives it real device control. Ship it,
  get users, measure retention.
- Humane is the cautionary tale: they built the device first, around an
  unproven paradigm, and $230M evaporated because the paradigm was never
  validated.

Correct sequence: **prove the agent as software → get users who love it → then
the phone becomes a fundable, de-risked story** ("we have N users obsessed with
this agent; now we build the hardware it deserves"). Investors fund that. They
do not fund "we will build a phone, an OS, an agent, and a company at once."

Build the phone when traction has earned the right to. Until then, it is a way
to avoid finding out whether anyone wants Kitty. Find that out first.
