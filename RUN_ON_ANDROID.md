# Run Kitty on Android

End-to-end steps to get the Kitty app installed and working on a physical Android device.

## Prerequisites

- Android Studio (Hedgehog or newer) with **Android SDK 34+**.
- JDK 17.
- A physical Android device on **Android 13+** (API 33+). The wake-word + foreground-service + accessibility flow does not work well on emulators.
- USB cable, and **USB debugging** enabled on the device (Settings → About phone → tap *Build number* 7 times → Settings → Developer options → USB debugging).
- Accounts / keys:
  - Anthropic API key (used by the Worker, **not** the app).
  - Picovoice Console account → access key (free for personal use).
  - PostHog project → API key + host.
  - A Cloudflare account (for the Worker).

## 1. Deploy the Cloudflare Worker proxy

The Android app never talks to Anthropic directly — it calls the Worker.

```bash
cd worker
npm install
cp .dev.vars.example .dev.vars   # for local dev only
# put your Anthropic key into Cloudflare secrets
npx wrangler login
npx wrangler secret put ANTHROPIC_API_KEY
npm run deploy
```

Copy the deployed URL (looks like `https://kitty-agent.<you>.workers.dev`) — you'll paste it into `local.properties` next.

Quick smoke test:

```bash
curl https://kitty-agent.<you>.workers.dev/health
```

## 2. Configure the Android project

```bash
cd android
cp local.properties.example local.properties
```

Edit `android/local.properties`:

```properties
sdk.dir=/Users/<you>/Library/Android/sdk          # macOS default
KITTY_CLAUDE_PROXY_BASE_URL=https://kitty-agent.<you>.workers.dev
KITTY_POSTHOG_API_KEY=phc_xxx
KITTY_POSTHOG_HOST=https://us.i.posthog.com
KITTY_PICOVOICE_ACCESS_KEY=pv_xxx
# Optional. Leave blank to fall back to Porcupine's built-in "Computer" keyword.
KITTY_WAKE_WORD_KEYWORD_PATH=
```

(Optional) custom "Kitty" wake word: generate a `.ppn` in the Picovoice Console for Android, drop it at `android/app/src/main/assets/wake_words/Kitty_en_android.ppn`, and set `KITTY_WAKE_WORD_KEYWORD_PATH=wake_words/Kitty_en_android.ppn`.

## 3. Build and install the APK

### Option A — Android Studio (recommended)

1. Open `android/` as a project (File → Open).
2. Let it sync Gradle.
3. Plug in the device, accept the RSA prompt.
4. Pick the device in the toolbar and click **Run ▶**.

### Option B — command line

The repo doesn't ship a `gradlew` wrapper, so use a system Gradle (8.5+) or generate a wrapper once from Android Studio (Tasks → wrapper).

```bash
cd android
gradle :app:installDebug          # installs on the connected device
adb shell am start -n com.kitty.agent/.MainActivity
```

## 4. Grant runtime permissions on the device

The first launch will prompt for these — accept all of them. If you skipped any, fix from Settings:

1. **Microphone** — required for wake word + speech recognition.
2. **Notifications** (Android 13+) — required so the foreground services can show their ongoing notification.
3. **Battery optimization → Don't optimize** — keeps the wake-word and agent services alive in the background.
4. **Display over other apps** (`SYSTEM_ALERT_WINDOW`) — needed for the agent UI overlays.
5. **Accessibility Service**:
   Settings → Accessibility → Installed apps → **Kitty** → toggle on. This is the channel through which Kitty taps, types, scrolls, and reads the screen.

## 5. Use it

1. Open the app and tap the button to start the wake-word service. A persistent notification appears.
2. Say the wake word (`"Computer"` by default, or your custom `Kitty` keyword).
3. After the chime / prompt, speak a task — e.g. *"open Gmail and compose an email to Alex"*.
4. The `AgentForegroundService` takes over: Claude returns one structured action at a time, and `BackgroundActionExecutor` routes it:
   - `open_app`, `open_url`, `share_text`, `dial`, `compose_email` → Android intents.
   - `tap`, `long_press`, `type_text`, `scroll_up`, `scroll_down`, `back`, `home` → Accessibility Service.
   - `wait`, `done` → handled internally.
5. Watch progress + final status in the foreground notification.

## Troubleshooting

- **`SDK location not found`** — set `sdk.dir` in `local.properties` (or `ANDROID_HOME`).
- **`401` / `403` from the proxy** — `ANTHROPIC_API_KEY` not set as a Cloudflare secret, or the Worker URL in `local.properties` is wrong.
- **Wake word never triggers** — Picovoice access key missing/invalid, microphone permission denied, or the foreground service was killed by battery optimization.
- **Agent doesn't tap anything** — Accessibility Service is off. Re-enable it in Settings; Android disables it after force-stops or some OTA updates.
- **Logs**: `adb logcat -s Kitty:* AgentRuntime:* WakeWord:* AgentForegroundService:*`.
