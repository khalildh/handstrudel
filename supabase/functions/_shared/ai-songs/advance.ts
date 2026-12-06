// The state machine of docs/ai-songs.md 6.5, one step per call, plus the worker loop and the
// storage sweep (6.3, 5.10). Every database write passes the claim token back exactly as it was
// received; a write whose claim is gone changes nothing, so every step is safe to repeat.
import { sameSecret } from "../apns.ts";
import { sniffAudio } from "./media-sniff.ts";
import { readWav } from "./source-audio.ts";
import {
  type AISongProvider, type AISongRequest, type AISongStorage, type ClaimedJob, type EmbedMeta, type Logger,
  type ProviderResult, type ProviderState, type RecoverOutcome, AISongError, ProviderCallError, jobPrefix, sourceKey, versionKey, withTimeout,
} from "./types.ts";

/** The time limit of one provider call, unless the adapter declares its own for submit (6.4). */
export const PROVIDER_TIMEOUT_MS = 20_000;
/** Bounds of an adapter's own submit limit: a step must still end well inside one worker call. */
export const MIN_SUBMIT_TIMEOUT_MS = 1_000;
export const MAX_SUBMIT_TIMEOUT_MS = 50_000;
/** How long after the signal fires the step stops waiting for an adapter that ignores it. */
export const ABORT_GRACE_MS = 1_000;
/** `ai_song_jobs.provider_state` holds at most this many bytes of jsonb text. */
export const PROVIDER_STATE_MAX_BYTES = 2_048;
export const DOWNLOAD_TIMEOUT_MS = 45_000;
export const RESULT_MAX_BYTES = 26_214_400; // 25 MiB
export const MAX_VERSIONS = 4;
export const MAX_NOT_ACCEPTED = 3;
export const MAX_COPY_FAILURES = 5;
export const RECOVER_GIVE_UP_SECONDS = 5 * 60;
/** Lifetime of a link a provider may fetch the source from. */
export const SOURCE_LINK_SECONDS = 15 * 60;

export type UnpublishItem = {
  provider: "fake" | "suno"; clip_id: string; reason: "deleted" | "reported" | "failed" | "discarded";
};
export type ReleaseOutcome = "wait" | "not_accepted" | "continue" | "unknown" | "copy_failed";
export type GateAnswer = "go" | "stop" | "unavailable" | "canceled";

/** The worker's database functions (5.5). The claim is always the string `ai_song_claim` returned. */
export type WorkerDb = {
  claim(jobId: string | null): Promise<ClaimedJob | null>;
  beginSubmission(jobId: string, claim: string): Promise<GateAnswer>;
  recordSubmission(jobId: string, claim: string, providerJobId: string, delaySeconds: number): Promise<boolean>;
  release(jobId: string, claim: string, delaySeconds: number, outcome: ReleaseOutcome, state?: ProviderState | null): Promise<boolean>;
  /** `playback` "embed": reserved before the provider is asked to publish it, so SQL unpublishes it
   *  however the job ends (15.10). */
  reserveResult(jobId: string, claim: string, providerResultId: string, playback?: "audio" | "embed"): Promise<number | null>;
  recordResult(jobId: string, claim: string, n: number, contentType: string, bytes: number, seconds: number | null): Promise<boolean>;
  /** An embed version (15.10): the provider's metadata instead of a stored file. */
  recordEmbedResult(jobId: string, claim: string, n: number, seconds: number | null, embed: EmbedMeta): Promise<boolean>;
  finish(jobId: string, claim: string, status: "ready" | "failed", failure: string | null, nothingStarted?: boolean): Promise<boolean>;
  /** Due unpublish work (delete, report), leased for two minutes; one job's only when `jobId` is set. */
  unpublishClaim(jobId: string | null, limit: number): Promise<UnpublishItem[]>;
  unpublishDone(provider: string, clipId: string, ok: boolean, error: string | null): Promise<void>;
  pause(reason: string): Promise<void>;
  sweep(limit: number): Promise<{ sources: { job: string; key: string }[]; prefixes: { job: string; prefix: string }[] }>;
  swept(jobIds: string[], what: "source" | "all"): Promise<void>;
};

export type AdvanceDeps = {
  db: WorkerDb;
  storage: AISongStorage;
  provider(name: string): AISongProvider | null;
  log: Logger;
  now(): number;
};

export type StepResult = { job: string | null; step: string };

/** The limit of one submit call: the adapter's own (sized for its upload path), within bounds. */
export function submitTimeoutFor(provider: AISongProvider): number {
  const declared = provider.submitTimeoutMs;
  if (typeof declared !== "number" || !Number.isFinite(declared)) return PROVIDER_TIMEOUT_MS;
  return Math.min(MAX_SUBMIT_TIMEOUT_MS, Math.max(MIN_SUBMIT_TIMEOUT_MS, Math.round(declared)));
}

/** The length of `state` as Postgres prints jsonb (`{"a": 1, "b": [1, 2]}`), or null if it is no
 *  JSON object Postgres can hold. */
export function providerStateBytes(state: unknown): number | null {
  if (!state || typeof state !== "object" || Array.isArray(state)) return null;
  let json: string | undefined;
  try {
    json = JSON.stringify(state);
  } catch {
    return null;
  }
  // jsonb cannot hold U+0000 (22P05).
  if (json === undefined || json.includes("\\u0000")) return null;
  const text = (value: unknown): string => {
    if (Array.isArray(value)) return `[${value.map(text).join(", ")}]`;
    if (value && typeof value === "object") {
      return `{${Object.entries(value).map(([k, v]) => `${JSON.stringify(k)}: ${text(v)}`).join(", ")}}`;
    }
    return JSON.stringify(value);
  };
  return new TextEncoder().encode(text(JSON.parse(json))).byteLength;
}

/** Claims one due job (or the given one), does one step and releases or finishes it. */
export async function advance(deps: AdvanceDeps, jobId: string | null): Promise<StepResult> {
  const job = await deps.db.claim(jobId);
  if (!job) return { job: null, step: "nothing_due" };
  const started = deps.now();
  let step = "unknown";
  try {
    step = await stepFor(deps, job);
  } catch (error) {
    // A database or storage error outside the provider calls: the claim goes stale and the step
    // is done again in a few minutes.
    step = "error";
    deps.log({ event: "ai_song.step_error", job: job.id, provider: job.provider, step: errorKind(error) });
  }
  deps.log({ event: "ai_song.step", job: job.id, status: job.status, provider: job.provider, step, ms: deps.now() - started });
  return { job: job.id, step };
}

const errorKind = (error: unknown) => (error instanceof Error ? error.name : "unknown").slice(0, 40);

async function stepFor(deps: AdvanceDeps, job: ClaimedJob): Promise<string> {
  const provider = deps.provider(job.provider);
  if (job.status === "queued" && !job.submit_started) {
    if (!provider || !(await isReady(provider))) {
      await finish(deps, job, "failed", "unavailable", true);
      return "unavailable";
    }
    return await submit(deps, job, provider);
  }
  if (job.status === "queued") {
    if (!provider) {
      await finish(deps, job, "failed", "provider_error");
      return "recover_no_provider";
    }
    return await recover(deps, job, provider);
  }
  if (!provider || !job.provider_job_id) {
    await finish(deps, job, "failed", "provider_error");
    return "poll_no_provider";
  }
  return await poll(deps, job, provider, job.provider_job_id);
}

/** `ready()` may ask the database (Suno's sign-in): an error or a hang counts as not ready. */
export async function isReady(provider: AISongProvider): Promise<boolean> {
  try {
    return await withTimeout(Promise.resolve(provider.ready()), PROVIDER_TIMEOUT_MS, "provider ready");
  } catch {
    return false;
  }
}

async function submit(deps: AdvanceDeps, job: ClaimedJob, provider: AISongProvider): Promise<string> {
  const gate = await deps.db.beginSubmission(job.id, job.claim);
  if (gate === "stop") return "gate_stop";
  if (gate !== "go") {
    // The gate has finished the job itself (failed / unavailable or canceled).
    await cleanUp(deps, job, "failed");
    return `gate_${gate}`;
  }
  const attempts = job.submit_attempts + 1;
  const key = sourceKey(job.id, job.source.format);
  const request: AISongRequest = {
    jobId: job.id,
    source: {
      format: job.source.format,
      contentType: job.source.content_type,
      bytes: job.source.bytes,
      seconds: job.source.seconds,
      read: () => deps.storage.read(key, job.source.bytes),
      url: (seconds: number) => deps.storage.presignGet(key, Math.max(1, Math.min(seconds, SOURCE_LINK_SECONDS))),
    },
    stylePrompt: job.style_prompt ?? "",
    instrumental: job.instrumental,
    callbackUrl: null,
    signal: AbortSignal.timeout(submitTimeoutFor(provider)),
    attempt: attempts,
  };

  let outcome;
  try {
    // The adapter passes `signal` to every request it makes, so a call that runs out of time is
    // cut off at the provider's end too; the race is only a backstop for an adapter that does not.
    outcome = await withTimeout(provider.submit(request, job.provider_state),
      submitTimeoutFor(provider) + ABORT_GRACE_MS, "provider submit");
  } catch {
    // Unknown: the provider may have started a job. The stamp stays, so submit is never repeated.
    await deps.db.release(job.id, job.claim, 20, "unknown");
    return "submit_unknown";
  }

  switch (outcome.kind) {
    case "accepted":
      await deps.db.recordSubmission(job.id, job.claim, outcome.providerJobId, 10);
      return "accepted";
    case "rejected":
      await finish(deps, job, "failed", "rejected");
      return "rejected";
    case "not_accepted":
      if (outcome.reason === "no_credit" && provider.name === "suno") {
        await deps.db.pause("no_credit");
        deps.log({ event: "ai_song.provider_no_credit", job: job.id, provider: provider.name });
        await finish(deps, job, "failed", "provider_error", true);
        return "no_credit";
      }
      if (outcome.reason === "quota") {
        // The provider's own daily quota: the same answer as our daily cap, uncharged.
        await finish(deps, job, "failed", "daily_cap", true);
        return "provider_quota";
      }
      if (outcome.reason === "unavailable") {
        // The provider sign-in is gone or the plan refuses: nothing was started, uncharged.
        deps.log({ event: "ai_song.provider_unavailable", job: job.id, provider: provider.name });
        await finish(deps, job, "failed", "unavailable", true);
        return "provider_unavailable";
      }
      if (attempts >= MAX_NOT_ACCEPTED) {
        await finish(deps, job, "failed", "provider_error", true);
        return "not_accepted_final";
      }
      await deps.db.release(job.id, job.claim, Math.max(outcome.retryAfterSeconds ?? 0, 30 * attempts), "not_accepted");
      return "not_accepted";
    case "continue": {
      // Nothing costly has started: a state the database cannot keep ends the job as such, instead
      // of leaving the stamp to be read as an unknown submit (which would count as a try).
      const size = providerStateBytes(outcome.state);
      if (size === null || size > PROVIDER_STATE_MAX_BYTES) {
        deps.log({ event: "ai_song.provider_state_refused", job: job.id, provider: provider.name });
        await finish(deps, job, "failed", "provider_error", true);
        return "continue_state_refused";
      }
      try {
        await deps.db.release(job.id, job.claim, Math.min(60, Math.max(1, Math.round(outcome.delaySeconds))),
          "continue", outcome.state);
      } catch (error) {
        if (!(error instanceof AISongError && error.code === "BAD_REQUEST")) throw error;
        deps.log({ event: "ai_song.provider_state_refused", job: job.id, provider: provider.name });
        await finish(deps, job, "failed", "provider_error", true);
        return "continue_state_refused";
      }
      return "continue";
    }
    default:
      await deps.db.release(job.id, job.claim, 20, "unknown");
      return "submit_unknown";
  }
}

/** An earlier submit's outcome is unknown. Never call submit again for this job. */
async function recover(deps: AdvanceDeps, job: ClaimedJob, provider: AISongProvider): Promise<string> {
  let found: RecoverOutcome;
  try {
    found = await withTimeout(provider.recover(job.id, {
      state: job.provider_state, attempt: Math.max(1, job.submit_attempts), stylePrompt: job.style_prompt ?? "",
      instrumental: job.instrumental,
    }), PROVIDER_TIMEOUT_MS, "provider recover");
  } catch {
    if ((job.submit_age_seconds ?? 0) > RECOVER_GIVE_UP_SECONDS) {
      await finish(deps, job, "failed", "provider_error");
      return "recover_gave_up";
    }
    await deps.db.release(job.id, job.claim, 30, "unknown");
    return "recover_unknown";
  }
  if (found && "providerJobId" in found) {
    await deps.db.recordSubmission(job.id, job.claim, found.providerJobId, 10);
    return "recovered";
  }
  if (found?.nothingStarted) {
    // Nothing costly started: the try counts like a refusal (the stamp is cleared, so it holds no
    // place in the day cap and is not a breaker failure), and submit may run again.
    if (job.submit_attempts >= MAX_NOT_ACCEPTED) {
      await finish(deps, job, "failed", "provider_error", true);
      return "recover_nothing_final";
    }
    await deps.db.release(job.id, job.claim, 30 * Math.max(1, job.submit_attempts), "not_accepted");
    return "recover_nothing";
  }
  await finish(deps, job, "failed", "provider_error");
  return "recover_none";
}

async function poll(deps: AdvanceDeps, job: ClaimedJob, provider: AISongProvider, providerJobId: string): Promise<string> {
  const anyStored = job.results.some((r) => r.stored);
  let outcome;
  try {
    outcome = await withTimeout(provider.poll(providerJobId), PROVIDER_TIMEOUT_MS, "provider poll");
  } catch {
    outcome = { kind: "pending" as const };
  }
  if (outcome.kind === "pending") {
    await deps.db.release(job.id, job.claim, (job.submit_age_seconds ?? 0) < 120 ? 10 : 20, "wait");
    return "pending";
  }
  if (outcome.kind === "failed" || outcome.results.length === 0) {
    if (anyStored) {
      await finish(deps, job, "ready", null);
      return "ready_partial";
    }
    const failure = outcome.kind === "failed" && outcome.reason === "rejected" ? "rejected" : "provider_error";
    await finish(deps, job, "failed", failure);
    return failure;
  }

  const considered = outcome.results.slice(0, MAX_VERSIONS);
  const storedIds = new Set(job.results.filter((r) => r.stored).map((r) => r.id));
  const next = considered.find((r) => !storedIds.has(r.id));
  if (!next) {
    await finish(deps, job, "ready", null);
    return "ready";
  }

  let key: string | null = null;
  try {
    if (next.embed) return await publish(deps, job, provider, providerJobId, next, next.embed);
    const n = await deps.db.reserveResult(job.id, job.claim, next.id);
    if (n === null) throw new Error("no version slot");
    const bytes = await withTimeout(
      provider.fetchResult(providerJobId, next.id, { maxBytes: RESULT_MAX_BYTES, timeoutMs: DOWNLOAD_TIMEOUT_MS }),
      DOWNLOAD_TIMEOUT_MS + 1_000, "provider download");
    if (bytes.byteLength === 0 || bytes.byteLength > RESULT_MAX_BYTES) throw new Error("result size");
    const type = sniffAudio(bytes);
    if (!type) throw new Error("result type");
    key = versionKey(job.id, n, type.ext);
    let size = bytes.byteLength;
    const put = await deps.storage.put(key, bytes, type.contentType);
    if (put === "exists") {
      // An earlier attempt already stored this version (write-once key).
      const info = await deps.storage.head(key);
      if (!info) throw new Error("stored version missing");
      size = info.bytes;
    }
    const seconds = next.seconds ?? (type.ext === "wav" ? readWav(bytes)?.seconds ?? null : null);
    const recorded = await deps.db.recordResult(job.id, job.claim, n, type.contentType, size, seconds);
    if (!recorded) {
      // The job was deleted, finished or timed out meanwhile: the object must not stay.
      await deps.storage.deleteKeys([key]).catch(() => {});
      return "copy_discarded";
    }
    await deps.db.release(job.id, job.claim, 0, "wait");
    return "copied";
  } catch (error) {
    // An object written before the failure stays under its write-once key: the next attempt
    // finds it (412) and records it, or the job's end removes the whole prefix.
    deps.log({ event: "ai_song.copy_failed", job: job.id, provider: job.provider, step: errorKind(error) });
    if (job.copy_failures + 1 >= MAX_COPY_FAILURES) {
      if (anyStored) await finish(deps, job, "ready", null);
      else await finish(deps, job, "failed", "provider_error");
      return "copy_gave_up";
    }
    await deps.db.release(job.id, job.claim, 15, "copy_failed");
    return "copy_failed";
  }
}

/** An embed result (15.10): made playable at the provider, then recorded with its metadata. Nothing
 *  is downloaded. A failure throws into the copy-failure path of `poll`. */
async function publish(deps: AdvanceDeps, job: ClaimedJob, provider: AISongProvider, providerJobId: string,
                       result: ProviderResult, embed: EmbedMeta): Promise<string> {
  const n = await deps.db.reserveResult(job.id, job.claim, result.id, "embed");
  if (n === null) throw new Error("no version slot");
  const published = provider.publishResult
    ? await withTimeout(provider.publishResult(providerJobId, result), PROVIDER_TIMEOUT_MS, "provider publish")
    : { kind: "published" as const };
  if (published.kind === "pending") {
    await deps.db.release(job.id, job.claim, Math.min(3600, Math.max(1, Math.round(published.retryAfterSeconds))), "wait");
    return "publish_pending";
  }
  const recorded = await deps.db.recordEmbedResult(job.id, job.claim, n, result.seconds, embed);
  if (!recorded) {
    // The job was deleted, finished or timed out meanwhile: the song must not stay public. SQL has
    // queued its unpublish (retried until it works); try it now.
    await unpublishDue(deps, job.id).catch((error) => {
      deps.log({ event: "ai_song.unpublish_failed", job: job.id, step: errorKind(error) });
    });
    return "publish_discarded";
  }
  await deps.db.release(job.id, job.claim, 0, "wait");
  return "published";
}

async function finish(deps: AdvanceDeps, job: ClaimedJob, status: "ready" | "failed", failure: string | null,
                      nothingStarted = false): Promise<boolean> {
  const done = await deps.db.finish(job.id, job.claim, status, failure, nothingStarted);
  if (done) {
    deps.log({ event: "ai_song.finished", job: job.id, status, failure, provider: job.provider });
    await cleanUp(deps, job, status);
  }
  return done;
}

/** After a job ended: a ready job loses its source, a failed one everything. Repeated by the sweep. */
async function cleanUp(deps: AdvanceDeps, job: ClaimedJob, status: "ready" | "failed") {
  try {
    if (status === "ready") {
      await deps.storage.deleteKeys([sourceKey(job.id, job.source.format)]);
      await deps.db.swept([job.id], "source");
    } else {
      await deps.storage.deletePrefix(jobPrefix(job.id));
      await deps.db.swept([job.id], "all");
    }
  } catch (error) {
    deps.log({ event: "ai_song.cleanup_failed", job: job.id, step: errorKind(error) });
  }
}

// ------------------------------------------------------------------ the worker (6.3)

/** Advances one due job at a time until nothing is due or the time is up, then sweeps storage. */
export async function runWorker(deps: AdvanceDeps, budgetMs = 40_000): Promise<{ steps: number; swept: number }> {
  const deadline = deps.now() + budgetMs;
  let steps = 0;
  while (deps.now() < deadline) {
    const result = await advance(deps, null);
    if (!result.job) break;
    steps++;
  }
  await unpublishDue(deps, null).catch((error) => {
    deps.log({ event: "ai_song.unpublish_failed", step: errorKind(error) });
  });
  const swept = await sweep(deps).catch((error) => {
    deps.log({ event: "ai_song.sweep_failed", step: errorKind(error) });
    return 0;
  });
  return { steps, swept };
}

/** Makes deleted and reported embed songs private again at their provider (15.10): the queue of
 *  `ai_song_unpublish`, best effort, retried with backoff by SQL. */
export async function unpublishDue(deps: AdvanceDeps, jobId: string | null, limit = 10): Promise<number> {
  const due = await deps.db.unpublishClaim(jobId, limit);
  let done = 0;
  for (const item of due) {
    const provider = deps.provider(item.provider);
    let ok = false;
    let error: string | null = null;
    try {
      if (!provider) throw new Error("no provider");
      if (provider.unpublish) {
        await withTimeout(provider.unpublish(item.clip_id), PROVIDER_TIMEOUT_MS, "provider unpublish");
      }
      ok = true;
      done++;
    } catch (e) {
      error = (e instanceof ProviderCallError ? e.code : errorKind(e)).slice(0, 60);
    }
    await deps.db.unpublishDone(item.provider, item.clip_id, ok, error);
    deps.log({ event: "ai_song.unpublish", provider: item.provider, status: ok ? "done" : "retry", step: item.reason });
  }
  return done;
}

/** Deletes what `ai_song_sweep` lists and reports it back; a deletion is final only once SQL accepts it. */
export async function sweep(deps: AdvanceDeps, limit = 50): Promise<number> {
  const due = await deps.db.sweep(limit);
  const sources: string[] = [];
  for (const item of due.sources) {
    try {
      await deps.storage.deleteKeys([item.key]);
      sources.push(item.job);
    } catch (error) {
      deps.log({ event: "ai_song.sweep_delete_failed", job: item.job, step: errorKind(error) });
    }
  }
  const all: string[] = [];
  for (const item of due.prefixes) {
    try {
      await deps.storage.deletePrefix(item.prefix);
      all.push(item.job);
    } catch (error) {
      deps.log({ event: "ai_song.sweep_delete_failed", job: item.job, step: errorKind(error) });
    }
  }
  if (sources.length) await deps.db.swept(sources, "source");
  if (all.length) await deps.db.swept(all, "all");
  return sources.length + all.length;
}

/**
 * The scheduler's call (5.8). Only a POST with `x-ai-song-worker-secret` equal to the function
 * secret is served; without the secret configured nothing runs.
 */
export async function handleWorkerRequest(req: Request, secret: string | undefined,
                                          run: () => Promise<unknown>): Promise<Response> {
  const json = (body: unknown, status: number) =>
    new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
  if (!secret) return json({ error: "not configured" }, 503);
  if (req.method !== "POST") return json({ error: "POST only" }, 405);
  if (!sameSecret(req.headers.get("x-ai-song-worker-secret") ?? "", secret)) return json({ error: "unauthorized" }, 401);
  await req.body?.cancel().catch(() => {});
  const result = await run();
  return json(result ?? {}, 200);
}
