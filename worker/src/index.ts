/**
 * Kitty Claude Proxy Worker
 *
 * Keeps Anthropic credentials off-device and normalizes Claude responses for
 * the Kotlin Android client.
 */

interface Env {
  ANTHROPIC_API_KEY: string;
  ASSEMBLYAI_API_KEY?: string;
  ELEVENLABS_API_KEY?: string;
  ELEVENLABS_VOICE_ID?: string;
  ELEVENLABS_MODEL_ID?: string;
  ANTHROPIC_VERSION?: string;
  DEFAULT_CLAUDE_MODEL?: string;
}

type ClaudeRole = "user" | "assistant";

interface KittyClaudeMessage {
  role: ClaudeRole;
  content: string;
}

interface KittyClaudeRequest {
  system: string;
  messages: KittyClaudeMessage[];
  model?: string;
  max_tokens?: number;
  maxTokens?: number;
}

interface KittyAction {
  type: string;
  targetElementId?: number;
  text?: string;
  appPackageName?: string;
  url?: string;
  phoneNumber?: string;
  emailAddress?: string;
  subject?: string;
  amount?: number;
}

interface KittyClaudeResponse {
  text: string;
  actions: KittyAction[];
}

interface AnthropicTextBlock {
  type: "text";
  text: string;
}

interface AnthropicMessagesResponse {
  content?: AnthropicTextBlock[];
}

const OUTPUT_CONTRACT = `

Return either plain text or a JSON object with this exact shape:
{
  "text": "short user-facing explanation",
  "actions": [
    {
      "type": "tap|long_press|type_text|back|home|open_app|open_url|share_text|dial|compose_email|scroll_up|scroll_down|wait|done",
      "targetElementId": 1,
      "text": "optional text",
      "appPackageName": "optional package name",
      "url": "optional URL",
      "phoneNumber": "optional phone number",
      "emailAddress": "optional email address",
      "subject": "optional email subject",
      "amount": 1000
    }
  ]
}
Prefer one small safe action at a time. Do not invent element IDs.
Prefer direct background-capable routes like open_url, share_text, dial, compose_email, or open_app before UI automation.
`;

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);

    if (request.method === "OPTIONS") {
      return withCors(new Response(null, { status: 204 }));
    }

    if (request.method === "GET" && url.pathname === "/health") {
      return json({ ok: true, service: "kitty-worker" });
    }

    if (request.method !== "POST") {
      return json({ error: "Method not allowed" }, 405);
    }

    try {
      if (url.pathname === "/v1/claude/messages") {
        return await handleKittyClaudeMessages(request, env);
      }
      if (url.pathname === "/v1/stt/assemblyai/token") {
        return await handleAssemblyAITemporaryToken(env);
      }
      if (url.pathname === "/v1/tts/elevenlabs") {
        return await handleElevenLabsTts(request, env);
      }
    } catch (error) {
      console.error(`[${url.pathname}]`, error);
      return json({ error: "Worker request failed" }, 500);
    }

  return json({ error: "Not found" }, 404);
  },
};

async function handleAssemblyAITemporaryToken(env: Env): Promise<Response> {
  console.log("[stt] AssemblyAI temporary token requested.");
  if (!env.ASSEMBLYAI_API_KEY) {
    console.error("[stt] ASSEMBLYAI_API_KEY is not configured.");
    return json({ error: "ASSEMBLYAI_API_KEY is not configured" }, 500);
  }

  const assemblyResponse = await fetch("https://streaming.assemblyai.com/v3/token?expires_in_seconds=60", {
    method: "GET",
    headers: {
      Authorization: env.ASSEMBLYAI_API_KEY,
    },
  });

  const responseText = await assemblyResponse.text();
  console.log(`[stt] AssemblyAI token response status=${assemblyResponse.status} bytes=${responseText.length}.`);
  if (!assemblyResponse.ok) {
    console.error(
      `AssemblyAI token error ${assemblyResponse.status}: ${responseText.slice(0, 1000)}`,
    );
    return json(
      { error: "AssemblyAI token request failed", status: assemblyResponse.status },
      assemblyResponse.status,
    );
  }

  const body = parseJson<{ token?: string; expires_in_seconds?: number }>(responseText);
  if (!body.token) {
    return json({ error: "AssemblyAI token response missing token" }, 502);
  }

  return json({ token: body.token, expiresInSeconds: body.expires_in_seconds ?? 60 });
}

interface KittyTtsRequest {
  text: string;
  voiceId?: string;
  modelId?: string;
  stability?: number;
  similarityBoost?: number;
}

async function handleElevenLabsTts(request: Request, env: Env): Promise<Response> {
  if (!env.ELEVENLABS_API_KEY) {
    return json({ error: "ELEVENLABS_API_KEY is not configured" }, 500);
  }

  const body = await readJson<KittyTtsRequest>(request);
  const text = typeof body.text === "string" ? body.text.trim() : "";
  if (text.length === 0) {
    return json({ error: "Request body requires a non-empty text field." }, 400);
  }

  const voiceId = body.voiceId || env.ELEVENLABS_VOICE_ID;
  if (!voiceId) {
    return json({ error: "voiceId or ELEVENLABS_VOICE_ID must be set" }, 500);
  }

  const elevenResponse = await fetch(
    `https://api.elevenlabs.io/v1/text-to-speech/${voiceId}`,
    {
      method: "POST",
      headers: {
        "xi-api-key": env.ELEVENLABS_API_KEY,
        "content-type": "application/json",
        accept: "audio/mpeg",
      },
      body: JSON.stringify({
        text,
        model_id: body.modelId || env.ELEVENLABS_MODEL_ID || "eleven_flash_v2_5",
        voice_settings: {
          stability: body.stability ?? 0.5,
          similarity_boost: body.similarityBoost ?? 0.75,
        },
      }),
    },
  );

  if (!elevenResponse.ok) {
    const errorText = await elevenResponse.text();
    console.error(`ElevenLabs error ${elevenResponse.status}: ${errorText.slice(0, 1000)}`);
    return json(
      { error: "ElevenLabs request failed", status: elevenResponse.status },
      elevenResponse.status,
    );
  }

  return withCors(
    new Response(elevenResponse.body, {
      status: 200,
      headers: {
        "content-type": elevenResponse.headers.get("content-type") || "audio/mpeg",
        "cache-control": "no-cache",
      },
    }),
  );
}

async function handleKittyClaudeMessages(
  request: Request,
  env: Env,
): Promise<Response> {
  if (!env.ANTHROPIC_API_KEY) {
    return json({ error: "ANTHROPIC_API_KEY is not configured" }, 500);
  }

  const kittyRequest = await readJson<KittyClaudeRequest>(request);
  const anthropicRequest = toAnthropicRequest(kittyRequest, env);

  const anthropicResponse = await fetch("https://api.anthropic.com/v1/messages", {
    method: "POST",
    headers: {
      "x-api-key": env.ANTHROPIC_API_KEY,
      "anthropic-version": env.ANTHROPIC_VERSION ?? "2023-06-01",
      "content-type": "application/json",
    },
    body: JSON.stringify(anthropicRequest),
  });

  const responseText = await anthropicResponse.text();

  if (!anthropicResponse.ok) {
    console.error(
      `Anthropic error ${anthropicResponse.status}: ${responseText.slice(0, 1000)}`,
    );
    return json(
      { error: "Anthropic request failed", status: anthropicResponse.status },
      anthropicResponse.status,
    );
  }

  const anthropicBody = parseJson<AnthropicMessagesResponse>(responseText);
  const text = extractText(anthropicBody);

  return json(parseKittyResponse(text));
}

function toAnthropicRequest(request: KittyClaudeRequest, env: Env) {
  assertKittyRequest(request);

  return {
    model: normalizeModel(request.model, env),
    max_tokens: request.max_tokens ?? request.maxTokens ?? 1024,
    system: `${request.system}${OUTPUT_CONTRACT}`,
    messages: request.messages.map((message) => ({
      role: message.role,
      content: message.content,
    })),
  };
}

function assertKittyRequest(request: KittyClaudeRequest): void {
  if (!request || typeof request !== "object") {
    throw new Error("Request body must be a JSON object.");
  }
  if (typeof request.system !== "string") {
    throw new Error("Request body requires a string system field.");
  }
  if (!Array.isArray(request.messages) || request.messages.length === 0) {
    throw new Error("Request body requires at least one message.");
  }
}

function normalizeModel(model: string | undefined, env: Env): string {
  if (!model || model === "claude-sonnet-4-5") {
    return env.DEFAULT_CLAUDE_MODEL ?? "claude-sonnet-4-5-20250929";
  }
  return model;
}

async function readJson<T>(request: Request): Promise<T> {
  try {
    return (await request.json()) as T;
  } catch {
    throw new Error("Invalid JSON request body.");
  }
}

function parseJson<T>(text: string): T {
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new Error("Invalid JSON response from Anthropic.");
  }
}

function extractText(response: AnthropicMessagesResponse): string {
  return response.content
    ?.filter((block) => block.type === "text")
    .map((block) => block.text)
    .join("\n")
    .trim() ?? "";
}

function parseKittyResponse(text: string): KittyClaudeResponse {
  const jsonText = extractJsonObject(text);
  if (jsonText) {
    try {
      const parsed = JSON.parse(jsonText) as Partial<KittyClaudeResponse>;
      return {
        text: typeof parsed.text === "string" ? parsed.text : text,
        actions: Array.isArray(parsed.actions) ? parsed.actions : [],
      };
    } catch {
      // Fall through to plain text.
    }
  }

  return {
    text,
    actions: [],
  };
}

function extractJsonObject(text: string): string | null {
  const trimmed = text.trim();
  if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
    return trimmed;
  }

  const fenced = trimmed.match(/```(?:json)?\s*([\s\S]*?)\s*```/);
  if (fenced?.[1]?.trim().startsWith("{")) {
    return fenced[1].trim();
  }

  return null;
}

function json(body: unknown, status = 200): Response {
  return withCors(
    new Response(JSON.stringify(body), {
      status,
      headers: {
        "content-type": "application/json; charset=utf-8",
      },
    }),
  );
}

function withCors(response: Response): Response {
  const headers = new Headers(response.headers);
  headers.set("access-control-allow-origin", "*");
  headers.set("access-control-allow-methods", "GET,POST,OPTIONS");
  headers.set("access-control-allow-headers", "content-type,x-kitty-platform");
  return new Response(response.body, {
    status: response.status,
    statusText: response.statusText,
    headers,
  });
}
