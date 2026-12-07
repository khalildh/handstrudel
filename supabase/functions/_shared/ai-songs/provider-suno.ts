// The Suno adapter (docs/ai-songs.md 6.7): speaks the Model Context Protocol to Suno's own MCP
// server (https://api.suno.com/mcp) and turns a take into a Suno cover, played in the apps through
// Suno's embed player.
//
// Everything Suno-specific is in `SUNO_MCP_BINDINGS` below, taken from the server's own
// `tools/list` (fixture: suno-mcp-tools.fixture.json) and a live test against the owner's account
// on 2026-12-06. The pipeline, one worker step at a time (6.5):
//
//   submit, state null          audio-upload-create {title} → PUT the take to its upload_url (https,
//                               host on the settings allow-list) → audio-upload-complete {id}
//                               → continue {phase: "uploaded", upload_id}
//   submit, "uploaded"          audio-retrieve {id}: still processing → continue (same state);
//                               complete → add the take to the uploads playlist (best effort)
//                               → continue {phase: "ready", upload_id}
//   submit, "ready"             audio-covers-create {id, idempotency_key, style, title} (the only
//                               call that costs credits) → accepted with the clip ids
//   poll                        audio-retrieve per clip id: pending until every clip is complete or
//                               error; then the complete clips with their metadata (no audio)
//   publishResult (per clip)    audio-settings {visibility: public, can_remix: false}; then the songs
//                               playlist (best effort). publish_pending or 409 → look again later
//   unpublish (delete, report)  audio-settings {visibility: private}; off the songs playlist
//   recover (unknown create)    audio-covers-create again with the SAME idempotency key and the same
//                               arguments, which answers the first call's result instead of making
//                               (and charging for) a second one; a definite refusal, or an unknown
//                               answer at any earlier phase, is "nothing started"
//
// Non-blocking by design: audio-wait would hold a worker step for up to ~50 s, so the adapter asks
// audio-retrieve and lets the worker's own polling do the waiting. The idempotency key is
// `handstrudel-<job id>-<upload id>-<attempt>`: a retry after a definite refusal is a new attempt
// (new key), a recovery after an unknown answer repeats the same attempt (same key), and a take
// uploaded again (Suno lost the first, 404) has a new upload id, so a key is never reused with
// different arguments (Suno refuses that). The upload links are
// one-hour credentials: never stored, logged or returned. Nothing here logs.
//
// Authentication (suno-auth.ts): SUNO_API_KEY if set, else the owner's Suno sign-in stored by
// tools/suno-signin.ts. The MCP URL is SUNO_MCP_URL if set, else the server above; either way its
// host must be exactly one of `serverHosts`, so the token can never be sent anywhere else.
import { MCP_DEFAULT_TIMEOUT_MS, McpClient, type McpToolResult, mcpEndpoint } from "./mcp-client.ts";
import { checkLink, safeRequest } from "./safe-fetch.ts";
import type { SunoAuth } from "./suno-auth.ts";
import {
  type AISongProvider, type AISongRequest, type DownloadLimits, type EmbedMeta, type PollOutcome, ProviderCallError,
  type ProviderResult, type ProviderState, type PublishOutcome, type RecoverContext, type RecoverOutcome,
  type SubmitOutcome,
} from "./types.ts";

export const IMPLEMENTED = true;

/** The one place that knows Suno's server. Sources: the server's tools/list and the live test of
 *  2026-12-06 (docs/ai-songs.md 6.8). */
export const SUNO_MCP_BINDINGS = {
  mcpUrl: "https://api.suno.com/mcp",
  /** Hosts SUNO_MCP_URL may name, exactly. */
  serverHosts: ["api.suno.com"] as readonly string[],
  /** Cover images come from cdn2.suno.ai; song pages are on suno.com. */
  imageHosts: ["suno.ai", "suno.com"] as readonly string[],
  embedBase: "https://suno.com/embed/",
  /** Upload (create, PUT up to 12 MiB, complete) is the slowest step: give it most of the 50 s. */
  submitTimeoutMs: 45_000,
  tools: {
    uploadCreate: "audio-upload-create",
    uploadComplete: "audio-upload-complete",
    retrieve: "audio-retrieve",
    cover: "audio-covers-create",
    settings: "audio-settings",
    playlistAdd: "playlists-add-clips",
    playlistRemove: "playlists-remove-clips",
    playlistList: "playlists-list",
    playlistCreate: "playlists-create",
  },
  uploadTitle: "HandStrudel take",
  coverTitle: "HandStrudel AI song",
  playlists: {
    songs: { name: "HandStrudel", visibility: "public" },
    uploads: { name: "HandStrudel Uploads", visibility: "private" },
  },
  /** The defaults of the settings columns (the migration's), used when no settings are read. */
  defaults: {
    songsPlaylistId: "be429198-eaf6-41ae-8859-6bf1e9a29986",
    uploadsPlaylistId: "43040c9b-cbb1-4e83-acc1-f44bc812f518",
    uploadHosts: ["suno-external-api-raw-prod.s3.us-east-2.amazonaws.com"],
  },
  /** Delays between steps, in seconds. */
  delays: { uploaded: 5, processing: 5, ready: 1, publishPending: 15, conflict: 10, rateLimited: 60, later: 30, quota: 900 },
} as const;

/** At most 12 + 36 + 1 + 64 + 1 + 16 characters: well inside the tool's 255. */
export const idempotencyKey = (jobId: string, uploadId: string, attempt: number) =>
  `handstrudel-${jobId.toLowerCase()}-${uploadId}-${Math.max(1, Math.trunc(attempt))}`;

/** The Suno settings the adapter reads (`ai_song_suno_config()`); null playlist: find or create by name. */
export type SunoConfig = { songsPlaylistId: string | null; uploadsPlaylistId: string | null; uploadHosts: readonly string[] };

export type SunoProviderDeps = {
  fetch: typeof fetch;
  now(): number;
  /** null: no way to authenticate is configured (not ready). */
  auth: SunoAuth | null;
  config?(): Promise<SunoConfig>;
};

export type SunoSettings = {
  /** SUNO_MCP_URL; the binding's URL when unset. */
  mcpUrl?: string;
  /** Tests only (scaled-down clocks). */
  callTimeoutMs?: number;
  stepWindowMs?: number;
};

/** One poll, recover, publish or unpublish (session open, the calls and the close) must end inside
 *  the worker's 20 s race (advance.ts PROVIDER_TIMEOUT_MS). */
export const STEP_WINDOW_MS = 18_000;
export const CLOSE_TIMEOUT_MS = 2_000;
/** The best-effort playlist calls inside submit get at most this. */
const PLAYLIST_CALL_MS = 8_000;
const MAX_CLIPS = 4;
const CLIP_ID = /^[0-9A-Za-z-]{1,64}$/;

/** The MCP endpoint if the setting (or the default) is a safe https URL on one of `serverHosts`. */
export function sunoEndpoint(mcpUrl: string | undefined): URL | null {
  const endpoint = mcpEndpoint(mcpUrl && mcpUrl.trim() !== "" ? mcpUrl : SUNO_MCP_BINDINGS.mcpUrl);
  if (!endpoint) return null;
  const host = endpoint.hostname.toLowerCase().replace(/\.$/, "");
  return SUNO_MCP_BINDINGS.serverHosts.includes(host) ? endpoint : null;
}

// ------------------------------------------------------------------ reading Suno's answers

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

/** Suno answers with JSON in a text content block (no structuredContent, FINDINGS step 1). */
export function toolJson(result: McpToolResult): Record<string, unknown> | null {
  if (result.structuredContent) return result.structuredContent;
  for (const block of result.content) {
    if (block.type !== "text" || typeof block.text !== "string") continue;
    const text = block.text.trim();
    if (!text.startsWith("{")) continue;
    try {
      const parsed = JSON.parse(text);
      if (isObject(parsed)) return parsed;
    } catch {
      // the next block may hold it
    }
  }
  return null;
}

export type SunoErrorKind =
  | "invalid" | "no_credit" | "forbidden" | "not_found" | "conflict" | "quota" | "rate_limited" | "busy" | "later"
  | "unknown";

const STATUS_KIND: Record<number, SunoErrorKind> = {
  400: "invalid", 402: "no_credit", 403: "forbidden", 404: "not_found", 409: "conflict", 429: "rate_limited",
  // 503 is Suno's documented "not yet" (covers-create: the source is still finishing; nothing was
  // made). Other 5xx may come from anywhere on the way and say nothing about what happened.
  500: "later", 502: "later", 503: "busy", 504: "later",
};
const CODE_KIND: Record<string, SunoErrorKind> = {
  quota_exceeded: "quota", insufficient_credits: "no_credit", rate_limited: "rate_limited",
  feature_not_on_plan: "forbidden", forbidden: "forbidden", not_found: "not_found", conflict: "conflict",
  requires_credit: "forbidden",
};

/** The kind of a Suno error: from a tool's `isError` answer (its JSON or text names an HTTP-like
 *  status and a code) or from a JSON-RPC error's detail word. A code wins over a status (a 429 may
 *  be `rate_limited` or `quota_exceeded`). */
export function sunoErrorKind(source: McpToolResult | ProviderCallError): SunoErrorKind {
  let status: number | null = null;
  let code: string | null = null;
  const look = (value: unknown) => {
    if (!isObject(value)) return;
    for (const key of ["status", "status_code", "http_status", "code"]) {
      const v = value[key];
      if (status === null && typeof v === "number" && Number.isInteger(v)) status = v;
      if (status === null && typeof v === "string" && /^[45][0-9]{2}$/.test(v)) status = Number(v);
    }
    for (const key of ["code", "error", "type", "error_code", "reason"]) {
      const v = value[key];
      if (code === null && typeof v === "string" && CODE_KIND[v.toLowerCase()]) code = v.toLowerCase();
      if (isObject(v)) look(v);
    }
  };
  if (source instanceof ProviderCallError) {
    const detail = source.detail ?? "";
    if (CODE_KIND[detail]) code = detail;
    else if (detail.startsWith("status_")) status = Number(detail.slice(7));
    else if (source.http !== null) status = source.http;
  } else {
    const texts: string[] = [];
    for (const block of source.content) {
      if (block.type !== "text" || typeof block.text !== "string") continue;
      texts.push(block.text);
      try {
        look(JSON.parse(block.text));
      } catch {
        // plain text: searched below
      }
    }
    if (source.structuredContent) look(source.structuredContent);
    const lower = texts.join("\n").slice(0, 8_192).toLowerCase();
    if (code === null) code = Object.keys(CODE_KIND).find((c) => lower.includes(c)) ?? null;
    if (status === null) {
      const m = /(?:^|[^0-9])([45][0-9]{2})(?![0-9])/.exec(lower);
      if (m) status = Number(m[1]);
    }
  }
  if (code !== null) return CODE_KIND[code];
  if (status !== null && STATUS_KIND[status]) return STATUS_KIND[status];
  if (status !== null && status >= 500) return "later";
  return "unknown";
}

export type SunoClip = {
  id: string;
  status: string;
  seconds: number | null;
  embed: EmbedMeta;
};

const text = (v: unknown, max: number): string | null => {
  if (typeof v !== "string") return null;
  const t = v.trim();
  return t === "" ? null : t.slice(0, max);
};

/** Only Suno's own song page and image links are kept. */
function songUrl(v: unknown): string | null {
  if (typeof v !== "string") return null;
  const m = /^https:\/\/suno\.com\/song\/([0-9A-Za-z-]{1,64})$/.exec(v.trim());
  return m ? m[0] : null;
}
function imageUrl(v: unknown): string | null {
  if (typeof v !== "string" || v.length > 400) return null;
  try {
    const url = checkLink(v.trim(), SUNO_MCP_BINDINGS.imageHosts);
    return /^\/[A-Za-z0-9._~/%-]+$/.test(url.pathname) && url.search === "" ? url.toString() : null;
  } catch {
    return null;
  }
}

/** One clip from an audio-retrieve (or audio-wait) answer: the object itself, or under `clip`. */
export function clipOf(body: Record<string, unknown> | null, expectedId?: string): SunoClip | null {
  let c: unknown = body;
  if (isObject(body) && isObject(body.clip)) c = body.clip;
  if (isObject(body) && Array.isArray(body.clips) && expectedId) {
    c = body.clips.find((x) => isObject(x) && x.id === expectedId) ?? c;
  }
  if (!isObject(c) || typeof c.id !== "string" || !CLIP_ID.test(c.id)) return null;
  if (expectedId && c.id !== expectedId) return null;
  const meta = isObject(c.metadata) ? c.metadata : {};
  const duration = typeof meta.duration === "number" && Number.isFinite(meta.duration) && meta.duration > 0 ? meta.duration : null;
  return {
    id: c.id,
    status: typeof c.status === "string" ? c.status.toLowerCase() : "unknown",
    seconds: duration,
    embed: {
      title: text(c.title, 256),
      style: text(meta.style, 1000),
      songUrl: songUrl(c.song_url),
      coverImageUrl: imageUrl(c.cover_image_url),
    },
  };
}

/** The playlist id in a playlists-create answer, or the one named `name` in a playlists-list answer. */
function playlistIdIn(body: Record<string, unknown> | null, name: string | null): string | null {
  if (!body) return null;
  if (name === null) return typeof body.id === "string" && CLIP_ID.test(body.id) ? body.id : null;
  const lists = [body, ...Object.values(body)].filter(Array.isArray) as unknown[][];
  for (const list of lists) {
    for (const item of list) {
      if (isObject(item) && item.name === name && typeof item.id === "string" && CLIP_ID.test(item.id)) return item.id;
    }
  }
  return null;
}

/** An AbortSignal that fires after `ms`, with a way to clear its timer. */
function windowSignal(ms: number, outer?: AbortSignal): { signal: AbortSignal; done(): void } {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(new Error("Suno MCP step time limit")), ms);
  const onAbort = () => controller.abort(outer?.reason);
  if (outer?.aborted) onAbort();
  else outer?.addEventListener("abort", onAbort, { once: true });
  return {
    signal: controller.signal,
    done: () => {
      clearTimeout(timer);
      outer?.removeEventListener("abort", onAbort);
    },
  };
}

const fail = (code: string, transient = true) => new ProviderCallError(code, { transient });

// ------------------------------------------------------------------ the adapter

export function sunoProvider(deps: SunoProviderDeps, settings: SunoSettings = {}): AISongProvider {
  const B = SUNO_MCP_BINDINGS;
  const callTimeoutMs = settings.callTimeoutMs ?? MCP_DEFAULT_TIMEOUT_MS;
  const stepWindowMs = settings.stepWindowMs ?? STEP_WINDOW_MS;
  const submitCallMs = Math.max(callTimeoutMs, B.submitTimeoutMs);
  let config: SunoConfig | null = null;
  const playlistCache: Record<"songs" | "uploads", string | null> = { songs: null, uploads: null };

  const loadConfig = async (): Promise<SunoConfig> => {
    if (config) return config;
    const read = deps.config ? await deps.config() : null;
    config = read ?? { ...B.defaults };
    return config;
  };

  /** A connected MCP session. A 401 at connect (an access token Suno no longer takes) is retried
   *  once with a fresh token. Opening a session starts nothing at Suno. */
  const open = async (signal: AbortSignal, connectMs: number): Promise<McpClient> => {
    const endpoint = sunoEndpoint(settings.mcpUrl);
    if (!deps.auth || !endpoint) throw new ProviderCallError("not_configured", { transient: false, notExecuted: true });
    for (let attempt = 0; ; attempt++) {
      const token = await deps.auth.token(signal);
      const mcp = new McpClient({ fetch: deps.fetch, url: endpoint.toString(), token, timeoutMs: callTimeoutMs });
      try {
        await mcp.connect(signal, connectMs);
        return mcp;
      } catch (error) {
        if (attempt === 0 && error instanceof ProviderCallError && error.code === "unauthorized") {
          await deps.auth.refused();
          continue;
        }
        throw error;
      }
    }
  };

  /** One session inside a fresh step window (poll, recover, publish, unpublish). */
  const step = async <T>(work: (mcp: McpClient, signal: AbortSignal) => Promise<T>): Promise<T> => {
    const deadline = windowSignal(stepWindowMs);
    try {
      const mcp = await open(deadline.signal, callTimeoutMs);
      try {
        return await work(mcp, deadline.signal);
      } finally {
        await mcp.close(deadline.signal, CLOSE_TIMEOUT_MS);
      }
    } finally {
      deadline.done();
    }
  };

  /** The playlist's id: the setting, else one found by name, else (if asked) a new one. */
  const playlist = async (kind: "songs" | "uploads", mcp: McpClient, signal: AbortSignal, create: boolean,
                          limitMs?: number): Promise<string | null> => {
    const settingsNow = await loadConfig();
    const configured = kind === "songs" ? settingsNow.songsPlaylistId : settingsNow.uploadsPlaylistId;
    if (configured) return configured;
    if (playlistCache[kind]) return playlistCache[kind];
    const { name, visibility } = B.playlists[kind];
    const listed = await mcp.callTool(B.tools.playlistList, { query: name, limit: 50 }, signal, limitMs);
    let id = listed.isError ? null : playlistIdIn(toolJson(listed), name);
    if (!id && create) {
      const made = await mcp.callTool(B.tools.playlistCreate, { name, visibility }, signal, limitMs);
      id = made.isError ? null : playlistIdIn(toolJson(made), null);
    }
    playlistCache[kind] = id;
    return id;
  };

  /** Adds clips to a playlist; any failure is ignored (6.7: playlists never fail a job). */
  const addToPlaylist = async (kind: "songs" | "uploads", clipIds: string[], mcp: McpClient, signal: AbortSignal,
                               limitMs?: number): Promise<boolean> => {
    try {
      const id = await playlist(kind, mcp, signal, true, limitMs);
      if (!id) return false;
      const added = await mcp.callTool(B.tools.playlistAdd, { id, clip_ids: clipIds }, signal, limitMs);
      return !added.isError;
    } catch {
      return false;
    }
  };

  const coverArguments = (uploadId: string, jobId: string, attempt: number, stylePrompt: string) => ({
    id: uploadId,
    idempotency_key: idempotencyKey(jobId, uploadId, attempt),
    style: stylePrompt.slice(0, 1000),
    title: B.coverTitle,
    // No lyrics: the cover is an instrumental (allow_vocals stays false for Suno, 6.7).
  });

  /** The answer to audio-covers-create, for submit and recover alike. Throws when unknown. */
  const coverOutcome = (result: McpToolResult): SubmitOutcome => {
    if (result.isError) {
      switch (sunoErrorKind(result)) {
        case "invalid": return { kind: "rejected" };
        case "no_credit": return { kind: "not_accepted", reason: "no_credit" };
        case "quota": return { kind: "not_accepted", reason: "quota" };
        case "forbidden": return { kind: "not_accepted", reason: "unavailable" };
        case "rate_limited": return { kind: "not_accepted", retryAfterSeconds: B.delays.rateLimited };
        case "conflict": return { kind: "not_accepted", retryAfterSeconds: B.delays.conflict };
        // 503: the source is still finishing (the tool's description); nothing was made.
        case "busy": return { kind: "not_accepted", retryAfterSeconds: B.delays.later };
        // The take is gone at Suno: start again from the upload (nothing was made). The new
        // upload has a new id, so the next cover call has a new idempotency key.
        case "not_found": return { kind: "continue", state: {}, delaySeconds: 1 };
        default: throw fail("cover_unknown_error"); // 5xx and anything else: maybe made; recover
      }
    }
    const body = toolJson(result);
    let ids: unknown[] = Array.isArray(body?.clip_ids) ? body.clip_ids as unknown[] : [];
    if (ids.length === 0 && typeof body?.id === "string") ids = [body.id];
    const clipIds = ids.filter((id): id is string => typeof id === "string" && CLIP_ID.test(id)).slice(0, MAX_CLIPS);
    if (clipIds.length === 0 || clipIds.length !== Math.min(ids.length, MAX_CLIPS)) throw fail("cover_unknown_answer");
    return { kind: "accepted", providerJobId: clipIds.join(",") };
  };

  /** Steps before the creation: they cost nothing, so every failure is "not accepted". */
  const notAccepted = (error: unknown): SubmitOutcome => {
    if (error instanceof ProviderCallError) {
      if (error.code === "suno_signin_needed" || error.code === "not_configured") {
        return { kind: "not_accepted", reason: "unavailable" };
      }
      if (error.retryAfterSeconds !== null) return { kind: "not_accepted", retryAfterSeconds: error.retryAfterSeconds };
    }
    return { kind: "not_accepted" };
  };

  async function upload(request: AISongRequest): Promise<SubmitOutcome> {
    const signal = request.signal;
    let mcp: McpClient | null = null;
    try {
      mcp = await open(signal, submitCallMs);
      const created = await mcp.callTool(B.tools.uploadCreate, { title: B.uploadTitle }, signal, submitCallMs);
      if (created.isError) {
        const kind = sunoErrorKind(created);
        return kind === "forbidden" ? { kind: "not_accepted", reason: "unavailable" } : { kind: "not_accepted" };
      }
      const body = toolJson(created);
      const uploadId = typeof body?.id === "string" && CLIP_ID.test(body.id) ? body.id : null;
      const uploadUrl = typeof body?.upload_url === "string" ? body.upload_url : null;
      if (!uploadId || !uploadUrl) return { kind: "not_accepted" };
      // A one-hour credential from Suno: https and a listed host only, no redirects, never kept.
      const hosts = (await loadConfig()).uploadHosts;
      const target = checkLink(uploadUrl, hosts, { exact: true });
      const bytes = await request.source.read();
      const put = await safeRequest(deps.fetch, target.toString(), [target.hostname], {
        method: "PUT",
        headers: { "Content-Type": request.source.contentType },
        body: bytes as Uint8Array<ArrayBuffer>,
        signal,
      });
      await put.body?.cancel().catch(() => {});
      if (put.status < 200 || put.status > 299) return { kind: "not_accepted" };
      const completed = await mcp.callTool(B.tools.uploadComplete, { id: uploadId }, signal, submitCallMs);
      // 409: the first complete is still starting it, which is what we want.
      if (completed.isError && sunoErrorKind(completed) !== "conflict") return { kind: "not_accepted" };
      return { kind: "continue", state: { phase: "uploaded", upload_id: uploadId }, delaySeconds: B.delays.uploaded };
    } catch (error) {
      return notAccepted(error);
    } finally {
      await mcp?.close(signal, CLOSE_TIMEOUT_MS);
    }
  }

  async function uploaded(request: AISongRequest, uploadId: string): Promise<SubmitOutcome> {
    const signal = request.signal;
    let mcp: McpClient | null = null;
    try {
      mcp = await open(signal, submitCallMs);
      const got = await mcp.callTool(B.tools.retrieve, { id: uploadId }, signal, submitCallMs);
      if (got.isError) {
        const kind = sunoErrorKind(got);
        if (kind === "not_found" || kind === "invalid") return { kind: "continue", state: {}, delaySeconds: 1 };
        return { kind: "not_accepted" };
      }
      const clip = clipOf(toolJson(got), uploadId);
      if (!clip) return { kind: "not_accepted" };
      if (clip.status === "error") return { kind: "rejected" }; // Suno could not use the take
      if (clip.status !== "complete") {
        return { kind: "continue", state: { phase: "uploaded", upload_id: uploadId }, delaySeconds: B.delays.processing };
      }
      await addToPlaylist("uploads", [uploadId], mcp, signal, PLAYLIST_CALL_MS);
      return { kind: "continue", state: { phase: "ready", upload_id: uploadId }, delaySeconds: B.delays.ready };
    } catch (error) {
      return notAccepted(error);
    } finally {
      await mcp?.close(signal, CLOSE_TIMEOUT_MS);
    }
  }

  async function create(request: AISongRequest, uploadId: string): Promise<SubmitOutcome> {
    const signal = request.signal;
    let mcp: McpClient;
    try {
      mcp = await open(signal, submitCallMs);
    } catch (error) {
      return notAccepted(error); // nothing was sent
    }
    try {
      const args = coverArguments(uploadId, request.jobId, request.attempt ?? 1, request.stylePrompt);
      let result: McpToolResult;
      try {
        result = await mcp.callTool(B.tools.cover, args, signal, submitCallMs);
      } catch (error) {
        if (error instanceof ProviderCallError && error.notExecuted) return notAccepted(error);
        if (error instanceof ProviderCallError && error.code === "rpc_error") {
          const kind = sunoErrorKind(error);
          if (kind === "invalid") return { kind: "rejected" };
          if (kind === "no_credit") return { kind: "not_accepted", reason: "no_credit" };
          if (kind === "quota") return { kind: "not_accepted", reason: "quota" };
          if (kind === "busy") return { kind: "not_accepted", retryAfterSeconds: B.delays.later };
        }
        throw error; // unknown: the cover may have been made; recover asks again with the same key
      }
      return coverOutcome(result);
    } finally {
      await mcp.close(signal, CLOSE_TIMEOUT_MS);
    }
  }

  const uploadIdOf = (state: ProviderState | null | undefined) =>
    typeof state?.upload_id === "string" && CLIP_ID.test(state.upload_id) ? state.upload_id : null;

  return {
    name: "suno",
    playback: "embed",
    resultHosts: [],
    submitTimeoutMs: B.submitTimeoutMs,
    async ready() {
      if (!IMPLEMENTED || !deps.auth || !sunoEndpoint(settings.mcpUrl)) return false;
      return await deps.auth.ready();
    },

    async submit(request, state): Promise<SubmitOutcome> {
      const uploadId = uploadIdOf(state);
      if (uploadId && state?.phase === "ready") return await create(request, uploadId);
      if (uploadId && state?.phase === "uploaded") return await uploaded(request, uploadId);
      return await upload(request);
    },

    async poll(providerJobId): Promise<PollOutcome> {
      const ids = providerJobId.split(",");
      if (ids.length === 0 || ids.length > MAX_CLIPS || !ids.every((id) => CLIP_ID.test(id))) {
        return { kind: "failed", reason: "error" };
      }
      return await step(async (mcp, signal): Promise<PollOutcome> => {
        const clips: SunoClip[] = [];
        for (const id of ids) {
          const got = await mcp.callTool(B.tools.retrieve, { id }, signal);
          if (got.isError) {
            if (sunoErrorKind(got) === "not_found") {
              clips.push({ id, status: "error", seconds: null, embed: { title: null, style: null, songUrl: null, coverImageUrl: null } });
              continue;
            }
            throw fail("retrieve_error");
          }
          const clip = clipOf(toolJson(got), id);
          if (!clip) throw fail("retrieve_unknown_answer");
          clips.push(clip);
        }
        if (clips.some((c) => c.status !== "complete" && c.status !== "error")) return { kind: "pending" };
        const done = clips.filter((c) => c.status === "complete");
        if (done.length === 0) return { kind: "failed", reason: "error" };
        return { kind: "succeeded", results: done.map((c) => ({ id: c.id, seconds: c.seconds, embed: c.embed })) };
      });
    },

    async publishResult(_providerJobId, result: ProviderResult): Promise<PublishOutcome> {
      if (!CLIP_ID.test(result.id)) throw fail("bad_clip_id", false);
      return await step(async (mcp, signal): Promise<PublishOutcome> => {
        const answer = await mcp.callTool(B.tools.settings, { id: result.id, visibility: "public", can_remix: false }, signal);
        if (answer.isError) {
          switch (sunoErrorKind(answer)) {
            case "conflict": return { kind: "pending", retryAfterSeconds: B.delays.conflict }; // not streaming yet
            case "rate_limited": return { kind: "pending", retryAfterSeconds: B.delays.rateLimited };
            case "quota": return { kind: "pending", retryAfterSeconds: B.delays.quota }; // 100 a UTC day
            case "busy":
            case "later": return { kind: "pending", retryAfterSeconds: B.delays.later };
            default: throw fail("publish_refused", false);
          }
        }
        const body = toolJson(answer);
        if (body?.publish_pending === true) return { kind: "pending", retryAfterSeconds: B.delays.publishPending };
        if (body?.visibility !== "public") throw fail("publish_unknown_answer");
        await addToPlaylist("songs", [result.id], mcp, signal);
        return { kind: "published" };
      });
    },

    async unpublish(clipId: string): Promise<void> {
      if (!CLIP_ID.test(clipId)) throw fail("bad_clip_id", false);
      await step(async (mcp, signal) => {
        const answer = await mcp.callTool(B.tools.settings, { id: clipId, visibility: "private" }, signal);
        // A clip that is gone is as unpublished as it gets.
        if (answer.isError && sunoErrorKind(answer) !== "not_found") throw fail(`unpublish_${sunoErrorKind(answer)}`);
        try {
          const id = await playlist("songs", mcp, signal, false);
          if (id) await mcp.callTool(B.tools.playlistRemove, { id, clip_ids: [clipId] }, signal);
        } catch {
          // best effort: the song is private, which is what matters
        }
      });
    },

    async fetchResult(_providerJobId: string, _resultId: string, _limits: DownloadLimits): Promise<Uint8Array> {
      // Suno songs are never downloaded (FINDINGS: no stream, download needs the owner's credits).
      throw fail("suno_results_are_embedded", false);
    },

    async recover(jobId: string, context?: RecoverContext): Promise<RecoverOutcome> {
      if (!context) return null;
      // Only the "ready" step makes the costly call; an unknown answer at any other step (upload,
      // retrieve, playlist) started nothing that costs.
      const uploadId = uploadIdOf(context.state);
      if (context.state?.phase !== "ready" || !uploadId) return { nothingStarted: true };
      return await step(async (mcp, signal): Promise<RecoverOutcome> => {
        // The same key and arguments: Suno answers the first call's result (24 h memory).
        const result = await mcp.callTool(B.tools.cover,
          coverArguments(uploadId, jobId, context.attempt, context.stylePrompt), signal);
        const outcome = coverOutcome(result);
        if (outcome.kind === "accepted") return { providerJobId: outcome.providerJobId };
        // Definitely refused: the first call made nothing either (it would be answered instead).
        return { nothingStarted: true };
      });
    },
  };
}
