// The `ai-songs` function (docs/ai-songs.md 4.4 to 4.11): the envelope and the six actions, as
// functions of injected dependencies. `store.ts` provides the real ones; tests use fakes.
import { isReady } from "./advance.ts";
import { requirePlus, type PlusDeps } from "./plus.ts";
import { inspectSource } from "./source-audio.ts";
import { validateStyle } from "./style.ts";
import {
  type AISongProvider, type AISongStorage, AISongError, type JobJson, type Logger, type SourceFormat,
  ERROR_CODES, isErrorCode, isoTime, jobPrefix, SOURCE_CONTENT_TYPE, sourceKey, UUID, versionKey,
} from "./types.ts";

export const MAX_BODY_BYTES = 4_096;
export const UPLOAD_LINK_SECONDS = 600;
export const PLAY_LINK_SECONDS = 900;
const CURSOR = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z\|[0-9a-f-]{36}$/;
const INT32_MAX = 2_147_483_647;

/** The arguments of `ai_song_reserve`. */
export type ReserveArgs = {
  user: string; request: string; platform: string; build: number; contract: number; region: string | null;
  preset: string | null; text: string | null; instrumental: boolean;
  sourceKind: string; sourceId: string | null; format: string; bytes: number; seconds: number;
};

export type ReserveAnswer =
  | { replayed: true; job: JobJson; source: { format: SourceFormat; bytes: number } }
  | { replayed: false; dry_run: true; provider: string; requires_plus: boolean; plus_counts_promotional: boolean;
      /** Free creations left (15.12); 0 while HandStrudel+ is not required. Missing (an older database) reads as 0. */
      free_remaining?: number }
  | { replayed: false; dry_run: false; job: JobJson; source: { format: SourceFormat; bytes: number } };

/** The service functions of 5.5 the actions use. Refusals are thrown as AISongError. */
export type ApiDb = {
  /** `plus`: HandStrudel+ was confirmed by RevenueCat for this request (8.3); only then may a
   *  reservation go past the free creations while `requires_plus` is on. */
  reserve(args: ReserveArgs, dryRun: boolean, plus?: boolean): Promise<ReserveAnswer>;
  markUploaded(user: string, job: string, valid: boolean, seconds: number | null): Promise<{ job: JobJson; refusal: string | null }>;
  /** `forSubmit` skips the `library_enabled` rule, so a repeated `submit` answers the job as it is (4.6). */
  get(user: string, job: string, forSubmit?: boolean): Promise<{ job: JobJson; nudge: boolean; source: { format: SourceFormat; bytes: number } }>;
  list(user: string, limit: number, beforeTs: string | null, beforeId: string | null): Promise<{ jobs: JobJson[]; next: string | null }>;
  delete(user: string, job: string): Promise<{ deleted: true }>;
  report(user: string, job: string, version: number, reason: string, note: string | null): Promise<void>;
  swept(jobIds: string[], what: "source" | "all"): Promise<void>;
};

export type ApiDeps = {
  db: ApiDb;
  storage: AISongStorage;
  provider(name: string): AISongProvider | null;
  plus: PlusDeps;
  /** Runs one step for the job after the answer has been sent (EdgeRuntime.waitUntil). */
  advanceLater(jobId: string): void;
  /** Makes a deleted or reported job's embed songs private at the provider after the answer has
   *  been sent (15.10). Best effort: the worker retries what is left in `ai_song_unpublish`. */
  unpublishLater?(jobId: string): void;
  log: Logger;
  now(): number;
};

export type User = { id: string };

// ------------------------------------------------------------------ body checks

type Body = Record<string, unknown>;

const bad = () => new AISongError("BAD_REQUEST");
const isObject = (v: unknown): v is Body => typeof v === "object" && v !== null && !Array.isArray(v);
const uuidOf = (v: unknown) => {
  if (typeof v !== "string" || !UUID.test(v)) throw bad();
  return v.toLowerCase();
};
const optionalUuid = (v: unknown) => (v === null || v === undefined ? null : uuidOf(v));
/** Postgres text cannot hold U+0000; such a string must be refused here, not by the database (500). */
const NUL = /\u0000/;
/** `source.kind` and `source.format` are short names: no control characters at all. */
const CONTROL = /[\u0000-\u001f\u007f]/;

/** The envelope: an object with an integer `v` and a known `action`. `v` other than 1 → UPDATE_REQUIRED. */
export function envelope(body: unknown): { action: string; body: Body } {
  if (!isObject(body) || typeof body.action !== "string" || !Number.isInteger(body.v)) throw bad();
  if (body.v !== 1) throw new AISongError("UPDATE_REQUIRED");
  if (!["create", "submit", "get", "list", "delete", "report"].includes(body.action)) throw bad();
  return { action: body.action, body };
}

export function parseCreate(body: Body, user: User) {
  const source = body.source;
  if (!isObject(source) || !isObject(body.style)) throw bad();
  const request = uuidOf(body.request_id);
  if (body.platform !== "ios" && body.platform !== "android") throw bad();
  if (!Number.isInteger(body.build) || (body.build as number) < 0) throw bad();
  if (body.region !== null && body.region !== undefined &&
      (typeof body.region !== "string" || !/^[A-Za-z]{2}$/.test(body.region))) throw bad();
  if (typeof body.instrumental !== "boolean") throw bad();
  if (typeof source.kind !== "string" || source.kind.length > 20 || CONTROL.test(source.kind) ||
      typeof source.format !== "string" || source.format.length > 20 || CONTROL.test(source.format)) throw bad();
  if (!Number.isInteger(source.bytes) || (source.bytes as number) < 0) throw bad();
  if (typeof source.seconds !== "number" || !Number.isFinite(source.seconds) || source.seconds < 0) throw bad();
  const sourceId = optionalUuid(source.id);
  const style = validateStyle(body.style);
  const args: ReserveArgs = {
    user: user.id, request, platform: body.platform, build: Math.min(body.build as number, INT32_MAX), contract: 1,
    region: typeof body.region === "string" ? body.region.toUpperCase() : null,
    preset: style.preset, text: style.text, instrumental: body.instrumental,
    sourceKind: source.kind, sourceId, format: source.format,
    // Out-of-range values still reach SQL, clamped, so its refusals keep their documented order.
    bytes: Math.min(source.bytes as number, INT32_MAX), seconds: Math.min(source.seconds, 1_000_000),
  };
  return args;
}

// ------------------------------------------------------------------ actions

async function uploadFor(deps: ApiDeps, job: JobJson, source: { format: SourceFormat; bytes: number }) {
  if (job.status !== "awaiting_upload") return null;
  const contentType = SOURCE_CONTENT_TYPE[source.format];
  let url: string;
  try {
    url = await deps.storage.presignPut(sourceKey(job.id, source.format), contentType, source.bytes);
  } catch {
    throw new AISongError("TRY_AGAIN");
  }
  return {
    method: "PUT",
    url,
    headers: { "Content-Type": contentType, "Content-Length": String(source.bytes), "If-None-Match": "*" },
    expires_at: isoTime(deps.now() + UPLOAD_LINK_SECONDS * 1000),
  };
}

export async function createAction(deps: ApiDeps, user: User, body: Body) {
  const args = parseCreate(body, user);
  // Replay, or the cheap refusals, before anything outside the database is asked.
  const dry = await deps.db.reserve(args, true);
  let plus = false;
  const checkPlus = async (countsPromotional: boolean) => {
    await requirePlus(deps.plus, user.id, countsPromotional, deps.now());
    plus = true;
  };
  if (!dry.replayed && dry.dry_run) {
    const provider = deps.provider(dry.provider);
    if (!provider || !(await isReady(provider)) || !deps.storage.configured()) throw new AISongError("AI_SONG_UNAVAILABLE");
    // A free creation left needs no membership, so RevenueCat is asked only once none is (15.12).
    if (dry.requires_plus && !((dry.free_remaining ?? 0) > 0)) await checkPlus(dry.plus_counts_promotional);
  }
  // For a replay this restamps the link expiry; otherwise it re-checks everything under the lock and inserts.
  let real: ReserveAnswer;
  try {
    real = await deps.db.reserve(args, false, plus);
  } catch (error) {
    // The free creation went to another request between the dry run and the reservation: the
    // membership decides after all. Asked once; the reservation re-checks everything again.
    if (!(error instanceof AISongError) || error.code !== "PLUS_REQUIRED" || plus || dry.replayed || !dry.dry_run) {
      throw error;
    }
    await checkPlus(dry.plus_counts_promotional);
    real = await deps.db.reserve(args, false, plus);
  }
  if (!("job" in real)) throw new Error("reserve answered a dry run");
  const upload = await uploadFor(deps, real.job, real.source);
  if (!real.replayed) deps.log({ event: "ai_song.created", job: real.job.id, user: user.id, provider: real.job.provider });
  return { job: real.job, upload };
}

export async function submitAction(deps: ApiDeps, user: User, body: Body) {
  const id = uuidOf(body.id);
  const current = await deps.db.get(user.id, id, true);
  const key = sourceKey(id, current.source.format);
  const dropSource = () => deps.storage.deleteKeys([key]).catch(() => {});
  if (current.job.status !== "awaiting_upload") {
    if (current.job.status === "failed") await dropSource();
    return { job: current.job };
  }

  let info;
  try {
    info = await deps.storage.head(key);
  } catch {
    throw new AISongError("TRY_AGAIN");
  }
  if (!info) throw new AISongError("UPLOAD_MISSING");

  let valid = false;
  let seconds: number | null = null;
  // The stored object must be exactly what was declared before a byte of it is read.
  if (info.bytes === current.source.bytes && info.contentType === SOURCE_CONTENT_TYPE[current.source.format] &&
      !info.contentEncoding) {
    let bytes: Uint8Array;
    try {
      bytes = await deps.storage.read(key, current.source.bytes);
    } catch {
      throw new AISongError("TRY_AGAIN");
    }
    if (bytes.byteLength === current.source.bytes) {
      const inspection = inspectSource(current.source.format, bytes);
      if (inspection.valid) {
        valid = true;
        seconds = inspection.seconds;
      }
    }
  }

  const marked = await deps.db.markUploaded(user.id, id, valid, seconds);
  if (marked.refusal) {
    await dropSource();
    deps.log({ event: "ai_song.submit_refused", job: id, user: user.id, failure: marked.job.failure });
    throw new AISongError(isErrorCode(marked.refusal) ? marked.refusal : "INTERNAL");
  }
  if (marked.job.status === "queued") {
    deps.log({ event: "ai_song.queued", job: id, user: user.id, provider: marked.job.provider });
    deps.advanceLater(id);
  } else if (marked.job.status === "failed") {
    await dropSource();
    deps.log({ event: "ai_song.submit_failed", job: id, user: user.id, failure: marked.job.failure });
  }
  return { job: marked.job };
}

export async function getAction(deps: ApiDeps, user: User, body: Body) {
  const id = uuidOf(body.id);
  const current = await deps.db.get(user.id, id);
  const job = current.job;
  if (job.status === "ready") {
    const expiresAt = isoTime(deps.now() + PLAY_LINK_SECONDS * 1000);
    try {
      for (const version of job.versions) {
        // A reported version plays nowhere; an embed version has no file (its player is `playback`).
        if (version.reported || version.playback?.kind === "embed" || !version.ext) {
          version.url = null;
          version.url_expires_at = null;
          continue;
        }
        version.url = await deps.storage.presignGet(versionKey(job.id, version.n, version.ext), PLAY_LINK_SECONDS);
        version.url_expires_at = expiresAt;
      }
    } catch {
      throw new AISongError("TRY_AGAIN");
    }
  }
  if (current.nudge) deps.advanceLater(id);
  return { job };
}

export async function listAction(deps: ApiDeps, user: User, body: Body) {
  let limit = 20;
  if (body.limit !== undefined && body.limit !== null) {
    if (!Number.isInteger(body.limit) || (body.limit as number) < 1 || (body.limit as number) > 50) throw bad();
    limit = body.limit as number;
  }
  let beforeTs: string | null = null;
  let beforeId: string | null = null;
  if (body.before !== undefined && body.before !== null) {
    if (typeof body.before !== "string" || !CURSOR.test(body.before)) throw bad();
    [beforeTs, beforeId] = body.before.split("|");
    // V8 rolls impossible dates over (Feb 30 → Mar 2) where Postgres refuses them: only a date
    // that reads back unchanged is one the server could have written (and none before 2000:
    // Postgres has no year 0).
    if (!UUID.test(beforeId) || Number.isNaN(Date.parse(beforeTs)) || beforeTs < "2000" ||
        new Date(beforeTs).toISOString() !== beforeTs) throw bad();
    beforeId = beforeId.toLowerCase();
  }
  const page = await deps.db.list(user.id, limit, beforeTs, beforeId);
  // Links are only ever issued by `get`.
  for (const job of page.jobs) {
    for (const version of job.versions) {
      version.url = null;
      version.url_expires_at = null;
    }
  }
  return { jobs: page.jobs, next: page.next };
}

export async function deleteAction(deps: ApiDeps, user: User, body: Body) {
  const id = uuidOf(body.id);
  await deps.db.delete(user.id, id);
  unpublishSoon(deps, id);
  // If storage fails the answer is still "deleted"; the sweep finishes the work.
  try {
    await deps.storage.deletePrefix(jobPrefix(id));
    await deps.db.swept([id], "all");
  } catch {
    deps.log({ event: "ai_song.delete_storage_failed", job: id });
  }
  return { deleted: true };
}

const REASONS = ["offensive", "copies_existing", "voice", "other"];

export async function reportAction(deps: ApiDeps, user: User, body: Body) {
  const id = uuidOf(body.id);
  if (!Number.isInteger(body.version) || (body.version as number) < 1 || (body.version as number) > 4) throw bad();
  if (typeof body.reason !== "string" || !REASONS.includes(body.reason)) throw bad();
  let note: string | null = null;
  if (body.note !== null && body.note !== undefined) {
    if (typeof body.note !== "string" || Array.from(body.note).length > 300 || NUL.test(body.note)) throw bad();
    note = body.note.trim() || null;
  }
  await deps.db.report(user.id, id, body.version as number, body.reason, note);
  deps.log({ event: "ai_song.reported", job: id, user: user.id });
  unpublishSoon(deps, id);
  return { reported: true };
}

/** The database queued the job's embed songs for unpublishing; start on them now. Never fails the answer. */
function unpublishSoon(deps: ApiDeps, jobId: string) {
  try {
    deps.unpublishLater?.(jobId);
  } catch {
    deps.log({ event: "ai_song.unpublish_failed", job: jobId });
  }
}

export async function dispatchAction(deps: ApiDeps, user: User, raw: unknown) {
  const { action, body } = envelope(raw);
  switch (action) {
    case "create": return await createAction(deps, user, body);
    case "submit": return await submitAction(deps, user, body);
    case "get": return await getAction(deps, user, body);
    case "list": return await listAction(deps, user, body);
    case "delete": return await deleteAction(deps, user, body);
    default: return await reportAction(deps, user, body);
  }
}

// ------------------------------------------------------------------ HTTP (4.4)

export const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};

const respond = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { ...CORS, "Content-Type": "application/json" } });

export function errorResponse(error: unknown): Response {
  if (error instanceof AISongError) return respond({ error: error.message, code: error.code }, error.status);
  return respond({ error: ERROR_CODES.INTERNAL.message, code: "INTERNAL" }, 500);
}

/** Resolves the signed-in caller, or throws AISongError("SIGNED_OUT"). */
export type Authenticate = (req: Request) => Promise<User>;

export async function handleRequest(req: Request, authenticate: Authenticate, deps: () => ApiDeps,
                                    log: Logger): Promise<Response> {
  if (req.method === "OPTIONS") return new Response(null, { headers: CORS });
  try {
    if (req.method !== "POST") throw new AISongError("BAD_REQUEST", 405);
    const user = await authenticate(req);
    const text = await readBody(req);
    let body: unknown;
    try {
      body = JSON.parse(text);
    } catch {
      throw bad();
    }
    return respond(await dispatchAction(deps(), user, body));
  } catch (error) {
    if (!(error instanceof AISongError)) {
      log({ event: "ai_song.internal_error", step: (error instanceof Error ? error.name : "unknown").slice(0, 40) });
    }
    return errorResponse(error);
  }
}

/** The body, read as a stream and refused as soon as it passes MAX_BODY_BYTES, with or without a Content-Length. */
async function readBody(req: Request): Promise<string> {
  const declared = Number(req.headers.get("Content-Length"));
  if (Number.isFinite(declared) && declared > MAX_BODY_BYTES) throw bad();
  if (!req.body) return "";
  const reader = req.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_BODY_BYTES) throw bad();
      chunks.push(value);
    }
  } catch (error) {
    await reader.cancel().catch(() => {});
    if (error instanceof AISongError) throw error;
    throw bad();
  } finally {
    reader.releaseLock();
  }
  const buffer = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    buffer.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder().decode(buffer);
}
