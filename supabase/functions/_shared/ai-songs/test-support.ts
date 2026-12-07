// In-memory stand-ins for the database functions and the private bucket, used by the tests.
// The SQL itself is covered by supabase/tests/database/ai_songs.test.sql; these fakes follow its
// documented answers closely enough to test the TypeScript around it.
import { readFileSync } from "node:fs";
import type { ApiDb, ApiDeps, ReserveAnswer, ReserveArgs } from "./api.ts";
import type { PlusDeps } from "./plus.ts";
import type { RefreshAnswer, RefreshLease, SunoCredential, SunoCredentialStore } from "./suno-auth.ts";
import {
  type AISongErrorCode, type AISongProvider, type AISongStorage, AISongError, type JobJson, type LogEvent,
  type ObjectInfo, type SourceFormat, isoTime,
} from "./types.ts";

export const USER = "11111111-2222-4333-8444-555555555555";
export const OTHER = "99999999-8888-4777-8666-555555555555";
export const T0 = Date.parse("2026-12-10T18:04:00.000Z");

export class Clock {
  t: number;
  constructor(t = T0) {
    this.t = t;
  }
  now = () => this.t;
  advance(ms: number) {
    this.t += ms;
  }
}

// ------------------------------------------------------------------ storage

type Stored = { bytes: Uint8Array; contentType: string | null; contentEncoding: string | null };

export class MemoryStorage implements AISongStorage {
  objects = new Map<string, Stored>();
  calls: string[] = [];
  isConfigured = true;
  fail = { head: false, read: false, put: false, delete: false, presign: false };

  configured() {
    this.calls.push("configured");
    return this.isConfigured;
  }
  async presignPut(key: string, contentType: string, bytes: number) {
    this.calls.push(`presignPut ${key}`);
    if (this.fail.presign) throw new Error("storage down");
    return `https://example-account.r2.cloudflarestorage.com/example-bucket/${key}?X-Amz-Signature=put-${contentType}-${bytes}`;
  }
  async presignGet(key: string, seconds: number) {
    this.calls.push(`presignGet ${key}`);
    if (this.fail.presign) throw new Error("storage down");
    return `https://example-account.r2.cloudflarestorage.com/example-bucket/${key}?X-Amz-Expires=${seconds}&X-Amz-Signature=example`;
  }
  async head(key: string): Promise<ObjectInfo | null> {
    this.calls.push(`head ${key}`);
    if (this.fail.head) throw new Error("storage down");
    const o = this.objects.get(key);
    return o ? { bytes: o.bytes.byteLength, contentType: o.contentType, contentEncoding: o.contentEncoding } : null;
  }
  async read(key: string, maxBytes: number) {
    this.calls.push(`read ${key}`);
    if (this.fail.read) throw new Error("storage down");
    const o = this.objects.get(key);
    if (!o) throw new Error("missing");
    if (o.bytes.byteLength > maxBytes) throw new Error("too large");
    return o.bytes;
  }
  async put(key: string, bytes: Uint8Array, contentType: string) {
    this.calls.push(`put ${key}`);
    if (this.fail.put) throw new Error("storage down");
    if (this.objects.has(key)) return "exists" as const;
    this.objects.set(key, { bytes, contentType, contentEncoding: null });
    return "stored" as const;
  }
  async deleteKeys(keys: string[]) {
    this.calls.push(`deleteKeys ${keys.join(",")}`);
    if (this.fail.delete) throw new Error("storage down");
    for (const key of keys) this.objects.delete(key);
  }
  async deletePrefix(prefix: string) {
    this.calls.push(`deletePrefix ${prefix}`);
    if (this.fail.delete) throw new Error("storage down");
    for (const key of [...this.objects.keys()]) if (key.startsWith(prefix)) this.objects.delete(key);
  }
  upload(key: string, bytes: Uint8Array, contentType: string | null, contentEncoding: string | null = null) {
    this.objects.set(key, { bytes, contentType, contentEncoding });
  }
}

// ------------------------------------------------------------------ database

export type MemoryJob = {
  id: string;
  user: string;
  request: string;
  status: JobJson["status"];
  failure: JobJson["failure"];
  provider: "fake" | "suno";
  createdAt: number;
  finishedAt: number | null;
  preset: string | null;
  label: string;
  text: string | null;
  instrumental: boolean;
  sourceId: string | null;
  seconds: number;
  format: SourceFormat;
  bytes: number;
  uploaded: boolean;
  deleted: boolean;
  versions: JobJson["versions"];
};

export const PRESETS: Record<string, string> = { lofi: "Lo-fi", pop: "Pop" };

type Version = JobJson["versions"][number];

/** A stored audio version as `job_json` shows it (the additive keys of 15.10 empty). */
export const audioVersion = (n: number, bytes: number, seconds: number | null): Version => ({
  n, content_type: "audio/mpeg", ext: "mp3", bytes, seconds, reported: false, url: null, url_expires_at: null,
  playback: { kind: "audio", embed_url: null }, clip_id: null, title: null, style: null, song_url: null, cover_image_url: null,
});

/** An embed version (15.10): no file, Suno's metadata and player. */
export const embedVersion = (n: number, clipId: string, seconds: number | null): Version => ({
  n, content_type: null, ext: null, bytes: null, seconds, reported: false, url: null, url_expires_at: null,
  playback: { kind: "embed", embed_url: `https://suno.com/embed/${clipId}` }, clip_id: clipId,
  title: "HandStrudel AI song", style: "lo-fi, warm keys", song_url: `https://suno.com/song/${clipId}`,
  cover_image_url: `https://cdn2.suno.ai/image_${clipId}.jpeg`,
});

export function jobJson(j: MemoryJob): JobJson {
  return {
    id: j.id,
    status: j.status,
    failure: j.failure,
    provider: j.provider,
    created_at: isoTime(j.createdAt),
    finished_at: j.finishedAt === null ? null : isoTime(j.finishedAt),
    style: { preset: j.preset, label: j.label, text: j.text },
    instrumental: j.instrumental,
    source: { kind: "draft", id: j.sourceId, seconds: j.seconds },
    versions: j.status === "ready" ? j.versions.map((v) => ({ ...v, url: null, url_expires_at: null })) : [],
  };
}

let counter = 0;
export const newId = () => {
  counter++;
  const hex = counter.toString(16).padStart(12, "0");
  return `0b6f0c1e-6a55-4d0e-9a53-${hex}`;
};

export class MemoryDb implements ApiDb {
  jobs: MemoryJob[] = [];
  calls: string[] = [];
  /** `freeCreations` is 0 unless a test of the free creation (15.12) sets it, so HandStrudel+
   *  answers as before whenever `requiresPlus` is on. */
  settings = { provider: "suno", requiresPlus: false, plusCountsPromotional: false, libraryEnabled: true, freeCreations: 0 };
  /** A refusal for the real (not dry) reservation only, after the dry run passed: what another
   *  request changed in between (5.6). Used once, then cleared. */
  refuseReal: AISongErrorCode | null = null;
  /** The refusal `ai_song_reserve` answers after the replay check (dry run and real call alike). */
  refuse: AISongErrorCode | null = null;
  /** What `ai_song_mark_uploaded` decides for a valid upload. */
  markOutcome: "queued" | "unavailable" | "canceled" | "daily_cap" = "queued";
  nudge = false;
  clock: Clock;

  constructor(clock: Clock) {
    this.clock = clock;
  }

  private mine(user: string, id: string) {
    return this.jobs.find((j) => j.id === id && j.user === user);
  }

  /** `free_remaining` of 5.6 / 4.2 over the account's AI songs (the slack bound is SQL's alone). */
  freeRemaining(user: string): number {
    if (!this.settings.requiresPlus) return 0;
    const used = this.jobs.filter((j) => j.user === user && j.uploaded &&
      (j.status === "queued" || j.status === "generating" || j.status === "ready")).length;
    return Math.max(0, this.settings.freeCreations - used);
  }

  async reserve(a: ReserveArgs, dryRun: boolean, plus = false): Promise<ReserveAnswer> {
    this.calls.push(dryRun ? "reserve(dry)" : plus ? "reserve(plus)" : "reserve");
    const existing = this.jobs.find((j) => j.user === a.user && j.request === a.request);
    if (existing) {
      if (existing.deleted) throw new AISongError("NOT_FOUND");
      return { replayed: true, job: jobJson(existing), source: { format: existing.format, bytes: existing.bytes } };
    }
    if (this.refuse) throw new AISongError(this.refuse);
    if (a.preset !== null && !PRESETS[a.preset]) throw new AISongError("STYLE_INVALID");
    if (dryRun) {
      return { replayed: false, dry_run: true, provider: this.settings.provider, requires_plus: this.settings.requiresPlus,
               plus_counts_promotional: this.settings.plusCountsPromotional, free_remaining: this.freeRemaining(a.user) };
    }
    if (this.refuseReal) {
      const code = this.refuseReal;
      this.refuseReal = null;
      throw new AISongError(code);
    }
    if (this.settings.requiresPlus && !plus && this.freeRemaining(a.user) <= 0) throw new AISongError("PLUS_REQUIRED");
    for (const j of this.jobs) {
      if (j.user === a.user && j.status === "awaiting_upload") this.end(j, "failed", "canceled");
    }
    const job: MemoryJob = {
      id: newId(), user: a.user, request: a.request, status: "awaiting_upload", failure: null,
      provider: this.settings.provider as "fake" | "suno", createdAt: this.clock.now(), finishedAt: null,
      preset: a.preset, label: a.preset ? PRESETS[a.preset] : "Your own", text: a.text, instrumental: a.instrumental,
      sourceId: a.sourceId, seconds: a.seconds, format: a.format as SourceFormat, bytes: a.bytes,
      uploaded: false, deleted: false, versions: [],
    };
    this.jobs.push(job);
    return { replayed: false, dry_run: false, job: jobJson(job), source: { format: job.format, bytes: job.bytes } };
  }

  end(j: MemoryJob, status: "ready" | "failed", failure: JobJson["failure"]) {
    j.status = status;
    j.failure = failure;
    j.finishedAt = this.clock.now();
  }

  async markUploaded(user: string, id: string, valid: boolean, seconds: number | null) {
    this.calls.push(`markUploaded ${valid} ${seconds}`);
    const j = this.mine(user, id);
    if (!j || j.deleted) throw new AISongError("NOT_FOUND");
    if (j.status !== "awaiting_upload") return { job: jobJson(j), refusal: null };
    let refusal: string | null = null;
    if (!valid || seconds === null || seconds < 5.75 || seconds > 61) {
      this.end(j, "failed", "source_invalid");
    } else if (this.markOutcome === "unavailable") {
      this.end(j, "failed", "unavailable");
      refusal = "AI_SONG_UNAVAILABLE";
    } else if (this.markOutcome === "canceled") {
      this.end(j, "failed", "canceled");
      refusal = "CONSENT_REQUIRED";
    } else if (this.markOutcome === "daily_cap") {
      this.end(j, "failed", "daily_cap");
      refusal = "DAILY_CAP";
    } else {
      j.status = "queued";
      j.uploaded = true;
      j.seconds = seconds;
    }
    return { job: jobJson(j), refusal };
  }

  async get(user: string, id: string, forSubmit = false) {
    this.calls.push(forSubmit ? "get(submit)" : "get");
    const j = this.mine(user, id);
    if (!j || j.deleted) throw new AISongError("NOT_FOUND");
    if (j.status === "ready" && !this.settings.libraryEnabled && !forSubmit) throw new AISongError("NOT_FOUND");
    return {
      job: jobJson(j),
      nudge: this.nudge && (j.status === "queued" || j.status === "generating"),
      source: { format: j.format, bytes: j.bytes },
    };
  }

  async list(user: string, limit: number, beforeTs: string | null, beforeId: string | null) {
    this.calls.push(`list ${limit} ${beforeTs} ${beforeId}`);
    const rows = this.jobs
      .filter((j) => j.user === user && j.uploaded && !j.deleted)
      .sort((a, b) => b.createdAt - a.createdAt || (a.id < b.id ? 1 : -1))
      .filter((j) => !beforeTs || !beforeId ||
        j.createdAt < Date.parse(beforeTs) || (j.createdAt === Date.parse(beforeTs) && j.id < beforeId));
    const page = rows.slice(0, limit);
    const last = page[page.length - 1];
    return { jobs: page.map(jobJson), next: rows.length > limit && last ? `${isoTime(last.createdAt)}|${last.id}` : null };
  }

  async delete(user: string, id: string) {
    this.calls.push("delete");
    const j = this.mine(user, id);
    if (!j) throw new AISongError("NOT_FOUND");
    if (!j.deleted) {
      if (j.status === "queued" || j.status === "generating") throw new AISongError("STILL_IN_PROGRESS");
      if (j.status === "awaiting_upload") this.end(j, "failed", "canceled");
      j.deleted = true;
      j.text = null;
    }
    return { deleted: true as const };
  }

  async report(user: string, id: string, version: number, reason: string, _note: string | null) {
    this.calls.push(`report ${version} ${reason}`);
    const j = this.mine(user, id);
    const v = j?.versions.find((x) => x.n === version);
    if (!j || j.deleted || j.status !== "ready" || !v) throw new AISongError("NOT_FOUND");
    v.reported = reason !== "other";
    // job_json drops a reported version's player link, and the clip id it could be rebuilt from (15.10).
    if (v.reported && v.playback.kind === "embed") v.playback = { kind: "embed", embed_url: null };
    if (v.reported) {
      v.song_url = null;
      v.clip_id = null;
    }
  }

  async swept(ids: string[], what: string) {
    this.calls.push(`swept ${what} ${ids.join(",")}`);
  }

  /** A job in a given state, as if made by the real functions. */
  add(overrides: Partial<MemoryJob> = {}): MemoryJob {
    const job: MemoryJob = {
      id: newId(), user: USER, request: crypto.randomUUID(), status: "ready", failure: null, provider: "suno",
      createdAt: this.clock.now(), finishedAt: this.clock.now() + 161_000, preset: "lofi", label: "Lo-fi", text: null,
      instrumental: true, sourceId: "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", seconds: 42.5, format: "wav", bytes: 7497644,
      uploaded: true, deleted: false,
      versions: [audioVersion(1, 3145728, 131.2), audioVersion(2, 3009912, 127.9)],
      ...overrides,
    };
    if (job.status !== "ready" && job.status !== "failed") job.finishedAt = null;
    this.jobs.push(job);
    return job;
  }
}

// ------------------------------------------------------------------ providers

export type ProviderScript = Partial<AISongProvider> & { readyValue?: boolean | Promise<boolean>; calls?: string[] };

/** A provider whose every method is scripted by the test; calls are recorded. */
export function scriptedProvider(name: "fake" | "suno", script: ProviderScript = {}): AISongProvider & { calls: string[] } {
  const calls = script.calls ?? [];
  return {
    name,
    resultHosts: script.resultHosts ?? [],
    submitTimeoutMs: script.submitTimeoutMs,
    calls,
    ready: () => script.readyValue ?? true,
    submit: async (request, state) => {
      calls.push(`submit ${request.jobId} ${JSON.stringify(state)}`);
      if (!script.submit) throw new Error("no submit scripted");
      return script.submit(request, state);
    },
    poll: async (id) => {
      calls.push(`poll ${id}`);
      if (!script.poll) throw new Error("no poll scripted");
      return script.poll(id);
    },
    fetchResult: async (id, result, limits) => {
      calls.push(`fetchResult ${id} ${result}`);
      if (!script.fetchResult) throw new Error("no fetchResult scripted");
      return script.fetchResult(id, result, limits);
    },
    recover: async (jobId, context) => {
      calls.push(`recover ${jobId}${context ? ` ${JSON.stringify(context)}` : ""}`);
      return script.recover ? script.recover(jobId, context) : null;
    },
    ...(script.publishResult ? {
      publishResult: async (id: string, result: Parameters<NonNullable<AISongProvider["publishResult"]>>[1]) => {
        calls.push(`publishResult ${id} ${result.id}`);
        return script.publishResult!(id, result);
      },
    } : {}),
    ...(script.unpublish ? {
      unpublish: async (resultId: string) => {
        calls.push(`unpublish ${resultId}`);
        return script.unpublish!(resultId);
      },
    } : {}),
    ...(script.playback ? { playback: script.playback } : {}),
  };
}

// ------------------------------------------------------------------ the api's dependencies

export type TestApi = {
  deps: ApiDeps;
  db: MemoryDb;
  storage: MemoryStorage;
  clock: Clock;
  logs: LogEvent[];
  advanced: string[];
  plusCalls: string[];
  providers: Record<string, AISongProvider | null>;
  plus: PlusDeps & { rcBody: unknown; rcStatus: number; plusState: string };
};

export function testApi(): TestApi {
  const clock = new Clock();
  const db = new MemoryDb(clock);
  const storage = new MemoryStorage();
  const logs: LogEvent[] = [];
  const advanced: string[] = [];
  const plusCalls: string[] = [];
  const providers: Record<string, AISongProvider | null> = {
    suno: scriptedProvider("suno"),
    fake: scriptedProvider("fake"),
  };
  const plus = {
    rcBody: { subscriber: { entitlements: { plus_features: { expires_date: null, product_identifier: "plus_annual" } } } } as unknown,
    rcStatus: 200,
    plusState: "check",
    begin: async (user: string) => {
      plusCalls.push(`begin ${user}`);
      return plus.plusState;
    },
    confirm: async (user: string) => {
      plusCalls.push(`confirm ${user}`);
    },
    fetch: (async (input: RequestInfo | URL) => {
      plusCalls.push(`fetch ${String(input)}`);
      return new Response(JSON.stringify(plus.rcBody), { status: plus.rcStatus });
    }) as typeof fetch,
    secretKey: "sk_test" as string | undefined,
    baseURL: "https://revenuecat.test/v1",
  };
  const deps: ApiDeps = {
    db,
    storage,
    provider: (name) => providers[name] ?? null,
    plus,
    advanceLater: (id) => advanced.push(id),
    log: (event) => logs.push(event),
    now: clock.now,
  };
  return { deps, db, storage, clock, logs, advanced, plusCalls, providers, plus };
}

// ------------------------------------------------------------------ a fake MCP server (Streamable HTTP)

export type FakeMcpToolAnswer = {
  content?: unknown[];
  structuredContent?: Record<string, unknown>;
  isError?: boolean;
};

export type FakeMcpTool = {
  name: string;
  description?: string;
  inputSchema?: Record<string, unknown>;
  outputSchema?: Record<string, unknown>;
  /** The tool's answer. Throw `{ rpc: { code, message } }` for a JSON-RPC error. May wait on `signal`. */
  handler?(args: Record<string, unknown>, signal: AbortSignal | undefined): FakeMcpToolAnswer | Promise<FakeMcpToolAnswer>;
};

export type FakeMcpOptions = {
  /** The endpoint the server answers at. */
  url?: string;
  /** Required `Authorization: Bearer` token; null for none; a function: the one valid now. */
  token?: string | null | (() => string | null);
  /** Prefix of the session ids handed out at initialize; null for a server without sessions. */
  sessionId?: string | null;
  /** How requests are answered. */
  respond?: "json" | "sse";
  /** The protocol version the server answers with (default: the one the client offered). */
  protocolVersion?: string;
  /** tools/list page size (default: all on one page). */
  pageSize?: number;
  tools?: FakeMcpTool[];
};

export type FakeMcpRequest = {
  url: string;
  httpMethod: string;
  method: string | null;
  headers: Record<string, string>;
  params: Record<string, unknown> | null;
};

export const FAKE_MCP_KEY = "sk-test-mcp-key-0123456789";

/** An in-process MCP server: a `fetch` that answers JSON-RPC like a Streamable HTTP endpoint. */
export function fakeMcpServer(options: FakeMcpOptions = {}) {
  const url = options.url ?? "https://mcp.example.com/mcp";
  const token = options.token === undefined ? FAKE_MCP_KEY : options.token;
  const requests: FakeMcpRequest[] = [];
  const sessions = new Set<string>();
  let sessionCounter = 0;
  const state = {
    initializeCount: 0,
    /** Answers the next request of any kind. */
    failNext: null as null | (() => Response),
    /** Answers the next `tools/call` only (after its session checks). */
    failNextCall: null as null | (() => Response),
    /** Answers the next `initialize` only. */
    failNextInitialize: null as null | (() => Response),
  };
  const tools = options.tools ?? [];

  const json = (body: unknown, extra: Record<string, string> = {}) =>
    new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json", ...extra } });

  const sse = (body: unknown) => {
    // A comment, a notification and a server request first, then the answer, in awkward chunks.
    const text =
      `: keep-alive\r\n\r\n` +
      `event: message\ndata: {"jsonrpc":"2.0","method":"notifications/progress","params":{"progress":1}}\n\n` +
      `data: {"jsonrpc":"2.0","id":"srv-1","method":"ping"}\n\n` +
      `id: 7\ndata: ${JSON.stringify(body)}\r\n\r\n`;
    const bytes = new TextEncoder().encode(text);
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        for (let i = 0; i < bytes.length; i += 17) controller.enqueue(bytes.slice(i, i + 17));
        controller.close();
      },
    });
    return new Response(stream, { status: 200, headers: { "Content-Type": "text/event-stream" } });
  };

  const fetchImpl = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const target = String(input);
    const headers: Record<string, string> = {};
    new Headers(init?.headers).forEach((value, key) => {
      headers[key.toLowerCase()] = value;
    });
    const httpMethod = init?.method ?? "GET";
    const message: Record<string, unknown> | null = typeof init?.body === "string" ? JSON.parse(init.body) : null;
    const method = typeof message?.method === "string" ? message.method : null;
    requests.push({ url: target, httpMethod, method, headers, params: (message?.params as Record<string, unknown>) ?? null });

    if (target !== url) return new Response("not here", { status: 404 });
    if (state.failNext) {
      const make = state.failNext;
      state.failNext = null;
      return make();
    }
    const expected = typeof token === "function" ? token() : token;
    if (expected !== null && headers["authorization"] !== `Bearer ${expected}`) return new Response("", { status: 401 });
    if (httpMethod === "DELETE") {
      if (headers["mcp-session-id"]) sessions.delete(headers["mcp-session-id"]);
      return new Response(null, { status: 200 });
    }
    if (httpMethod !== "POST" || !message) return new Response("", { status: 405 });
    const accept = headers["accept"] ?? "";
    if (!accept.includes("application/json") || !accept.includes("text/event-stream")) return new Response("", { status: 406 });

    if (method === "initialize") {
      state.initializeCount++;
      if (state.failNextInitialize) {
        const make = state.failNextInitialize;
        state.failNextInitialize = null;
        return make();
      }
      const extra: Record<string, string> = {};
      if (options.sessionId !== null) {
        const sid = `${options.sessionId ?? "session"}-${++sessionCounter}`;
        sessions.add(sid);
        extra["Mcp-Session-Id"] = sid;
      }
      const params = message.params as { protocolVersion: string };
      return json({
        jsonrpc: "2.0", id: message.id,
        result: {
          protocolVersion: options.protocolVersion ?? params.protocolVersion,
          capabilities: { tools: { listChanged: false } },
          serverInfo: { name: "fake-mcp", version: "0.0.1" },
          instructions: "A fake server for tests.",
        },
      }, extra);
    }
    if (options.sessionId !== null) {
      const sid = headers["mcp-session-id"];
      if (!sid) return new Response("", { status: 400 });
      if (!sessions.has(sid)) return new Response("", { status: 404 });
    }
    if (!headers["mcp-protocol-version"]) return new Response("", { status: 400 });
    if (method === "notifications/initialized") return new Response(null, { status: 202 });

    const reply = (body: unknown) => (options.respond === "sse" ? sse(body) : json(body));
    const answer = (result: unknown) => reply({ jsonrpc: "2.0", id: message.id, result });
    const rpcError = (code: number, text: string) => reply({ jsonrpc: "2.0", id: message.id, error: { code, message: text } });

    if (method === "tools/list") {
      const params = (message.params ?? {}) as { cursor?: string };
      const start = params.cursor ? Number(params.cursor.replace("page-", "")) : 0;
      const size = options.pageSize ?? Math.max(tools.length, 1);
      const page = tools.slice(start, start + size).map(({ handler: _h, ...t }) => ({ inputSchema: { type: "object" }, ...t }));
      const next = start + size < tools.length ? `page-${start + size}` : undefined;
      return answer(next ? { tools: page, nextCursor: next } : { tools: page });
    }
    if (method === "tools/call") {
      if (state.failNextCall) {
        const make = state.failNextCall;
        state.failNextCall = null;
        return make();
      }
      const params = message.params as { name: string; arguments: Record<string, unknown> };
      const tool = tools.find((t) => t.name === params.name);
      if (!tool || !tool.handler) return rpcError(-32602, `Unknown tool: ${params.name}`);
      try {
        const result = await tool.handler(params.arguments ?? {}, init?.signal ?? undefined);
        return answer({ content: [], ...result });
      } catch (error) {
        const rpc = (error as { rpc?: { code: number; message: string } }).rpc;
        if (rpc) return rpcError(rpc.code, rpc.message);
        throw error;
      }
    }
    return rpcError(-32601, "Method not found");
  }) as typeof fetch;

  return {
    url,
    token,
    fetch: fetchImpl,
    requests,
    state,
    /** Forgets every session, as a server does when it ends them. */
    expireSessions: () => sessions.clear(),
    /** The JSON-RPC methods (or HTTP methods) received, in order. */
    methods: () => requests.map((r) => r.method ?? r.httpMethod),
  };
}

/** Never resolves; rejects when `signal` aborts: a tool that hangs. */
export const hangUntilAborted = (signal: AbortSignal | undefined) =>
  new Promise<never>((_, reject) => {
    signal?.addEventListener("abort", () => reject(signal.reason ?? new Error("aborted")), { once: true });
  });

// ------------------------------------------------------------------ the Suno sign-in row (in memory)

/** `ai_song_suno_credential` and its functions, as ai_songs_suno.test.sql checks them. */
export class MemorySunoStore implements SunoCredentialStore {
  row: null | {
    clientId: string; refreshToken: string | null; accessToken: string | null; expiresAt: number | null;
    status: "ok" | "broken"; lastError: string | null; lease: string | null; leaseUntil: number | null; scope: string | null;
  } = null;
  calls: string[] = [];
  clock: Clock;
  private leases = 0;

  constructor(clock: Clock) {
    this.clock = clock;
  }

  /** What the sign-in CLI stores. */
  store(clientId: string, refreshToken: string, accessToken: string | null, expiresIn: number) {
    this.row = { clientId, refreshToken, accessToken, expiresAt: accessToken ? this.clock.now() + expiresIn * 1000 : null,
                 status: "ok", lastError: null, lease: null, leaseUntil: null, scope: null };
  }

  async read(): Promise<SunoCredential | null> {
    this.calls.push("read");
    const r = this.row;
    if (!r) return null;
    return { status: r.status, accessToken: r.accessToken, accessExpiresAt: r.expiresAt, hasRefreshToken: r.refreshToken !== null };
  }
  async beginRefresh(): Promise<RefreshLease> {
    this.calls.push("beginRefresh");
    const r = this.row;
    const now = this.clock.now();
    if (!r) return { state: "missing" };
    if (r.status === "broken") return { state: "broken" };
    if (r.accessToken && r.expiresAt !== null && r.expiresAt > now + 60_000) return { state: "fresh" };
    if (r.lease && r.leaseUntil !== null && r.leaseUntil > now) return { state: "busy" };
    if (!r.refreshToken) {
      r.status = "broken";
      return { state: "broken" };
    }
    r.lease = `lease-${++this.leases}`;
    r.leaseUntil = now + 60_000;
    return { state: "refresh", lease: r.lease, clientId: r.clientId, refreshToken: r.refreshToken };
  }
  /** Tests: make the next `finishRefresh` calls throw (a transport error). */
  failFinish = 0;
  async finishRefresh(lease: string, a: RefreshAnswer, spent: string): Promise<boolean> {
    this.calls.push(`finishRefresh ${lease}`);
    if (this.failFinish > 0) {
      this.failFinish--;
      throw new Error("database call ai_song_suno_finish_refresh failed");
    }
    const r = this.row;
    if (!r || (r.lease !== lease && r.refreshToken !== spent)) return false;
    const held = r.lease === lease;
    Object.assign(r, {
      accessToken: a.accessToken, expiresAt: this.clock.now() + a.expiresIn * 1000, refreshToken: a.refreshToken ?? r.refreshToken,
      scope: a.scope ?? r.scope, status: "ok", lastError: null,
      lease: held ? null : r.lease, leaseUntil: held ? null : r.leaseUntil,
    });
    return true;
  }
  async refreshFailed(lease: string, error: string, broken: boolean, spent: string): Promise<void> {
    this.calls.push(`refreshFailed ${error} ${broken}`);
    const r = this.row;
    if (!r || r.lease !== lease) return;
    const breaks = broken && r.refreshToken === spent;
    Object.assign(r, { status: breaks ? "broken" : r.status, lastError: error, lease: null, leaseUntil: null });
  }
  async invalidate(): Promise<void> {
    this.calls.push("invalidate");
    if (this.row?.expiresAt && this.row.expiresAt > this.clock.now()) this.row.expiresAt = this.clock.now();
  }
}

// ------------------------------------------------------------------ a fake Suno (MCP server, upload host)

// Follows what Suno's server answered in the live test of 2026-12-06 (docs/ai-songs.md 6.8): no
// session id, JSON answers, every result a JSON text block (no structuredContent), the argument
// schemas of suno-mcp-tools.fixture.json (checked on every call), idempotent covers-create.
export const SUNO_TEST_TOKEN = "suno-test-access-token-0001";
export const SUNO_MCP = "https://api.suno.com/mcp";
export const SUNO_UPLOAD_HOST = "suno-external-api-raw-prod.s3.us-east-2.amazonaws.com";
export const SUNO_SONGS_PLAYLIST = "be429198-eaf6-41ae-8859-6bf1e9a29986";
export const SUNO_UPLOADS_PLAYLIST = "43040c9b-cbb1-4e83-acc1-f44bc812f518";

type JsonSchema = {
  type?: string; properties?: Record<string, JsonSchema>; required?: string[]; additionalProperties?: boolean;
  items?: JsonSchema; enum?: unknown[]; maxLength?: number; minLength?: number; minItems?: number; maxItems?: number;
  minimum?: number; maximum?: number; pattern?: string;
};

export const SUNO_TOOL_SCHEMAS: Record<string, JsonSchema> = Object.fromEntries(
  (JSON.parse(readFileSync(new URL("./suno-mcp-tools.fixture.json", import.meta.url)).toString("utf8")) as
    { tools: { name: string; inputSchema: JsonSchema }[] }).tools.map((t) => [t.name, t.inputSchema]),
);

/** The ways `value` breaks `schema` (the JSON Schema subset Suno's tools use). */
export function schemaErrors(schema: JsonSchema, value: unknown, at = "$"): string[] {
  const out: string[] = [];
  const type = schema.type;
  const isObj = typeof value === "object" && value !== null && !Array.isArray(value);
  if (type === "object" && !isObj) return [`${at}: not an object`];
  if (type === "array" && !Array.isArray(value)) return [`${at}: not an array`];
  if (type === "string" && typeof value !== "string") return [`${at}: not a string`];
  if (type === "boolean" && typeof value !== "boolean") return [`${at}: not a boolean`];
  if (type === "integer" && !Number.isInteger(value)) return [`${at}: not an integer`];
  if (type === "number" && typeof value !== "number") return [`${at}: not a number`];
  if (schema.enum && !schema.enum.includes(value)) out.push(`${at}: not one of ${schema.enum.join(", ")}`);
  if (typeof value === "string") {
    if (schema.maxLength !== undefined && value.length > schema.maxLength) out.push(`${at}: too long`);
    if (schema.minLength !== undefined && value.length < schema.minLength) out.push(`${at}: too short`);
    if (schema.pattern !== undefined && !new RegExp(schema.pattern).test(value)) out.push(`${at}: pattern`);
  }
  if (typeof value === "number") {
    if (schema.minimum !== undefined && value < schema.minimum) out.push(`${at}: below minimum`);
    if (schema.maximum !== undefined && value > schema.maximum) out.push(`${at}: above maximum`);
  }
  if (Array.isArray(value)) {
    if (schema.minItems !== undefined && value.length < schema.minItems) out.push(`${at}: too few items`);
    if (schema.maxItems !== undefined && value.length > schema.maxItems) out.push(`${at}: too many items`);
    if (schema.items) value.forEach((item, i) => out.push(...schemaErrors(schema.items as JsonSchema, item, `${at}[${i}]`)));
  }
  if (isObj) {
    const obj = value as Record<string, unknown>;
    for (const key of schema.required ?? []) if (!(key in obj)) out.push(`${at}.${key}: required`);
    for (const [key, child] of Object.entries(obj)) {
      const sub = schema.properties?.[key];
      if (!sub) {
        if (schema.additionalProperties === false) out.push(`${at}.${key}: not allowed`);
        continue;
      }
      out.push(...schemaErrors(sub, child, `${at}.${key}`));
    }
  }
  return out;
}

/** A Suno answer: JSON in a text block, as the real server sends. */
export const sunoText = (value: unknown): FakeMcpToolAnswer => ({ content: [{ type: "text", text: JSON.stringify(value) }] });
/** A Suno tool error. `plain`: the error as prose (also seen), not JSON. */
export const sunoError = (status: number, code: string, plain = false): FakeMcpToolAnswer => ({
  isError: true,
  content: [{
    type: "text",
    text: plain ? `Suno answered ${status} ${code}: try again later.` : JSON.stringify({ error: { status, code, message: `${code} (test)` } }),
  }],
});

type SunoClipRow = { id: string; upload: string; style: string; title: string; seconds: number; retrievals: number;
                     visibility: "private" | "public"; canRemix: boolean | null };

export function fakeSunoServer(options: { token?: () => string | null } = {}) {
  let n = 0;
  const id = (prefix: string) => `${prefix}00${(++n).toString(16).padStart(4, "0")}-0000-4000-8000-000000000000`;
  const uploads = new Map<string, { title: string; bytes: Uint8Array | null; contentType: string | null; completed: boolean;
                                    retrievals: number }>();
  const clips = new Map<string, SunoClipRow>();
  const covers = new Map<string, { args: string; clipIds: string[] }>();
  const playlists = new Map<string, { name: string; visibility: string; clips: string[] }>([
    [SUNO_SONGS_PLAYLIST, { name: "HandStrudel", visibility: "public", clips: [] }],
    [SUNO_UPLOADS_PLAYLIST, { name: "HandStrudel Uploads", visibility: "private", clips: [] }],
  ]);
  const calls: { tool: string; args: Record<string, unknown> }[] = [];
  const invalid: string[] = [];
  const puts: { url: string; headers: Record<string, string>; bytes: number }[] = [];
  const behaviour = {
    /** audio-retrieve answers "processing" this many times for an upload, "streaming" for a clip. */
    uploadPolls: 1,
    clipPolls: 1,
    /** Forced answers for the next covers-create calls; "lost": made, but the answer never arrives. */
    cover: [] as ("lost" | FakeMcpToolAnswer)[],
    /** Forced answers for the next audio-settings calls. */
    settings: [] as FakeMcpToolAnswer[],
    /** Answer publish_pending: true this many times. */
    publishPending: 0,
    completeConflict: false,
    playlistsFail: false,
    putStatus: 200,
    secondClipError: false,
  };
  let credits = 0;

  const handlers: Record<string, (a: Record<string, unknown>) => FakeMcpToolAnswer> = {
    "audio-upload-create": (a) => {
      const upload = id("aa");
      uploads.set(upload, { title: String(a.title ?? ""), bytes: null, contentType: null, completed: false, retrievals: 0 });
      return sunoText({
        id: upload,
        upload_url: `https://${SUNO_UPLOAD_HOST}/raw/${upload}?X-Amz-Signature=test-signature`,
        upload_page_url: `https://suno.com/upload/${upload}?token=test-page-token`,
        expires_at: "2026-12-10T19:04:00Z",
      });
    },
    "audio-upload-complete": (a) => {
      const u = uploads.get(String(a.id));
      if (!u || !u.bytes) return sunoError(404, "not_found");
      u.completed = true;
      if (behaviour.completeConflict) return sunoError(409, "conflict");
      return sunoText({ id: a.id, status: "submitted" });
    },
    "audio-retrieve": (a) => {
      const key = String(a.id);
      const u = uploads.get(key);
      if (u) {
        if (!u.completed) return sunoError(404, "not_found");
        u.retrievals++;
        const done = u.retrievals > behaviour.uploadPolls;
        return sunoText({
          id: key, status: done ? "complete" : "processing", title: u.title, error: null,
          metadata: { duration: 12.1, lyrics: "[Instrumental]", style: "lo-fi, keys", type: "upload" },
          song_url: `https://suno.com/song/${key}`, cover_image_url: `https://cdn2.suno.ai/image_${key}.jpeg`,
        });
      }
      const c = clips.get(key);
      if (!c) return sunoError(404, "not_found");
      c.retrievals++;
      const done = c.retrievals > behaviour.clipPolls;
      const failed = behaviour.secondClipError && [...clips.keys()].indexOf(key) % 2 === 1;
      return sunoText({
        id: key, status: !done ? "streaming" : failed ? "error" : "complete", title: c.title, error: null,
        created_at: "2026-12-10T18:05:00Z",
        metadata: { cover_audio_id: c.upload, duration: c.seconds, lyrics: null, model: "v6", style: c.style, type: "generate" },
        song_url: `https://suno.com/song/${key}`,
        cover_image_url: `https://cdn2.suno.ai/image_${key}.jpeg`,
        cover_image_large_url: `https://cdn2.suno.ai/image_large_${key}.jpeg`,
      });
    },
    "audio-covers-create": (a) => {
      const forced = behaviour.cover.shift();
      const key = String(a.idempotency_key);
      const args = JSON.stringify({ ...a, idempotency_key: undefined });
      const known = covers.get(key);
      if (forced !== "lost" && forced) return forced;
      if (known) {
        // Suno's idempotency: the same key answers the first call's result, never a second cover.
        if (known.args !== args) return sunoError(409, "conflict");
        return sunoText({ id: known.clipIds[0], clip_ids: known.clipIds, status: "submitted", created_at: "2026-12-10T18:05:00Z" });
      }
      const u = uploads.get(String(a.id));
      if (!u || !u.completed) return sunoError(404, "not_found");
      const made = [id("cc"), id("cc")];
      made.forEach((clip, i) => clips.set(clip, {
        id: clip, upload: String(a.id), style: String(a.style ?? ""), title: String(a.title ?? ""), seconds: i ? 137.12 : 55.16,
        retrievals: 0, visibility: "private", canRemix: null,
      }));
      covers.set(key, { args, clipIds: made });
      credits += 10;
      if (forced === "lost") throw new Error("connection reset after the cover was made");
      return sunoText({ id: made[0], clip_ids: made, status: "submitted", created_at: "2026-12-10T18:05:00Z" });
    },
    "audio-settings": (a) => {
      const forced = behaviour.settings.shift();
      if (forced) return forced;
      const c = clips.get(String(a.id));
      if (!c) return sunoError(404, "not_found");
      if (c.retrievals <= behaviour.clipPolls) return sunoError(409, "conflict"); // not streaming yet
      if (a.visibility === "public" && behaviour.publishPending > 0) {
        behaviour.publishPending--;
        return sunoText({ visibility: "private", publish_pending: true });
      }
      if (a.visibility === "public" || a.visibility === "private") c.visibility = a.visibility;
      if (typeof a.can_remix === "boolean") c.canRemix = a.can_remix;
      return sunoText({ visibility: c.visibility, publish_pending: false });
    },
    "playlists-add-clips": (a) => {
      if (behaviour.playlistsFail) return sunoError(503, "unavailable", true);
      const p = playlists.get(String(a.id));
      if (!p) return sunoError(404, "not_found");
      const ids = a.clip_ids as string[];
      for (const c of ids) if (!p.clips.includes(c)) p.clips.push(c);
      return sunoText({ added: ids.length, failed: [] });
    },
    "playlists-remove-clips": (a) => {
      if (behaviour.playlistsFail) return sunoError(503, "unavailable", true);
      const p = playlists.get(String(a.id));
      if (!p) return sunoError(404, "not_found");
      const ids = a.clip_ids as string[];
      p.clips = p.clips.filter((c) => !ids.includes(c));
      return sunoText({ removed: ids.length, failed: [] });
    },
    "playlists-list": (a) => {
      if (behaviour.playlistsFail) return sunoError(503, "unavailable", true);
      const q = String(a.query ?? "").toLowerCase();
      const items = [...playlists].filter(([, p]) => p.name.toLowerCase().includes(q))
        .map(([pid, p]) => ({ id: pid, name: p.name, visibility: p.visibility, clip_count: p.clips.length }));
      return sunoText({ playlists: items, next_cursor: null });
    },
    "playlists-create": (a) => {
      if (behaviour.playlistsFail) return sunoError(503, "unavailable", true);
      const pid = id("dd");
      playlists.set(pid, { name: String(a.name), visibility: String(a.visibility ?? "private"), clips: [] });
      return sunoText({ id: pid, name: a.name, visibility: a.visibility ?? "private", clip_count: 0,
                        playlist_url: `https://suno.com/playlist/${pid}` });
    },
  };

  const mcp = fakeMcpServer({
    url: SUNO_MCP,
    sessionId: null,
    token: options.token ?? (() => SUNO_TEST_TOKEN),
    tools: Object.keys(handlers).map((name) => ({
      name,
      inputSchema: SUNO_TOOL_SCHEMAS[name] as Record<string, unknown>,
      handler: (args: Record<string, unknown>) => {
        calls.push({ tool: name, args });
        invalid.push(...schemaErrors(SUNO_TOOL_SCHEMAS[name], args, name));
        return handlers[name](args);
      },
    })),
  });

  const fetchImpl = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = new URL(String(input));
    if (url.hostname === SUNO_UPLOAD_HOST) {
      const headers: Record<string, string> = {};
      new Headers(init?.headers).forEach((value, key) => {
        headers[key.toLowerCase()] = value;
      });
      const body = init?.body instanceof Uint8Array ? init.body : new Uint8Array(0);
      puts.push({ url: String(input), headers, bytes: body.byteLength });
      const upload = uploads.get(url.pathname.split("/").pop() ?? "");
      if (init?.method !== "PUT" || !upload || url.searchParams.get("X-Amz-Signature") !== "test-signature") {
        return new Response("<Error/>", { status: 403 });
      }
      if (behaviour.putStatus !== 200) return new Response("<Error/>", { status: behaviour.putStatus });
      upload.bytes = body;
      upload.contentType = headers["content-type"] ?? null;
      return new Response("", { status: 200 });
    }
    return mcp.fetch(input, init);
  }) as typeof fetch;

  return {
    fetch: fetchImpl, mcp, uploads, clips, covers, playlists, calls, invalid, puts, behaviour,
    credits: () => credits,
    tools: () => calls.map((c) => c.tool),
  };
}

