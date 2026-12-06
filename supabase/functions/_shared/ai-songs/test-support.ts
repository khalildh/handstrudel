// In-memory stand-ins for the database functions and the private bucket, used by the tests.
// The SQL itself is covered by supabase/tests/database/ai_songs.test.sql; these fakes follow its
// documented answers closely enough to test the TypeScript around it.
import type { ApiDb, ApiDeps, ReserveAnswer, ReserveArgs } from "./api.ts";
import type { PlusDeps } from "./plus.ts";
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
