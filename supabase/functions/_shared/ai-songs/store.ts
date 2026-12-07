// The only AI songs file that touches Supabase and R2: it implements the dependencies of api.ts and
// advance.ts. Not loadable under the Node test shim (r2.ts imports npm: packages); everything it
// wires is tested through fakes.
import {
  admin, caller, deleteKeys, HttpError, listKeys, presignGet, presignPut, privateVideoBucketUrl, privateVideoR2,
} from "../r2.ts";
import { revenueCatBaseURL } from "../invite-rewards.ts";
import type { ApiDb, ApiDeps, ReserveAnswer, User } from "./api.ts";
import { type AdvanceDeps, type GateAnswer, type UnpublishItem, unpublishDue, type WorkerDb } from "./advance.ts";
import { SUNO_MCP_BINDINGS, type SunoConfig } from "./provider-suno.ts";
import { providerFor, type SunoStoreDeps } from "./providers.ts";
import type { RefreshLease, SunoCredential, SunoCredentialStore } from "./suno-auth.ts";
import {
  type AISongStorage, AISongError, type ClaimedJob, type Logger, logLine, refusalFromDatabase, withTimeout,
} from "./types.ts";

const STORAGE_TIMEOUT_MS = 30_000;

export const log: Logger = (event) => console.log(logLine(event));

type Rpc = <T>(name: string, args: Record<string, unknown>) => Promise<T>;

/** Calls a service function; a documented refusal becomes its AISongError, anything else a plain error. */
function rpc(): Rpc {
  const db = admin();
  return async <T>(name: string, args: Record<string, unknown>) => {
    const { data, error } = await db.rpc(name, args);
    if (error) {
      const refusal = refusalFromDatabase(error);
      if (refusal) throw refusal;
      throw new Error(`database call ${name} failed`);
    }
    return data as T;
  };
}

/** The signed-in caller; any failure of the session is SIGNED_OUT. */
export async function authenticate(req: Request): Promise<User> {
  try {
    const user = await caller(req);
    return { id: user.id.toLowerCase() };
  } catch (error) {
    if (error instanceof HttpError && error.status === 401) throw new AISongError("SIGNED_OUT");
    throw error;
  }
}

// ------------------------------------------------------------------ storage

function bucketOrNull(): string | null {
  try {
    privateVideoR2();
    return privateVideoBucketUrl();
  } catch {
    return null;
  }
}

export function privateStorage(): AISongStorage {
  const bucket = bucketOrNull();
  const need = () => {
    if (!bucket) throw new Error("private bucket is not configured");
    return bucket;
  };
  const object = (key: string) => `${need()}/${key}`;
  return {
    configured: () => bucket !== null,
    presignPut: (key, contentType, bytes) => presignPut(key, contentType, bytes, need()),
    presignGet: (key, seconds) => presignGet(key, need(), seconds),
    async head(key) {
      const res = await privateVideoR2().fetch(object(key), { method: "HEAD", signal: AbortSignal.timeout(STORAGE_TIMEOUT_MS) });
      if (res.status === 404) return null;
      if (!res.ok) throw new Error(`storage head: ${res.status}`);
      return {
        bytes: Number(res.headers.get("Content-Length")),
        contentType: res.headers.get("Content-Type"),
        contentEncoding: res.headers.get("Content-Encoding"),
      };
    },
    async read(key, maxBytes) {
      const res = await privateVideoR2().fetch(object(key), { signal: AbortSignal.timeout(STORAGE_TIMEOUT_MS) });
      if (!res.ok) {
        await res.body?.cancel();
        throw new Error(`storage read: ${res.status}`);
      }
      if (Number(res.headers.get("Content-Length")) > maxBytes) {
        await res.body?.cancel();
        throw new Error("storage read: too large");
      }
      const bytes = new Uint8Array(await res.arrayBuffer());
      if (bytes.byteLength > maxBytes) throw new Error("storage read: too large");
      return bytes;
    },
    async put(key, bytes, contentType) {
      const res = await privateVideoR2().fetch(object(key), {
        method: "PUT",
        headers: { "Content-Type": contentType, "Content-Length": String(bytes.byteLength), "If-None-Match": "*" },
        body: bytes as Uint8Array<ArrayBuffer>,
        signal: AbortSignal.timeout(STORAGE_TIMEOUT_MS),
      });
      await res.body?.cancel();
      if (res.status === 412) return "exists";
      if (!res.ok) throw new Error(`storage put: ${res.status}`);
      return "stored";
    },
    deleteKeys: async (keys) => {
      if (keys.length) await withTimeout(deleteKeys(keys, need()), STORAGE_TIMEOUT_MS, "storage delete");
    },
    async deletePrefix(prefix) {
      if (!/^ai-songs\/[0-9a-f-]{36}\/$/.test(prefix)) throw new Error("refusing to delete outside one job");
      const keys = await withTimeout(listKeys(prefix, need()), STORAGE_TIMEOUT_MS, "storage list");
      if (keys.length) await withTimeout(deleteKeys(keys, need()), STORAGE_TIMEOUT_MS, "storage delete");
    },
  };
}

// ------------------------------------------------------------------ database

function apiDb(call: Rpc): ApiDb {
  return {
    reserve: (a, dryRun, plus) => call<ReserveAnswer>("ai_song_reserve", {
      p_user: a.user, p_request: a.request, p_platform: a.platform, p_build: a.build, p_contract: a.contract,
      p_region: a.region, p_preset: a.preset, p_text: a.text, p_instrumental: a.instrumental,
      p_source_kind: a.sourceKind, p_source_id: a.sourceId, p_format: a.format, p_bytes: a.bytes,
      p_seconds: a.seconds, p_dry_run: dryRun, p_plus: plus ?? false,
    }),
    markUploaded: (user, job, valid, seconds) =>
      call("ai_song_mark_uploaded", { p_user: user, p_job: job, p_valid: valid, p_seconds: seconds }),
    get: (user, job, forSubmit) => call("ai_song_get", { p_user: user, p_job: job, p_for_submit: forSubmit ?? false }),
    list: (user, limit, beforeTs, beforeId) =>
      call("ai_song_list", { p_user: user, p_limit: limit, p_before_ts: beforeTs, p_before_id: beforeId }),
    delete: (user, job) => call("ai_song_delete", { p_user: user, p_job: job }),
    report: async (user, job, version, reason, note) => {
      await call("ai_song_report", { p_user: user, p_job: job, p_version: version, p_reason: reason, p_note: note });
    },
    swept: async (jobs, what) => {
      await call("ai_song_swept", { p_jobs: jobs, p_what: what });
    },
  };
}

function workerDb(call: Rpc): WorkerDb {
  return {
    async claim(jobId) {
      const rows = await call<ClaimedJob[] | null>("ai_song_claim", { p_job: jobId, p_limit: 1 });
      return rows?.[0] ?? null;
    },
    beginSubmission: (job, claim) => call<GateAnswer>("ai_song_begin_submission", { p_job: job, p_claim: claim }),
    recordSubmission: (job, claim, providerJobId, delay) => call("ai_song_record_submission", {
      p_job: job, p_claim: claim, p_provider_job_id: providerJobId, p_delay_seconds: delay,
    }),
    release: (job, claim, delay, outcome, state) => call("ai_song_release", {
      p_job: job, p_claim: claim, p_delay_seconds: delay, p_outcome: outcome, p_state: state ?? null,
    }),
    reserveResult: (job, claim, id, playback) => call("ai_song_reserve_result", {
      p_job: job, p_claim: claim, p_provider_result_id: id, p_playback: playback ?? "audio",
    }),
    recordResult: (job, claim, n, contentType, bytes, seconds) => call("ai_song_record_result", {
      p_job: job, p_claim: claim, p_n: n, p_content_type: contentType, p_bytes: bytes, p_seconds: seconds,
    }),
    finish: (job, claim, status, failure, nothingStarted) => call("ai_song_finish", {
      p_job: job, p_claim: claim, p_status: status, p_failure: failure, p_nothing_started: nothingStarted ?? false,
    }),
    pause: async (reason) => {
      await call("ai_song_pause", { p_reason: reason });
    },
    sweep: (limit) => call("ai_song_sweep", { p_limit: limit }),
    swept: async (jobs, what) => {
      await call("ai_song_swept", { p_jobs: jobs, p_what: what });
    },
    recordEmbedResult: (job, claim, n, seconds, embed) => call("ai_song_record_embed_result", {
      p_job: job, p_claim: claim, p_n: n, p_seconds: seconds, p_title: embed.title, p_style: embed.style,
      p_song_url: embed.songUrl, p_cover_image_url: embed.coverImageUrl,
    }),
    unpublishClaim: async (job, limit) =>
      (await call<UnpublishItem[] | null>("ai_song_unpublish_claim", { p_job: job, p_limit: limit })) ?? [],
    unpublishDone: async (provider, clipId, ok, error) => {
      await call("ai_song_unpublish_done", { p_provider: provider, p_clip_id: clipId, p_ok: ok, p_error: error });
    },
  };
}

// ------------------------------------------------------------------ the Suno sign-in (6.7)

/**
 * The owner's Suno sign-in in `ai_song_suno_credential`. The tokens are read straight from the
 * table with the service role (no function returns them) and are never logged; every change goes
 * through the `ai_song_suno_*` functions, which serialize refreshes with a lease.
 */
function sunoCredentialStore(call: Rpc): SunoCredentialStore {
  const table = () => admin().from("ai_song_suno_credential");
  const select = async <T>(columns: string): Promise<T | null> => {
    const { data, error } = await table().select(columns).eq("id", true).maybeSingle();
    if (error) throw new Error("database read of the Suno sign-in failed");
    return (data as T | null) ?? null;
  };
  return {
    async read(): Promise<SunoCredential | null> {
      const row = await select<{ status: "ok" | "broken"; access_token: string | null; access_expires_at: string | null;
                                 refresh_token: string | null }>("status, access_token, access_expires_at, refresh_token");
      if (!row) return null;
      const expires = row.access_expires_at ? Date.parse(row.access_expires_at) : NaN;
      return {
        status: row.status,
        accessToken: row.access_token,
        accessExpiresAt: Number.isFinite(expires) ? expires : null,
        hasRefreshToken: typeof row.refresh_token === "string" && row.refresh_token !== "",
      };
    },
    async beginRefresh(): Promise<RefreshLease> {
      const answer = await call<{ state: string; lease?: string }>("ai_song_suno_begin_refresh", { p_lease_seconds: 60 });
      if (answer.state !== "refresh" || typeof answer.lease !== "string") {
        const state = answer.state === "fresh" || answer.state === "busy" || answer.state === "broken" ? answer.state : "missing";
        return { state };
      }
      const row = await select<{ client_id: string; refresh_token: string | null }>("client_id, refresh_token");
      if (!row?.refresh_token) {
        await call("ai_song_suno_refresh_failed", { p_lease: answer.lease, p_error: "no_refresh_token", p_broken: true });
        return { state: "broken" };
      }
      return { state: "refresh", lease: answer.lease, clientId: row.client_id, refreshToken: row.refresh_token };
    },
    finishRefresh: (lease, a, spent) => call<boolean>("ai_song_suno_finish_refresh", {
      p_lease: lease, p_access_token: a.accessToken, p_expires_in: a.expiresIn, p_refresh_token: a.refreshToken,
      p_scope: a.scope, p_spent_refresh_token: spent,
    }),
    refreshFailed: async (lease, error, broken, spent) => {
      await call("ai_song_suno_refresh_failed", {
        p_lease: lease, p_error: error, p_broken: broken, p_spent_refresh_token: spent,
      });
    },
    invalidate: async () => {
      await call("ai_song_suno_invalidate_access", {});
    },
  };
}

function sunoConfig(call: Rpc): () => Promise<SunoConfig> {
  return async () => {
    const c = await call<{ songs_playlist_id: string | null; uploads_playlist_id: string | null;
                           upload_hosts: string[] | null } | null>("ai_song_suno_config", {});
    return {
      songsPlaylistId: c?.songs_playlist_id ?? null,
      uploadsPlaylistId: c?.uploads_playlist_id ?? null,
      uploadHosts: c?.upload_hosts?.length ? c.upload_hosts : SUNO_MCP_BINDINGS.defaults.uploadHosts,
    };
  };
}

// ------------------------------------------------------------------ wiring

const env = { get: (name: string) => Deno.env.get(name) || undefined };
const now = () => Date.now();
const providerDeps = (call: Rpc) => {
  const suno: SunoStoreDeps = { store: sunoCredentialStore(call), config: sunoConfig(call) };
  return { fetch: (input: RequestInfo | URL, init?: RequestInit) => fetch(input, init), now, suno };
};

export function advanceDeps(): AdvanceDeps {
  const call = rpc();
  const deps = providerDeps(call);
  return {
    db: workerDb(call),
    storage: privateStorage(),
    provider: (name) => providerFor(name, env, deps),
    log,
    now,
  };
}

/** Unpublishes one job's embed songs now (after a delete or report), in the background. */
export const unpublishJob = (jobId: string) => unpublishDue(advanceDeps(), jobId);

export function apiDeps(advanceLater: (jobId: string) => void, unpublishLater?: (jobId: string) => void): ApiDeps {
  const call = rpc();
  const deps = providerDeps(call);
  return {
    db: apiDb(call),
    storage: privateStorage(),
    provider: (name) => providerFor(name, env, deps),
    unpublishLater,
    plus: {
      begin: (user) => call<string>("ai_song_plus_begin", { p_user: user }),
      confirm: async (user) => {
        await call("ai_song_plus_confirm", { p_user: user });
      },
      fetch: (input, init) => fetch(input, init),
      secretKey: env.get("REVENUECAT_SECRET_KEY"),
      baseURL: revenueCatBaseURL(env.get("REVENUECAT_API_URL")),
    },
    advanceLater,
    log,
    now,
  };
}
