# Kitty

Kitty is an agent-first phone experience.

> **📲 Download:** Grab the latest installable APK from the [Releases page](../../releases/latest).
> Sideload it onto an Android phone (you'll need to allow "install from unknown sources"), since
> Kitty is **not** on the Play Store — see [Why Kitty isn't on the Play Store](#why-kitty-isnt-on-the-play-store) for the honest reason why.

Today, smartphones are organized around apps. Users learn which app does what, jump between
screens, copy information across silos, and adapt their behavior to software that was built for
someone else's generic workflow.

Kitty starts from a different premise: the phone should understand what you want and act with you.
You speak or type a task, Kitty plans the steps, uses the phone safely, and completes the work
through the fastest available path: native Android intents, direct service APIs, or visible UI
automation when an app gives us no better route.

## The Vision

The long-term vision is an Agent Phone.

An Agent Phone still has the essentials: phone, messages, camera, maps, browser, wallet, settings,
and the core utilities people expect from a modern device. But the center of gravity changes.
Instead of filling your home screen with hundreds of apps, the agent becomes the primary interface.

You ask for outcomes:

- "Plan dinner with Sarah near my office and send her the options."
- "Make me a simple app to track my migraine triggers."
- "Build a packing checklist for this trip and remind me what I still need."
- "Create a tiny CRM for the ten investors I am talking to this month."

For common needs, Kitty uses the essential system apps. For personal needs, Kitty can generate
small, purpose-built apps from reusable components. The phone becomes truly personal because the
software on it can be shaped around the user's exact life, work, taste, constraints, and routines.

## Beyond The App Store

The App Store model is powerful, but it is optimized for broad categories and mass-market use
cases. Most people also have countless tiny needs that are too specific to justify a standalone
startup, yet valuable enough that a custom tool would help.

Kitty's bet is that the next store is not only a catalog of finished apps. It is a place where:

- users generate personal apps from natural language;
- creators publish useful app components, workflows, and templates;
- the agent assembles those pieces into software that matches each user;
- popular generated apps can be shared, remixed, and installed by others.

That creates a new kind of marketplace: part app store, part component library, part agent skill
network.

## Product Today

The current product is an Android agent prototype focused on phone control:

- wake-word activation with local on-device detection;
- speech-to-text through a Cloudflare Worker proxy;
- Claude-powered planning behind a secure proxy;
- Android Accessibility for screen perception and UI actions;
- direct Android intents for faster background-capable actions;
- visual touch feedback so users can see what Kitty is doing;
- PostHog analytics for product learning.

This is the practical wedge: make the agent useful on today's Android phones, learn the action
surface, and build toward a native agent-first operating layer.

## Why It Matters

For consumers, Kitty means less app hunting and more direct completion. The phone starts to feel
like a capable assistant instead of a grid of tools.

For developers and creators, Kitty opens a path to distribute components, workflows, and generated
apps without needing to build a full mobile product from scratch.

For investors, Kitty is a wedge into the next mobile platform shift: from app-centric phones to
agent-centric phones, where personalization, task execution, and generated software become the
new interface layer.

## Demos

Seeing is believing. Kitty is easiest to understand in motion — watching it hear a wake word, look at
the screen, and actually drive the phone to finish a task. Real-device walkthroughs below (wake word →
plan → on-screen actions → spoken reply).

> If a video doesn't play inline on your client, use the **▶ Watch** link under it.

<video src="https://github.com/mikedistribute/kitty/raw/main/assets/0602.mp4" controls muted playsinline width="320"></video>

[▶ Watch demo 1](https://github.com/mikedistribute/kitty/raw/main/assets/0602.mp4)

<video src="https://github.com/mikedistribute/kitty/raw/main/assets/kitty_x_2.mp4" controls muted playsinline width="320"></video>

[▶ Watch demo 2](https://github.com/mikedistribute/kitty/raw/main/assets/kitty_x_2.mp4)

_More coming on [YouTube](https://www.youtube.com/@bmikdaam)._

## Why Kitty isn't on the Play Store

People keep asking why they can't just install Kitty from Google Play. Short answer: **I literally
can't ship it there right now**, and the biggest reason is a real Google Play policy that Kitty runs
straight into. Here's the honest breakdown.

### ⚠️ Publishing to Play Store — the one real blocker

There's a genuine policy risk worth knowing before anyone invests in a store listing:

1. **No release signing key yet.** The AAB isn't signed with a real upload key — `build.gradle.kts`
   has no `signingConfig`. A keystore has to be generated
   (`keytool -genkey -v -keystore kitty-upload.jks -alias kitty -keyalg RSA -keysize 2048 -validity 10000`),
   wired into a release `signingConfig`, and **backed up** — lose it and the app can never be updated.

2. **🚩 The Accessibility policy blocker.** Kitty drives the phone via the `AccessibilityService` for
   general automation, **not** to assist users with disabilities. Google Play's policy restricts
   Accessibility API use to genuine accessibility purposes, and general-automation / agent apps are
   frequently rejected or removed. The same scrutiny applies to the mic, foreground-service, and
   notification-listener permissions. **This is the single most likely reason a Play submission
   fails.** The disclosure / justification strategy has to be resolved first (see
   [PLATFORM-STRATEGY.md](PLATFORM-STRATEGY.md)). Sideloading / a closed testing track avoids this
   short-term — which is exactly why Kitty ships as a downloadable APK here instead.

3. **Listing requirements.** A Play listing also needs a privacy policy URL, a Data Safety form
   (Kitty sends mic audio + screen content to OpenAI / Anthropic / ElevenLabs via the Worker — that
   must be disclosed), a content rating, screenshots, and a target-audience declaration.

**Bottom line:** the Accessibility policy is why Kitty isn't on the Play Store. Until the disclosure
strategy is sorted (or Kitty moves to a native agent layer that doesn't lean on the Accessibility
API), sideloading the APK from [Releases](../../releases/latest) is the way to run it.

## Architecture At A Glance

Kitty is split into two main surfaces:

- `android/`: Kotlin Android app, foreground services, accessibility runtime, voice, overlays,
  analytics, and task execution.
- `worker/`: Cloudflare Worker proxy that keeps provider API keys off-device and routes AI/STT
  traffic securely.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the engineering map and [android/README.md](android/README.md)
for local Android setup.
