// AI songs: the provider interface (docs/ai-songs.md 6.2), the error codes of the contract (4.9),
// and the shapes the database functions hand to the TypeScript side.
// Pure TypeScript: no npm/jsr imports, no enums, no parameter properties, so it loads under
// Node's test runner as well as Deno.

// ------------------------------------------------------------------ provider seam (6.2)

export type AISongSource = {
  format: "wav" | "m4a";
  contentType: "audio/wav" | "audio/mp4";
  bytes: number;
  seconds: number;
  /** The file, read from HandStrudel storage. */
  read(): Promise<Uint8Array>;
  /** A short-lived link to the file in HandStrudel storage, for a provider that fetches.
   *  The link names the job and nothing about the account. */
  url(expiresInSeconds: number): Promise<string>;
};

export type AISongRequest = {
  /** HandStrudel's job id. The only identifier a provider may be given. */
  jobId: string;
  source: AISongSource;
  /** A preset's prompt or the player's own checked text. */
  stylePrompt: string;
  /** true = no vocals. */
  instrumental: boolean;
  /** Always null in 1.0.2 (6.9). */
  callbackUrl: string | null;
  /** Aborted when the step's time limit passes (6.4). The adapter passes it to every request it
   *  makes for this call, uploads included. */
  signal: AbortSignal;
  /** Which try this is (the gate's count, 1 for the first; a `continue` step does not count). An
   *  adapter derives a provider idempotency key from the job id and this, so a retry after a
   *  definite refusal uses a new key and a recovery after an unknown answer the same one. */
  attempt?: number;
};

/** What `recover` gets to repeat an unknown creation call exactly (same idempotency key). */
export type RecoverContext = {
  state: ProviderState | null;
  attempt: number;
  stylePrompt: string;
  instrumental: boolean;
};

export type RecoverOutcome = { providerJobId: string } | { nothingStarted: true } | null;

/** Opaque to everything but the adapter. JSON of at most 2 048 bytes; never a key. */
export type ProviderState = Record<string, unknown>;

export type SubmitOutcome =
  | { kind: "accepted"; providerJobId: string }
  /** A definite refusal of this input (content rules, unusable audio). Not retried. */
  | { kind: "rejected" }
  /** Definitely nothing was started (documented busy / rate limit / out of credit). Retried, except:
   *  `no_credit` pauses Suno; `quota` (the provider's daily quota) ends the job as `daily_cap` and
   *  `unavailable` (the provider sign-in is gone or the plan refuses) as `unavailable`, both uncharged. */
  | { kind: "not_accepted"; retryAfterSeconds?: number; reason?: "no_credit" | "quota" | "unavailable" }
  /** A preparatory step is done and nothing that costs credits has started.
   *  submit is called again with this state after delaySeconds. */
  | { kind: "continue"; state: ProviderState; delaySeconds: number };
// A thrown error means "unknown": the provider may have started a job.

/** What an embed provider tells about one result besides its id and length (4.5, 15.10). Links
 *  are the provider's public song page and cover image only, never a file or a credential. */
export type EmbedMeta = { title: string | null; style: string | null; songUrl: string | null; coverImageUrl: string | null };

/** id: the provider's own stable identifier of one result within the job. `embed` is set by an
 *  embed provider (`playback: "embed"`): the result is played through its embed player. */
export type ProviderResult = { id: string; seconds: number | null; embed?: EmbedMeta };

/** Making one embed result playable (publishing it). `pending`: not yet, look again later. */
export type PublishOutcome = { kind: "published" } | { kind: "pending"; retryAfterSeconds: number };

export type PollOutcome =
  | { kind: "pending" }
  | { kind: "succeeded"; results: ProviderResult[] }
  | { kind: "failed"; reason: "rejected" | "error" };

export type DownloadLimits = { maxBytes: number; timeoutMs: number };

export type ProviderDeps = {
  fetch: typeof fetch;
  /** The guarded download of 8.6, bound to the adapter's resultHosts. */
  download(url: string, limits: DownloadLimits): Promise<Uint8Array>;
  now(): number;
};

export interface AISongProvider {
  readonly name: "fake" | "suno";
  /** Hosts result links may point at; a name also covers its subdomains. */
  readonly resultHosts: readonly string[];
  /** The time limit of one submit call, sized for the adapter's slowest documented step (for
   *  example a source upload in a "continue" step). Kept within 1 to 50 s; default 20 s (6.4). */
  readonly submitTimeoutMs?: number;
  /** How results reach players: "audio" (the default) copies each result's file into HandStrudel
   *  storage with fetchResult; "embed" records the provider's metadata and plays the result in the
   *  provider's embed player, after publishResult made it playable. */
  readonly playback?: "audio" | "embed";
  /** True only when the adapter is finished and has what it needs (for Suno: a key or a working
   *  sign-in). May ask the database, so callers await it. */
  ready(): boolean | Promise<boolean>;
  submit(request: AISongRequest, state: ProviderState | null): Promise<SubmitOutcome>;
  poll(providerJobId: string): Promise<PollOutcome>;
  /** The bytes of one result. Result links never leave the adapter and are never stored. */
  fetchResult(providerJobId: string, resultId: string, limits: DownloadLimits): Promise<Uint8Array>;
  /** After an unknown submit: the provider's job for this jobId; `nothingStarted` when the adapter
   *  knows nothing costly was started (the unknown step was a free one, or repeating the call with
   *  the same idempotency key was definitely refused); null if none or unknowable.
   *  `context` lets an adapter repeat the unknown call with the same idempotency key. */
  recover(jobId: string, context?: RecoverContext): Promise<RecoverOutcome>;
  /** Embed providers: makes one result playable (for Suno: public, not remixable, on the playlist). */
  publishResult?(providerJobId: string, result: ProviderResult): Promise<PublishOutcome>;
  /** Embed providers: makes a published result private again (delete, report). Throws to be retried. */
  unpublish?(resultId: string): Promise<void>;
}

/**
 * A provider call that failed, reduced to what may be logged (8.8): a short code, the HTTP status
 * and, for a JSON-RPC answer, its numeric error code. Never a body, a link or a key.
 *
 * - `transient`: the same call may work later (network, time-out, 429, 5xx, a cut-off stream).
 *   Otherwise permanent: it fails the same way until something is changed (key, binding, server).
 * - `notExecuted`: the server certainly did not act on the call (it was refused before it reached
 *   the server, or refused as unauthorized, malformed, rate limited or naming an unknown tool).
 *   Only then may an adapter answer `not_accepted` for a submit; anything else stays "unknown".
 */
export class ProviderCallError extends Error {
  code: string;
  transient: boolean;
  notExecuted: boolean;
  http: number | null;
  rpcCode: number | null;
  retryAfterSeconds: number | null;
  /** A word from a fixed vocabulary (or `status_<NNN>`) found in a JSON-RPC error's message, so an
   *  adapter can tell a quota from a conflict without the message itself being kept. */
  detail: string | null;

  constructor(code: string, details: {
    transient: boolean; notExecuted?: boolean; http?: number | null; rpcCode?: number | null; retryAfterSeconds?: number | null;
    detail?: string | null;
  }) {
    super(`provider call failed: ${code}${details.http ? ` (HTTP ${details.http})` : ""}${
      typeof details.rpcCode === "number" ? ` (JSON-RPC ${details.rpcCode})` : ""}`);
    this.name = "ProviderCallError";
    this.code = code;
    this.transient = details.transient;
    this.notExecuted = details.notExecuted ?? false;
    this.http = details.http ?? null;
    this.rpcCode = details.rpcCode ?? null;
    this.retryAfterSeconds = details.retryAfterSeconds ?? null;
    this.detail = details.detail ?? null;
  }
}

// ------------------------------------------------------------------ error codes (4.9)

export const ERROR_CODES = {
  BAD_REQUEST: { status: 400, message: "Something went wrong. Try again." },
  SIGNED_OUT: { status: 401, message: "Sign in to make AI songs." },
  PROFILE_REQUIRED: { status: 403, message: "Finish setting up your profile to make AI songs." },
  CONSENT_REQUIRED: { status: 403, message: "Agree to how AI songs work before making one." },
  PLUS_REQUIRED: { status: 403, message: "AI songs need HandStrudel+." },
  NOT_FOUND: { status: 404, message: "This AI song is no longer available." },
  UPDATE_REQUIRED: { status: 409, message: "Update HandStrudel to make AI songs." },
  ANOTHER_IN_PROGRESS: {
    status: 409,
    message: "You already have an AI song in the making. You can start another when it's done.",
  },
  STILL_IN_PROGRESS: {
    status: 409,
    message: "This AI song is still being made. You can delete it when it's done.",
  },
  UPLOAD_MISSING: { status: 409, message: "The take's audio didn't finish uploading. Try again." },
  SOURCE_TOO_LARGE: { status: 413, message: "This take's audio couldn't be prepared. Try another take." },
  SOURCE_TOO_SHORT: { status: 422, message: "This take is too short to make an AI song." },
  SOURCE_TOO_LONG: { status: 422, message: "This take is too long to make an AI song." },
  SOURCE_FORMAT: { status: 422, message: "This take's audio couldn't be prepared. Try another take." },
  STYLE_INVALID: {
    status: 422,
    message: "Use 3 to 120 letters, numbers and simple punctuation to describe the style.",
  },
  STYLE_BLOCKED: {
    status: 422,
    message: "That description can't be used. Describe the sound and mood, without names, links or offensive words.",
  },
  VOCALS_UNAVAILABLE: {
    status: 422,
    message: "Vocals aren't available right now. Make an instrumental instead.",
  },
  ALLOWANCE_USED: { status: 429, message: "You've made your AI songs for this month." },
  DAILY_CAP: { status: 429, message: "Today's AI songs are all taken. Try again tomorrow." },
  RATE_LIMITED: { status: 429, message: "Too many tries. Try again in about an hour." },
  AI_SONG_UNAVAILABLE: { status: 503, message: "AI songs aren't available right now." },
  PLUS_CHECK_FAILED: {
    status: 503,
    message: "Couldn't check your HandStrudel+ membership. Try again in a moment.",
  },
  TRY_AGAIN: { status: 503, message: "Something went wrong. Try again." },
  INTERNAL: { status: 500, message: "Something went wrong." },
} as const;

export type AISongErrorCode = keyof typeof ERROR_CODES;

export function isErrorCode(value: unknown): value is AISongErrorCode {
  return typeof value === "string" && Object.prototype.hasOwnProperty.call(ERROR_CODES, value);
}

/** A contract error: the handler answers `{ error, code }` with `status`. */
export class AISongError extends Error {
  code: AISongErrorCode;
  status: number;

  constructor(code: AISongErrorCode, status?: number) {
    super(ERROR_CODES[code].message);
    this.name = "AISongError";
    this.code = code;
    this.status = status ?? ERROR_CODES[code].status;
  }
}

/** A database refusal (`raise exception '<CODE>' using errcode = 'P0001'`) as a contract error,
 *  or null when the database error is something else. */
export function refusalFromDatabase(error: { code?: string; message?: string } | null | undefined): AISongError | null {
  if (error?.code === "P0001" && isErrorCode(error.message)) return new AISongError(error.message);
  return null;
}

// ------------------------------------------------------------------ shapes from the database

export type JobStatus = "awaiting_upload" | "queued" | "generating" | "ready" | "failed";
export type JobFailure =
  | "canceled" | "upload_expired" | "source_invalid" | "daily_cap" | "rejected"
  | "provider_error" | "timeout" | "unavailable";

export type JobVersion = {
  n: number;
  /** The file fields: null for an embed version. */
  content_type: "audio/mpeg" | "audio/wav" | "audio/mp4" | null;
  ext: "mp3" | "wav" | "m4a" | null;
  bytes: number | null;
  seconds: number | null;
  reported: boolean;
  url: string | null;
  url_expires_at: string | null;
  /** Additive keys of contract 1 (4.5, 15.10). `embed_url` is null for audio and reported versions. */
  playback: { kind: "audio" | "embed"; embed_url: string | null };
  clip_id: string | null;
  title: string | null;
  style: string | null;
  song_url: string | null;
  cover_image_url: string | null;
};

/** The job object of 4.5, exactly as `ai_song_internal.job_json` builds it. */
export type JobJson = {
  id: string;
  status: JobStatus;
  failure: JobFailure | null;
  provider: "fake" | "suno";
  created_at: string;
  finished_at: string | null;
  style: { preset: string | null; label: string; text: string | null };
  instrumental: boolean;
  source: { kind: "draft"; id: string | null; seconds: number };
  versions: JobVersion[];
};

export type SourceFormat = "wav" | "m4a";

export const SOURCE_CONTENT_TYPE: Record<SourceFormat, "audio/wav" | "audio/mp4"> = {
  wav: "audio/wav",
  m4a: "audio/mp4",
};

/** Storage keys hold only the job id (D13). */
export const sourceKey = (jobId: string, format: SourceFormat) => `ai-songs/${jobId.toLowerCase()}/source.${format}`;
export const versionKey = (jobId: string, n: number, ext: string) => `ai-songs/${jobId.toLowerCase()}/v${n}.${ext}`;
export const jobPrefix = (jobId: string) => `ai-songs/${jobId.toLowerCase()}/`;

/** One row of `ai_song_claim`. `claim` is the token, passed back exactly as received. */
export type ClaimedJob = {
  id: string;
  user_id: string | null;
  status: "queued" | "generating";
  provider: "fake" | "suno";
  provider_job_id: string | null;
  provider_state: ProviderState | null;
  style_prompt: string | null;
  instrumental: boolean;
  source: { format: SourceFormat; content_type: "audio/wav" | "audio/mp4"; bytes: number; seconds: number };
  submit_started: boolean;
  submit_age_seconds: number | null;
  submit_attempts: number;
  copy_failures: number;
  checks: number;
  results: { n: number; id: string; stored: boolean }[];
  claim: string;
};

/** What storage reports about one object, without reading it. */
export type ObjectInfo = { bytes: number; contentType: string | null; contentEncoding: string | null };

/** HandStrudel's private bucket. Every method throws on a storage failure. */
export type AISongStorage = {
  /** False when the private bucket's settings are missing. */
  configured(): boolean;
  /** A write-once (If-None-Match: *) upload link, valid 600 s, bound to type and length. */
  presignPut(key: string, contentType: string, bytes: number): Promise<string>;
  presignGet(key: string, seconds: number): Promise<string>;
  /** null when the object does not exist. */
  head(key: string): Promise<ObjectInfo | null>;
  read(key: string, maxBytes: number): Promise<Uint8Array>;
  /** Write once: "exists" when the object was already there (412). */
  put(key: string, bytes: Uint8Array, contentType: string): Promise<"stored" | "exists">;
  deleteKeys(keys: string[]): Promise<void>;
  deletePrefix(prefix: string): Promise<void>;
};

/** One log line (8.8). Nothing else may be logged. */
export type LogEvent = {
  event: string;
  job?: string | null;
  user?: string | null;
  status?: string | null;
  failure?: string | null;
  provider?: string | null;
  step?: string | null;
  http?: number | null;
  ms?: number | null;
};

export type Logger = (event: LogEvent) => void;

const LOG_FIELDS = ["event", "job", "user", "status", "failure", "provider", "step", "http", "ms"] as const;

/** The JSON line for an event, with only the allowed fields. */
export function logLine(event: LogEvent): string {
  const out: Record<string, unknown> = {};
  for (const key of LOG_FIELDS) {
    const value = event[key];
    if (value !== undefined && value !== null) out[key] = value;
  }
  return JSON.stringify(out);
}

/** Rejects after `ms` with an error; the work it races keeps its own outcome. */
export function withTimeout<T>(work: Promise<T>, ms: number, what: string): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const timeout = new Promise<never>((_, reject) => {
    timer = setTimeout(() => reject(new Error(`${what} timed out`)), ms);
  });
  return Promise.race([work, timeout]).finally(() => clearTimeout(timer));
}

export const isoTime = (ms: number) => new Date(ms).toISOString();

export const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
