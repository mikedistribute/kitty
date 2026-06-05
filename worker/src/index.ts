/**
 * Kitty AI Proxy Worker
 *
 * Keeps provider credentials off-device and proxies Kitty's AI helpers. The
 * Android app owns phone-control loops; this worker forwards legacy Claude
 * turns, mints realtime client secrets, and runs hosted web search.
 */

interface Env {
  ANTHROPIC_API_KEY: string;
  ASSEMBLYAI_API_KEY?: string;
  ELEVENLABS_API_KEY?: string;
  ELEVENLABS_VOICE_ID?: string;
  ELEVENLABS_MODEL_ID?: string;
  OPENAI_API_KEY?: string;
  XAI_API_KEY?: string;
  ANTHROPIC_VERSION?: string;
  DEFAULT_CLAUDE_MODEL?: string;
  DEFAULT_REALTIME_MODEL?: string;
  DEFAULT_REALTIME_VOICE?: string;
  DEFAULT_REALTIME_PROVIDER?: string;
  DEFAULT_SEARCH_MODEL?: string;
}

type ClaudeRole = "user" | "assistant";

/** A message whose content is plain text or a list of Anthropic content blocks. */
interface AnthropicMessage {
  role: ClaudeRole;
  content: unknown;
}

/** Client-side tool definition supplied by the Android app. */
interface AnthropicToolDef {
  name: string;
  description?: string;
  input_schema: unknown;
}

interface KittyAgentRequest {
  system: string;
  messages: AnthropicMessage[];
  tools?: AnthropicToolDef[];
  model?: string;
  max_tokens?: number;
  maxTokens?: number;
}

/** Anthropic server tool — runs web search server-side, no client round-trip. */
const WEB_SEARCH_TOOL = {
  type: "web_search_20250305",
  name: "web_search",
  max_uses: 5,
} as const;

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
      if (url.pathname === "/v1/realtime/session") {
        return await handleRealtimeSession(request, env);
      }
      if (url.pathname === "/v1/search/web") {
        return await handleOpenAiWebSearch(request, env);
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

interface KittyRealtimeSessionRequest {
  provider?: string;
  model?: string;
  voice?: string;
  safetyIdentifier?: string;
}

interface KittySearchRequest {
  query?: string;
  model?: string;
  allowedDomains?: string[];
  externalWebAccess?: boolean;
  country?: string;
  city?: string;
  region?: string;
  timezone?: string;
}

interface UpstreamRealtimeSecret {
  value?: string;
  secret?: string;
  client_secret?: {
    value?: string;
    expires_at?: number;
  };
  expires_at?: number;
}

type RealtimeProvider = "openai" | "xai";

async function handleRealtimeSession(request: Request, env: Env): Promise<Response> {
  const body = await readJson<KittyRealtimeSessionRequest>(request).catch(
    () => ({} as KittyRealtimeSessionRequest),
  );
  const requestedModel = body.model || env.DEFAULT_REALTIME_MODEL || "gpt-realtime-2";
  const provider = realtimeProvider(body.provider || env.DEFAULT_REALTIME_PROVIDER, requestedModel);
  const model = normalizeRealtimeModel(requestedModel, provider);
  const voice = normalizeRealtimeVoice(body.voice, env.DEFAULT_REALTIME_VOICE, provider);

  if (provider === "xai") {
    return await handleXaiRealtimeSession(env, model, voice);
  }
  return await handleOpenAiRealtimeSession(env, model, voice, body.safetyIdentifier);
}

async function handleOpenAiRealtimeSession(
  env: Env,
  model: string,
  voice: string,
  safetyIdentifier?: string,
): Promise<Response> {
  if (!env.OPENAI_API_KEY) {
    return json({ error: "OPENAI_API_KEY is not configured" }, 500);
  }

  const response = await fetch("https://api.openai.com/v1/realtime/client_secrets", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${env.OPENAI_API_KEY}`,
      "content-type": "application/json",
      ...(safetyIdentifier ? { "OpenAI-Safety-Identifier": safetyIdentifier } : {}),
    },
    body: JSON.stringify({
      session: {
        type: "realtime",
        model,
        audio: {
          output: { voice },
        },
      },
    }),
  });

  const text = await response.text();
  if (!response.ok) {
    console.error(`OpenAI realtime session error ${response.status}: ${text.slice(0, 1000)}`);
    return json({ error: "OpenAI realtime session request failed", status: response.status }, response.status);
  }

  const secret = parseJson<UpstreamRealtimeSecret>(text);
  const token = extractRealtimeToken(secret);
  if (!token) return json({ error: "OpenAI realtime session response missing token" }, 502);

  return json({
    provider: "openai",
    model,
    voice,
    websocketUrl: `wss://api.openai.com/v1/realtime?model=${encodeURIComponent(model)}`,
    token,
    expiresAt: secret.expires_at ?? secret.client_secret?.expires_at,
  });
}

async function handleXaiRealtimeSession(
  env: Env,
  model: string,
  voice: string,
): Promise<Response> {
  if (!env.XAI_API_KEY) {
    return json({ error: "XAI_API_KEY is not configured" }, 500);
  }

  const response = await fetch("https://api.x.ai/v1/realtime/client_secrets", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${env.XAI_API_KEY}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({
      expires_after: { seconds: 300 },
    }),
  });

  const text = await response.text();
  if (!response.ok) {
    console.error(`xAI realtime session error ${response.status}: ${text.slice(0, 1000)}`);
    return json({ error: "xAI realtime session request failed", status: response.status }, response.status);
  }

  const secret = parseJson<UpstreamRealtimeSecret>(text);
  const token = extractRealtimeToken(secret);
  if (!token) return json({ error: "xAI realtime session response missing token" }, 502);

  return json({
    provider: "xai",
    model,
    voice,
    websocketUrl: `wss://api.x.ai/v1/realtime?model=${encodeURIComponent(model)}`,
    token,
    expiresAt: secret.expires_at ?? secret.client_secret?.expires_at,
  });
}

function realtimeProvider(provider: string | undefined, model: string): RealtimeProvider {
  const normalized = provider?.trim().toLowerCase();
  if (normalized === "xai" || normalized === "grok") return "xai";
  if (normalized === "openai") return "openai";
  return model.trim().toLowerCase().startsWith("grok-") ? "xai" : "openai";
}

function normalizeRealtimeModel(model: string, provider: RealtimeProvider): string {
  const trimmed = model.trim();
  if (trimmed) return trimmed;
  return provider === "xai" ? "grok-voice-latest" : "gpt-realtime-2";
}

function defaultRealtimeVoice(provider: RealtimeProvider): string {
  return provider === "xai" ? "eve" : "marin";
}

function normalizeRealtimeVoice(
  requestedVoice: string | undefined,
  envVoice: string | undefined,
  provider: RealtimeProvider,
): string {
  const selected = (requestedVoice || envVoice || "").trim();
  if (!selected) return defaultRealtimeVoice(provider);
  if (provider === "xai" && OPENAI_REALTIME_VOICES.has(selected.toLowerCase())) {
    return defaultRealtimeVoice(provider);
  }
  return selected;
}

function extractRealtimeToken(secret: UpstreamRealtimeSecret): string {
  return (secret.value || secret.secret || secret.client_secret?.value || "").trim();
}

async function handleOpenAiWebSearch(request: Request, env: Env): Promise<Response> {
  if (!env.OPENAI_API_KEY) {
    return json({ error: "OPENAI_API_KEY is not configured" }, 500);
  }

  const body = await readJson<KittySearchRequest>(request);
  const query = typeof body.query === "string" ? body.query.trim() : "";
  if (!query) {
    return json({ error: "Request body requires a non-empty query field." }, 400);
  }

  const model = normalizeSearchModel(body.model, env);
  const response = await fetch("https://api.openai.com/v1/responses", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${env.OPENAI_API_KEY}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({
      model,
      ...(supportsReasoningEffort(model) ? { reasoning: { effort: "low" } } : {}),
      tools: [openAiWebSearchTool(body)],
      tool_choice: "auto",
      include: ["web_search_call.action.sources"],
      max_output_tokens: 700,
      input: [
        "You are a hosted web-search helper for Kitty, a realtime voice Android agent.",
        "Use web search for this request and return a concise, source-grounded answer that can be spoken aloud.",
        "Keep the answer short unless the user clearly needs detail. Prefer fresh facts over background explanation.",
        `User request: ${query}`,
      ].join("\n\n"),
    }),
  });

  const text = await response.text();
  if (!response.ok) {
    console.error(`OpenAI web search error ${response.status}: ${text.slice(0, 1000)}`);
    return json({ error: "OpenAI web search request failed", status: response.status }, response.status);
  }

  const searchResponse = parseJson<OpenAiResponse>(text);
  return json({
    provider: "openai",
    model,
    query,
    answer: extractOpenAiResponseText(searchResponse),
    sources: extractOpenAiSources(searchResponse),
  });
}

type OpenAiResponse = {
  output_text?: string;
  output?: Array<Record<string, unknown>>;
};

type SearchSource = {
  title?: string;
  url: string;
};

function normalizeSearchModel(model: string | undefined, env: Env): string {
  const selected = (model || env.DEFAULT_SEARCH_MODEL || "").trim();
  return selected || "gpt-5-mini";
}

function supportsReasoningEffort(model: string): boolean {
  const normalized = model.trim().toLowerCase();
  return normalized.startsWith("gpt-5") || /^o\d/.test(normalized);
}

function openAiWebSearchTool(body: KittySearchRequest): Record<string, unknown> {
  const tool: Record<string, unknown> = {
    type: "web_search",
    external_web_access: body.externalWebAccess ?? true,
  };

  const allowedDomains = normalizeAllowedDomains(body.allowedDomains);
  if (allowedDomains.length > 0) {
    tool.filters = { allowed_domains: allowedDomains };
  }

  const userLocation = normalizeUserLocation(body);
  if (userLocation) {
    tool.user_location = userLocation;
  }

  return tool;
}

function normalizeAllowedDomains(domains: string[] | undefined): string[] {
  if (!Array.isArray(domains)) return [];
  const normalized = domains
    .map((domain) => (typeof domain === "string" ? domain.trim().toLowerCase() : ""))
    .map((domain) => domain.replace(/^https?:\/\//, "").replace(/\/.*$/, ""))
    .filter((domain) => domain.length > 0);
  return [...new Set(normalized)].slice(0, 100);
}

function normalizeUserLocation(body: KittySearchRequest): Record<string, string> | undefined {
  const location: Record<string, string> = { type: "approximate" };
  const country = typeof body.country === "string" ? body.country.trim().toUpperCase() : "";
  const city = typeof body.city === "string" ? body.city.trim() : "";
  const region = typeof body.region === "string" ? body.region.trim() : "";
  const timezone = typeof body.timezone === "string" ? body.timezone.trim() : "";

  if (/^[A-Z]{2}$/.test(country)) location.country = country;
  if (city) location.city = city;
  if (region) location.region = region;
  if (timezone) location.timezone = timezone;

  return Object.keys(location).length > 1 ? location : undefined;
}

function extractOpenAiResponseText(response: OpenAiResponse): string {
  if (typeof response.output_text === "string" && response.output_text.trim()) {
    return response.output_text.trim();
  }

  const parts: string[] = [];
  for (const item of response.output ?? []) {
    const content = Array.isArray(item.content) ? item.content : [];
    for (const block of content) {
      if (!block || typeof block !== "object") continue;
      const text = (block as Record<string, unknown>).text;
      if (typeof text === "string" && text.trim()) parts.push(text.trim());
    }
  }
  return parts.join("\n").trim();
}

function extractOpenAiSources(response: OpenAiResponse): SearchSource[] {
  const sources = new Map<string, SearchSource>();

  for (const item of response.output ?? []) {
    const action = item.action;
    if (action && typeof action === "object") {
      const actionSources = (action as Record<string, unknown>).sources;
      if (Array.isArray(actionSources)) addSourceObjects(sources, actionSources);
    }

    const content = Array.isArray(item.content) ? item.content : [];
    for (const block of content) {
      if (!block || typeof block !== "object") continue;
      const annotations = (block as Record<string, unknown>).annotations;
      if (Array.isArray(annotations)) addSourceObjects(sources, annotations);
    }
  }

  return [...sources.values()].slice(0, 8);
}

function addSourceObjects(target: Map<string, SearchSource>, values: unknown[]): void {
  for (const value of values) {
    if (!value || typeof value !== "object") continue;
    const source = value as Record<string, unknown>;
    const url = typeof source.url === "string" ? source.url.trim() : "";
    if (!url || target.has(url)) continue;
    const title = typeof source.title === "string" ? source.title.trim() : "";
    target.set(url, title ? { title, url } : { url });
  }
}

const OPENAI_REALTIME_VOICES = new Set([
  "alloy",
  "ash",
  "ballad",
  "coral",
  "echo",
  "sage",
  "shimmer",
  "verse",
  "marin",
  "cedar",
]);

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

/**
 * Proxies one turn of the agent's tool-use conversation to Anthropic and returns
 * the native response unchanged — the Android app parses tool_use blocks and
 * drives the loop.
 */
async function handleKittyClaudeMessages(
  request: Request,
  env: Env,
): Promise<Response> {
  if (!env.ANTHROPIC_API_KEY) {
    return json({ error: "ANTHROPIC_API_KEY is not configured" }, 500);
  }

  const kittyRequest = await readJson<KittyAgentRequest>(request);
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

  // Pass the native Anthropic response straight through to the app.
  return withCors(
    new Response(responseText, {
      status: 200,
      headers: { "content-type": "application/json; charset=utf-8" },
    }),
  );
}

function toAnthropicRequest(request: KittyAgentRequest, env: Env) {
  assertKittyRequest(request);

  const clientTools = (request.tools ?? []).map((tool) => ({
    name: tool.name,
    description: tool.description ?? "",
    input_schema: tool.input_schema,
  }));

  // web_search runs server-side; the app's phone-action tools run client-side.
  const tools: Array<Record<string, unknown>> = [WEB_SEARCH_TOOL, ...clientTools];
  // Cache the stable prefix (system prompt + every tool definition).
  if (tools.length > 0) {
    tools[tools.length - 1] = {
      ...tools[tools.length - 1],
      cache_control: { type: "ephemeral" },
    };
  }

  return {
    model: normalizeModel(request.model, env),
    max_tokens: request.max_tokens ?? request.maxTokens ?? 2048,
    system: [
      { type: "text", text: request.system, cache_control: { type: "ephemeral" } },
    ],
    tools,
    messages: request.messages.map((message) => ({
      role: message.role,
      content: message.content,
    })),
  };
}

function assertKittyRequest(request: KittyAgentRequest): void {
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
    throw new Error("Invalid JSON response from upstream.");
  }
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
