// In-memory stand-ins for the database functions and the private bucket, used by the tests.
// The SQL itself is covered by supabase/tests/database/ai_songs.test.sql; these fakes follow its
// documented answers closely enough to test the TypeScript around it.
import type { ApiDb, ApiDeps, ReserveAnswer, ReserveArgs } from "./api.ts";
import type { McpToolResult } from "./mcp-client.ts";
import type { PlusDeps } from "./plus.ts";
import type { SunoMcpBindings } from "./provider-suno.ts";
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
  settings = { provider: "suno", requiresPlus: false, plusCountsPromotional: false, libraryEnabled: true };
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

  async reserve(a: ReserveArgs, dryRun: boolean): Promise<ReserveAnswer> {
    this.calls.push(dryRun ? "reserve(dry)" : "reserve");
    const existing = this.jobs.find((j) => j.user === a.user && j.request === a.request);
    if (existing) {
      if (existing.deleted) throw new AISongError("NOT_FOUND");
      return { replayed: true, job: jobJson(existing), source: { format: existing.format, bytes: existing.bytes } };
    }
    if (this.refuse) throw new AISongError(this.refuse);
    if (a.preset !== null && !PRESETS[a.preset]) throw new AISongError("STYLE_INVALID");
    if (dryRun) {
      return { replayed: false, dry_run: true, provider: this.settings.provider, requires_plus: this.settings.requiresPlus,
               plus_counts_promotional: this.settings.plusCountsPromotional };
    }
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
      versions: [
        { n: 1, content_type: "audio/mpeg", ext: "mp3", bytes: 3145728, seconds: 131.2, reported: false, url: null, url_expires_at: null },
        { n: 2, content_type: "audio/mpeg", ext: "mp3", bytes: 3009912, seconds: 127.9, reported: false, url: null, url_expires_at: null },
      ],
      ...overrides,
    };
    if (job.status !== "ready" && job.status !== "failed") job.finishedAt = null;
    this.jobs.push(job);
    return job;
  }
}

// ------------------------------------------------------------------ providers

export type ProviderScript = Partial<AISongProvider> & { readyValue?: boolean; calls?: string[] };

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
    recover: async (jobId) => {
      calls.push(`recover ${jobId}`);
      return script.recover ? script.recover(jobId) : null;
    },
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
  /** Required `Authorization: Bearer` token; null for none. */
  token?: string | null;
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
    if (token !== null && headers["authorization"] !== `Bearer ${token}`) return new Response("", { status: 401 });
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

// ------------------------------------------------------------------ a stand-in generation server for the Suno adapter

// Invented for tests only. These tool names, arguments and result shapes are NOT Suno's: they
// exist to drive provider-suno.ts's binding table end to end. Suno's real bindings come from its
// own server's tools/list and documentation (docs/ai-songs.md 6.8).
export const TEST_MCP_HOST = "mcp.example.com";
export const TEST_RESULT_HOST = "cdn.example.com";
export const TEST_MP3 = new Uint8Array([0x49, 0x44, 0x33, 4, 0, 0, 0, 0, 0, 0, 1, 2, 3]);

const structured = (r: McpToolResult) => r.structuredContent ?? {};

/** A filled binding table for the stand-in server below. */
export function testSunoBindings(overrides: Partial<SunoMcpBindings> = {}): SunoMcpBindings {
  return {
    serverHosts: [TEST_MCP_HOST],
    resultHosts: [TEST_RESULT_HOST],
    submitTimeoutMs: 30_000,
    prepare: null,
    generate: {
      tool: "test_generate",
      arguments: async (input) => ({
        reference: input.jobId,
        style: input.stylePrompt,
        instrumental: input.instrumental,
        audio_url: input.prepared ? null : await input.source.url(900),
        upload_id: input.prepared?.upload_id ?? null,
      }),
      outcome: (result) => {
        const s = structured(result);
        if (result.isError) {
          if (s.reason === "content") return { kind: "rejected" };
          if (s.reason === "busy") return { kind: "not_accepted", retryAfterSeconds: 45 };
          if (s.reason === "credits") return { kind: "not_accepted", reason: "no_credit" };
          throw new Error("test_generate: unknown error answer");
        }
        if (typeof s.job === "string") return { kind: "accepted", providerJobId: s.job };
        throw new Error("test_generate: unknown answer");
      },
    },
    status: {
      tool: "test_status",
      arguments: (providerJobId) => ({ job: providerJobId }),
      outcome: (result) => {
        const s = structured(result);
        if (s.state === "running") return { kind: "pending" };
        if (s.state === "failed") return { kind: "failed", reason: s.why === "content" ? "rejected" : "error" };
        if (s.state === "done" && Array.isArray(s.clips)) {
          return { kind: "succeeded", results: (s.clips as { id: string; seconds?: number }[]).map((c) => ({ id: c.id, seconds: c.seconds ?? null })) };
        }
        throw new Error("test_status: unknown answer");
      },
      resultLink: (result, resultId) => {
        const clips = structured(result).clips as { id: string; audio?: string }[] | undefined;
        return clips?.find((c) => c.id === resultId)?.audio ?? null;
      },
    },
    lookup: {
      tool: "test_lookup",
      arguments: (jobId) => ({ reference: jobId }),
      outcome: (result) => (typeof structured(result).job === "string" ? { providerJobId: structured(result).job as string } : null),
    },
    ...overrides,
  };
}

/** The stand-in generation server (an MCP server) plus a result host serving its clips. */
export function testGenerationServer(options: { pollsUntilDone?: number; respond?: "json" | "sse"; links?: Record<string, string> } = {}) {
  const jobs = new Map<string, { reference: string; args: Record<string, unknown>; polls: number }>();
  const uploads: string[] = [];
  const behaviour = {
    generate: "accept" as "accept" | "content" | "busy" | "credits" | "hang",
    /** How long test_generate and test_status take to answer (they still end on abort). */
    delayMs: 0,
  };
  const delay = async (signal: AbortSignal | undefined) => {
    if (behaviour.delayMs <= 0) return;
    let timer: ReturnType<typeof setTimeout> | undefined;
    try {
      await Promise.race([new Promise((resolve) => (timer = setTimeout(resolve, behaviour.delayMs))), hangUntilAborted(signal)]);
    } finally {
      clearTimeout(timer);
    }
  };
  const server = fakeMcpServer({
    url: `https://${TEST_MCP_HOST}/mcp`,
    respond: options.respond,
    tools: [
      {
        name: "test_upload",
        handler: () => {
          uploads.push(`up-${uploads.length + 1}`);
          return { structuredContent: { upload_id: uploads[uploads.length - 1] } };
        },
      },
      {
        name: "test_generate",
        handler: async (args, signal) => {
          if (behaviour.generate === "hang") return hangUntilAborted(signal);
          await delay(signal);
          if (behaviour.generate !== "accept") return { isError: true, structuredContent: { reason: behaviour.generate } };
          const job = `gen-${jobs.size + 1}`;
          jobs.set(job, { reference: String(args.reference), args, polls: 0 });
          return { content: [{ type: "text", text: `started ${job}` }], structuredContent: { job } };
        },
      },
      {
        name: "test_status",
        handler: async (args, signal) => {
          await delay(signal);
          const job = jobs.get(String(args.job));
          if (!job) return { isError: true, content: [{ type: "text", text: "no such job" }] };
          job.polls++;
          if (job.polls <= (options.pollsUntilDone ?? 1)) return { structuredContent: { state: "running" } };
          const link = (id: string) => options.links?.[id] ?? `https://${TEST_RESULT_HOST}/clips/${String(args.job)}-${id}.mp3`;
          return { structuredContent: { state: "done", clips: [{ id: "a", seconds: 120, audio: link("a") }, { id: "b", seconds: 118, audio: link("b") }] } };
        },
      },
      {
        name: "test_lookup",
        handler: (args) => {
          for (const [id, job] of jobs) if (job.reference === String(args.reference)) return { structuredContent: { job: id } };
          return { structuredContent: {} };
        },
      },
    ],
  });
  const downloads: { url: string; headers: Record<string, string> }[] = [];
  const cdnFetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const headers: Record<string, string> = {};
    new Headers(init?.headers).forEach((value, key) => {
      headers[key] = value;
    });
    downloads.push({ url: String(input), headers });
    if (new URL(String(input)).hostname !== TEST_RESULT_HOST) return new Response("", { status: 404 });
    return new Response(TEST_MP3, { status: 200, headers: { "Content-Type": "audio/mpeg" } });
  }) as typeof fetch;
  return { server, jobs, uploads, behaviour, downloads, cdnFetch };
}
