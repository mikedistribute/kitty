# Kitty Worker

Cloudflare Worker proxy for Kitty's Android app.

The Android app calls this Worker instead of Anthropic or AssemblyAI directly, so provider API keys stay in Cloudflare secrets and never ship in the APK.

## Routes

- `GET /health` returns service status.
- `POST /v1/claude/messages` accepts Kitty's Android Claude request shape and returns Kitty's normalized response shape.
- `POST /v1/stt/assemblyai/token` returns a one-time AssemblyAI Universal Streaming token for the Android STT WebSocket.

## Local Development

```bash
npm install
cp .dev.vars.example .dev.vars
npm run dev
```

## Deploy

```bash
wrangler secret put ANTHROPIC_API_KEY
wrangler secret put ASSEMBLYAI_API_KEY
npm run deploy
```

Set Android's `KITTY_CLAUDE_PROXY_BASE_URL` to the deployed Worker URL.
