# Kitty

Kitty is an agent-first phone experience.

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

## Architecture At A Glance

Kitty is split into two main surfaces:

- `android/`: Kotlin Android app, foreground services, accessibility runtime, voice, overlays,
  analytics, and task execution.
- `worker/`: Cloudflare Worker proxy that keeps provider API keys off-device and routes AI/STT
  traffic securely.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the engineering map and [android/README.md](android/README.md)
for local Android setup.
