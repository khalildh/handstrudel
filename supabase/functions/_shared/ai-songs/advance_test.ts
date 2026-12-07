import assert from "node:assert/strict";
import {
  advance, type AdvanceDeps, type GateAnswer, handleWorkerRequest, MAX_SUBMIT_TIMEOUT_MS, MIN_SUBMIT_TIMEOUT_MS,
  PROVIDER_TIMEOUT_MS, providerStateBytes, runWorker, submitTimeoutFor, sweep, type UnpublishItem, unpublishDue,
  type WorkerDb,
} from "./advance.ts";
import { FAKE_EMBED_CLIPS, fakeProvider, sineWav } from "./provider-fake.ts";
import { sunoProvider } from "./provider-suno.ts";
import { apiKeyAuth } from "./suno-auth.ts";
import {
  Clock, fakeSunoServer, MemoryStorage, type ProviderScript, scriptedProvider, SUNO_SONGS_PLAYLIST, SUNO_TEST_TOKEN,
  SUNO_UPLOAD_HOST, SUNO_UPLOADS_PLAYLIST,
} from "./test-support.ts";
import { type AISongProvider, AISongError, type ClaimedJob, type LogEvent } from "./types.ts";

const JOB = "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11";
const CLAIM = "2026-12-10T18:04:05.123456Z";
const SOURCE = `ai-songs/${JOB}/source.wav`;
const MP3 = new Uint8Array([0x49, 0x44, 0x33, 4, 0, 0, 0, 0, 0, 0, 1, 2, 3]);

function claimed(overrides: Partial<ClaimedJob> = {}): ClaimedJob {
  return {
    id: JOB, user_id: "11111111-2222-4333-8444-555555555555", status: "queued", provider: "suno",
    provider_job_id: null, provider_state: null, style_prompt: "secret prompt words", instrumental: true,
    source: { format: "wav", content_type: "audio/wav", bytes: 2048, seconds: 10 },
    submit_started: false, submit_age_seconds: null, submit_attempts: 0, copy_failures: 0, checks: 1,
    results: [], claim: CLAIM, ...overrides,
  };
}

type Db = WorkerDb & {
  calls: string[]; gate: GateAnswer; finishAnswer: boolean; recordAnswer: boolean; slot: (id: string) => number | null;
  unpublishQueue: UnpublishItem[];
};

function memoryDb(job: ClaimedJob | null): Db {
  const calls: string[] = [];
  let pending = job;
  const db: Db = {
    calls,
    gate: "go",
    finishAnswer: true,
    recordAnswer: true,
    slot: (id) => (id === "a" ? 1 : id === "b" ? 2 : id === "c" ? 3 : id === "d" ? 4 : null),
    async claim(jobId) {
      calls.push(`claim ${jobId}`);
      const out = pending && (jobId === null || jobId === pending.id) ? pending : null;
      pending = null;
      return out;
    },
    async beginSubmission(id, claim) {
      calls.push(`gate ${claim}`);
      return db.gate;
    },
    async recordSubmission(id, claim, providerJobId, delay) {
      calls.push(`recordSubmission ${providerJobId} ${delay}`);
      return true;
    },
    async release(id, claim, delay, outcome, state) {
      calls.push(`release ${delay} ${outcome}${state ? ` ${JSON.stringify(state)}` : ""}`);
      return true;
    },
    async reserveResult(id, claim, resultId, playback) {
      calls.push(`reserveResult ${resultId}${playback === "embed" ? " embed" : ""}`);
      return db.slot(resultId);
    },
    async recordResult(id, claim, n, contentType, bytes, seconds) {
      calls.push(`recordResult ${n} ${contentType} ${bytes} ${seconds}`);
      return db.recordAnswer;
    },
    async finish(id, claim, status, failure, nothingStarted) {
      calls.push(`finish ${status} ${failure}${nothingStarted ? " nothing_started" : ""}`);
      return db.finishAnswer;
    },
    async pause(reason) {
      calls.push(`pause ${reason}`);
    },
    async sweep() {
      calls.push("sweep");
      return { sources: [], prefixes: [] };
    },
    async swept(ids, what) {
      calls.push(`swept ${what} ${ids.join(",")}`);
    },
    async recordEmbedResult(id, claim, n, seconds, embed) {
      calls.push(`recordEmbedResult ${n} ${seconds} ${JSON.stringify(embed)}`);
      return db.recordAnswer;
    },
    async unpublishClaim(jobId, limit) {
      calls.push(`unpublishClaim ${jobId} ${limit}`);
      const out = db.unpublishQueue;
      db.unpublishQueue = [];
      return out;
    },
    async unpublishDone(provider, clipId, ok, error) {
      calls.push(`unpublishDone ${provider} ${clipId} ${ok} ${error}`);
    },
    unpublishQueue: [],
  };
  return db;
}

function setup(job: ClaimedJob | null, script: ProviderScript | AISongProvider | null = {}) {
  const db = memoryDb(job);
  const storage = new MemoryStorage();
  storage.upload(SOURCE, new Uint8Array(2048), "audio/wav");
  const clock = new Clock();
  const logs: LogEvent[] = [];
  const provider = script === null ? null
    : "name" in script && "poll" in script && "fetchResult" in script ? script as AISongProvider
    : scriptedProvider(job?.provider ?? "suno", script as ProviderScript);
  const deps: AdvanceDeps = { db, storage, provider: () => provider, log: (e) => logs.push(e), now: clock.now };
  return { db, storage, clock, logs, deps, provider: provider as (AISongProvider & { calls?: string[] }) | null };
}

const noLeaks = (logs: LogEvent[]) => {
  const text = JSON.stringify(logs);
  for (const secret of ["secret prompt words", "https://", "step\":1", "token"]) assert.ok(!text.includes(secret), secret);
};

// ------------------------------------------------------------------ queued, not yet sent

Deno.test("advance: nothing due does nothing", async () => {
  const { deps, db } = setup(null);
  assert.deepEqual(await advance(deps, null), { job: null, step: "nothing_due" });
  assert.deepEqual(db.calls, ["claim null"]);
});

Deno.test("advance: no provider or not ready fails the job as unavailable, with nothing started", async () => {
  for (const script of [null, { readyValue: false }]) {
    const { deps, db, storage } = setup(claimed(), script);
    assert.equal((await advance(deps, JOB)).step, "unavailable");
    assert.deepEqual(db.calls, [`claim ${JOB}`, "finish failed unavailable nothing_started", `swept all ${JOB}`]);
    assert.equal(storage.objects.size, 0, "a failed job's prefix is deleted");
  }
});

Deno.test("advance: nothing is sent unless the gate says go", async () => {
  for (const gate of ["stop", "unavailable", "canceled"] as const) {
    const submitted: string[] = [];
    const { deps, db } = setup(claimed(), { calls: submitted, submit: async () => ({ kind: "accepted", providerJobId: "p1" }) });
    db.gate = gate;
    await advance(deps, JOB);
    assert.deepEqual(submitted, [], gate);
    assert.equal(db.calls[1], `gate ${CLAIM}`, "the claim passes back as the exact string");
  }
});

Deno.test("advance: accepted records the provider's job and checks again in 10 s", async () => {
  let seen: unknown = null;
  const { deps, db, logs } = setup(claimed(), {
    submit: async (request, state) => {
      seen = { jobId: request.jobId, prompt: request.stylePrompt, instrumental: request.instrumental,
               callback: request.callbackUrl, state, bytes: (await request.source.read()).byteLength };
      return { kind: "accepted", providerJobId: "p-123" };
    },
  });
  assert.equal((await advance(deps, JOB)).step, "accepted");
  assert.deepEqual(seen, { jobId: JOB, prompt: "secret prompt words", instrumental: true, callback: null, state: null, bytes: 2048 });
  assert.deepEqual(db.calls, [`claim ${JOB}`, `gate ${CLAIM}`, "recordSubmission p-123 10"]);
  noLeaks(logs);
});

Deno.test("advance: the source link a provider may fetch names only the job and is short-lived", async () => {
  let link = "";
  const { deps } = setup(claimed(), {
    submit: async (request) => {
      link = await request.source.url(24 * 3600);
      return { kind: "accepted", providerJobId: "p" };
    },
  });
  await advance(deps, JOB);
  assert.match(link, new RegExp(`/ai-songs/${JOB}/source\\.wav\\?X-Amz-Expires=900&`));
  assert.ok(!link.includes("11111111-2222"));
});

Deno.test("advance: rejected fails the job; the attempt counted", async () => {
  const { deps, db } = setup(claimed(), { submit: async () => ({ kind: "rejected" }) });
  assert.equal((await advance(deps, JOB)).step, "rejected");
  assert.deepEqual(db.calls.slice(2), ["finish failed rejected", `swept all ${JOB}`]);
});

Deno.test("advance: not_accepted retries with back-off, and fails with nothing started on the third", async () => {
  let r = setup(claimed({ submit_attempts: 0 }), { submit: async () => ({ kind: "not_accepted" }) });
  assert.equal((await advance(r.deps, JOB)).step, "not_accepted");
  assert.deepEqual(r.db.calls.slice(2), ["release 30 not_accepted"]);
  r = setup(claimed({ submit_attempts: 1 }), { submit: async () => ({ kind: "not_accepted", retryAfterSeconds: 120 }) });
  await advance(r.deps, JOB);
  assert.deepEqual(r.db.calls.slice(2), ["release 120 not_accepted"]);
  r = setup(claimed({ submit_attempts: 2 }), { submit: async () => ({ kind: "not_accepted" }) });
  assert.equal((await advance(r.deps, JOB)).step, "not_accepted_final");
  assert.deepEqual(r.db.calls.slice(2), ["finish failed provider_error nothing_started", `swept all ${JOB}`]);
});

Deno.test("advance: no_credit pauses the feature for Suno, not for the fake", async () => {
  const suno = setup(claimed(), { submit: async () => ({ kind: "not_accepted", reason: "no_credit" }) });
  assert.equal((await advance(suno.deps, JOB)).step, "no_credit");
  assert.deepEqual(suno.db.calls.slice(2), ["pause no_credit", "finish failed provider_error nothing_started", `swept all ${JOB}`]);
  assert.ok(suno.logs.some((l) => l.event === "ai_song.provider_no_credit"));
  const fake = setup(claimed({ provider: "fake" }), { submit: async () => ({ kind: "not_accepted", reason: "no_credit" }) });
  await advance(fake.deps, JOB);
  assert.ok(!fake.db.calls.some((c) => c.startsWith("pause")));
  assert.deepEqual(fake.db.calls.slice(2), ["release 30 not_accepted"]);
});

Deno.test("advance: continue carries state, delay clamped to 1..60 s", async () => {
  const r = setup(claimed({ provider_state: { step: 1 } }), {
    submit: async (_req, state) => ({ kind: "continue", state: { step: (state?.step as number) + 1 }, delaySeconds: 500 }),
  });
  assert.equal((await advance(r.deps, JOB)).step, "continue");
  assert.deepEqual(r.db.calls.slice(2), ['release 60 continue {"step":2}']);
  assert.deepEqual(r.provider?.calls, [`submit ${JOB} {"step":1}`]);
  noLeaks(r.logs);
  const quick = setup(claimed(), { submit: async () => ({ kind: "continue", state: {}, delaySeconds: 0 }) });
  await advance(quick.deps, JOB);
  assert.deepEqual(quick.db.calls.slice(2), ["release 1 continue {}"]);
});

Deno.test("advance: a continue state the database cannot keep ends the job with nothing started, not as unknown", async () => {
  // Over 2 048 bytes of jsonb text (Postgres prints ", " and ": ", so JSON.stringify alone undercounts).
  const items = Array.from({ length: 1_000 }, (_, i) => i % 10);
  assert.ok(JSON.stringify({ items }).length <= 2_048);
  assert.ok((providerStateBytes({ items }) ?? 0) > 2_048);
  for (const state of [{ blob: "x".repeat(2_100) }, { items }, { nul: "a\u0000b" }]) {
    const r = setup(claimed(), { submit: async () => ({ kind: "continue", state, delaySeconds: 5 }) });
    assert.equal((await advance(r.deps, JOB)).step, "continue_state_refused");
    assert.deepEqual(r.db.calls.slice(2), ["finish failed provider_error nothing_started", `swept all ${JOB}`]);
    noLeaks(r.logs);
  }
  // The database's own refusal (its count of the bytes can differ) is handled the same way.
  const r = setup(claimed(), { submit: async () => ({ kind: "continue", state: { n: 1 }, delaySeconds: 5 }) });
  r.db.release = async () => {
    throw new AISongError("BAD_REQUEST");
  };
  assert.equal((await advance(r.deps, JOB)).step, "continue_state_refused");
  assert.deepEqual(r.db.calls.slice(2), ["finish failed provider_error nothing_started", `swept all ${JOB}`]);
  // Any other database error is a step error: the claim goes stale and the step runs again.
  const other = setup(claimed(), { submit: async () => ({ kind: "continue", state: { n: 1 }, delaySeconds: 5 }) });
  other.db.release = async () => {
    throw new Error("connection reset");
  };
  assert.equal((await advance(other.deps, JOB)).step, "error");
  assert.ok(!other.db.calls.some((c) => c.startsWith("finish")));
});

Deno.test("advance: providerStateBytes counts jsonb text and refuses what jsonb cannot hold", () => {
  assert.equal(providerStateBytes({ a: 1, b: [1, 2] }), '{"a": 1, "b": [1, 2]}'.length);
  assert.equal(providerStateBytes({}), 2);
  assert.equal(providerStateBytes({ s: "é" }), '{"s": "é"}'.length + 1);
  for (const bad of [null, [], "x", 1, { s: "\u0000" }]) assert.equal(providerStateBytes(bad), null, JSON.stringify(bad));
  const loop: Record<string, unknown> = {};
  loop.self = loop;
  assert.equal(providerStateBytes(loop), null);
});

Deno.test("advance: the submit limit is the adapter's own, within bounds, and its signal aborts the call", async () => {
  const p = (submitTimeoutMs?: number) => scriptedProvider("suno", { submitTimeoutMs });
  assert.equal(submitTimeoutFor(p()), PROVIDER_TIMEOUT_MS);
  assert.equal(submitTimeoutFor(p(45_000)), 45_000);
  assert.equal(submitTimeoutFor(p(10 * 60_000)), MAX_SUBMIT_TIMEOUT_MS);
  assert.equal(submitTimeoutFor(p(0)), MIN_SUBMIT_TIMEOUT_MS);
  assert.equal(submitTimeoutFor(p(Number.NaN)), PROVIDER_TIMEOUT_MS);

  let aborted = false;
  const started = Date.now();
  const r = setup(claimed(), {
    submitTimeoutMs: 1,
    submit: (request) => new Promise((_, reject) => {
      assert.equal(request.signal.aborted, false);
      request.signal.addEventListener("abort", () => {
        aborted = true;
        reject(new Error("aborted"));
      });
    }),
  });
  assert.equal((await advance(r.deps, JOB)).step, "submit_unknown");
  assert.ok(aborted, "the adapter's request was aborted");
  assert.ok(Date.now() - started < MIN_SUBMIT_TIMEOUT_MS + 900, "by the signal, before the backstop");
  assert.deepEqual(r.db.calls.slice(2), ["release 20 unknown"]);
});

Deno.test("advance: a submit that throws is unknown: the stamp stays and submit is never repeated", async () => {
  const calls: string[] = [];
  const r = setup(claimed(), { calls, submit: async () => { throw new Error("socket hang up https://x"); } });
  assert.equal((await advance(r.deps, JOB)).step, "submit_unknown");
  assert.deepEqual(r.db.calls.slice(2), ["release 20 unknown"]);
  noLeaks(r.logs);

  // The next step sees submit_started and only asks recover.
  const next = setup(claimed({ submit_started: true, submit_attempts: 1, submit_age_seconds: 20 }),
    { calls, submit: async () => ({ kind: "accepted", providerJobId: "p" }), recover: async () => null });
  assert.equal((await advance(next.deps, JOB)).step, "recover_none");
  assert.deepEqual(calls.filter((c) => c.startsWith("submit")).length, 1, "submit only once");
  assert.deepEqual(next.db.calls.slice(1), ["finish failed provider_error", `swept all ${JOB}`]);
});

Deno.test("advance: recover finds the provider's job, or retries and gives up after five minutes", async () => {
  let r = setup(claimed({ submit_started: true, submit_age_seconds: 30 }), { recover: async () => ({ providerJobId: "p-9" }) });
  assert.equal((await advance(r.deps, JOB)).step, "recovered");
  assert.deepEqual(r.db.calls.slice(1), ["recordSubmission p-9 10"]);
  r = setup(claimed({ submit_started: true, submit_age_seconds: 60 }), { recover: async () => { throw new Error("down"); } });
  assert.equal((await advance(r.deps, JOB)).step, "recover_unknown");
  assert.deepEqual(r.db.calls.slice(1), ["release 30 unknown"]);
  r = setup(claimed({ submit_started: true, submit_age_seconds: 301 }), { recover: async () => { throw new Error("down"); } });
  assert.equal((await advance(r.deps, JOB)).step, "recover_gave_up");
  assert.deepEqual(r.db.calls.slice(1), ["finish failed provider_error", `swept all ${JOB}`]);
});

// ------------------------------------------------------------------ generating

const generating = (overrides: Partial<ClaimedJob> = {}) =>
  claimed({ status: "generating", provider_job_id: "p-1", submit_started: true, submit_attempts: 1, submit_age_seconds: 30, ...overrides });

Deno.test("advance: pending or a poll error checks again in 10 s, then 20 s after two minutes", async () => {
  let r = setup(generating(), { poll: async () => ({ kind: "pending" }) });
  assert.equal((await advance(r.deps, JOB)).step, "pending");
  assert.deepEqual(r.db.calls.slice(1), ["release 10 wait"]);
  r = setup(generating({ submit_age_seconds: 200 }), { poll: async () => { throw new Error("502"); } });
  await advance(r.deps, JOB);
  assert.deepEqual(r.db.calls.slice(1), ["release 20 wait"]);
});

Deno.test("advance: a provider failure fails the job, unless a version is already stored", async () => {
  let r = setup(generating(), { poll: async () => ({ kind: "failed", reason: "rejected" }) });
  assert.equal((await advance(r.deps, JOB)).step, "rejected");
  assert.deepEqual(r.db.calls.slice(1), ["finish failed rejected", `swept all ${JOB}`]);
  r = setup(generating(), { poll: async () => ({ kind: "failed", reason: "error" }) });
  await advance(r.deps, JOB);
  assert.equal(r.db.calls[1], "finish failed provider_error");
  r = setup(generating(), { poll: async () => ({ kind: "succeeded", results: [] }) });
  await advance(r.deps, JOB);
  assert.equal(r.db.calls[1], "finish failed provider_error");
  r = setup(generating({ results: [{ n: 1, id: "a", stored: true }] }), { poll: async () => ({ kind: "failed", reason: "error" }) });
  assert.equal((await advance(r.deps, JOB)).step, "ready_partial");
  assert.deepEqual(r.db.calls.slice(1), ["finish ready null", `swept source ${JOB}`]);
  assert.ok(!r.storage.objects.has(SOURCE), "a ready job's source is deleted");
});

Deno.test("advance: copies one result per step, by result id, in any order on later polls", async () => {
  const fetched: string[] = [];
  const script = (order: string[]): ProviderScript => ({
    poll: async () => ({ kind: "succeeded", results: order.map((id) => ({ id, seconds: id === "a" ? 30.5 : null })) }),
    fetchResult: async (_p, id) => {
      fetched.push(id);
      return id === "a" ? MP3 : sineWav(440, 2, 22_050);
    },
  });
  let r = setup(generating(), script(["a", "b"]));
  assert.equal((await advance(r.deps, JOB)).step, "copied");
  assert.deepEqual(r.db.calls.slice(1), ["reserveResult a", `recordResult 1 audio/mpeg ${MP3.byteLength} 30.5`, "release 0 wait"]);
  assert.equal(r.storage.objects.get(`ai-songs/${JOB}/v1.mp3`)?.contentType, "audio/mpeg");
  assert.deepEqual(r.storage.objects.get(`ai-songs/${JOB}/v1.mp3`)?.bytes, MP3, "stored exactly as received");

  // The provider lists them the other way round now: b is next, a is not copied twice.
  r = setup(generating({ results: [{ n: 1, id: "a", stored: true }] }), script(["b", "a"]));
  await advance(r.deps, JOB);
  assert.deepEqual(r.db.calls.slice(1, 3), ["reserveResult b", `recordResult 2 audio/wav ${44 + 2 * 22_050 * 2} 2`]);
  assert.ok(r.storage.objects.has(`ai-songs/${JOB}/v2.wav`));

  r = setup(generating({ results: [{ n: 1, id: "a", stored: true }, { n: 2, id: "b", stored: true }] }), script(["b", "a"]));
  assert.equal((await advance(r.deps, JOB)).step, "ready");
  assert.deepEqual(r.db.calls.slice(1), ["finish ready null", `swept source ${JOB}`]);
  assert.deepEqual(fetched, ["a", "b"]);
});

Deno.test("advance: only the first four results are considered", async () => {
  const results = ["a", "b", "c", "d", "e"].map((id) => ({ n: 0, id, stored: true }));
  const r = setup(generating({ results: results.slice(0, 4).map((x, i) => ({ ...x, n: i + 1 })) }), {
    poll: async () => ({ kind: "succeeded", results: results.map((x) => ({ id: x.id, seconds: null })) }),
  });
  assert.equal((await advance(r.deps, JOB)).step, "ready");
});

Deno.test("advance: an object already stored by an earlier attempt (412) is recorded with its size", async () => {
  const r = setup(generating(), {
    poll: async () => ({ kind: "succeeded", results: [{ id: "a", seconds: null }] }),
    fetchResult: async () => MP3,
  });
  r.storage.upload(`ai-songs/${JOB}/v1.mp3`, new Uint8Array(5000), "audio/mpeg");
  await advance(r.deps, JOB);
  assert.equal(r.db.calls[2], "recordResult 1 audio/mpeg 5000 null");
});

Deno.test("advance: a copy failure is retried, then the job ends ready with what it has, or failed", async () => {
  const bad = (bytes: Uint8Array): ProviderScript => ({
    poll: async () => ({ kind: "succeeded", results: [{ id: "a", seconds: null }, { id: "b", seconds: null }] }),
    fetchResult: async () => bytes,
  });
  const html = new TextEncoder().encode("<html>not audio</html>");
  let r = setup(generating(), bad(html));
  assert.equal((await advance(r.deps, JOB)).step, "copy_failed");
  assert.deepEqual(r.db.calls.slice(1), ["reserveResult a", "release 15 copy_failed"]);
  assert.equal(r.storage.objects.size, 1, "nothing but the source");
  r = setup(generating(), bad(new Uint8Array(0)));
  assert.equal((await advance(r.deps, JOB)).step, "copy_failed");
  r = setup(generating({ copy_failures: 4, results: [{ n: 1, id: "a", stored: true }] }), bad(html));
  assert.equal((await advance(r.deps, JOB)).step, "copy_gave_up");
  assert.ok(r.db.calls.includes("finish ready null"));
  r = setup(generating({ copy_failures: 4 }), bad(html));
  await advance(r.deps, JOB);
  assert.ok(r.db.calls.includes("finish failed provider_error"));
  // A storage error counts the same way.
  r = setup(generating(), bad(MP3));
  r.storage.fail.put = true;
  assert.equal((await advance(r.deps, JOB)).step, "copy_failed");
  // No slot left.
  r = setup(generating(), bad(MP3));
  r.db.slot = () => null;
  assert.equal((await advance(r.deps, JOB)).step, "copy_failed");
});

Deno.test("advance: a result over 25 MiB is refused", async () => {
  let limits: unknown = null;
  const r = setup(generating(), {
    poll: async () => ({ kind: "succeeded", results: [{ id: "a", seconds: null }] }),
    fetchResult: async (_p, _id, l) => {
      limits = l;
      return new Uint8Array(26_214_401);
    },
  });
  assert.equal((await advance(r.deps, JOB)).step, "copy_failed");
  assert.deepEqual(limits, { maxBytes: 26_214_400, timeoutMs: 45_000 });
});

Deno.test("advance: a write refused after deletion removes the object", async () => {
  const r = setup(generating(), {
    poll: async () => ({ kind: "succeeded", results: [{ id: "a", seconds: null }] }),
    fetchResult: async () => MP3,
  });
  r.db.recordAnswer = false;
  assert.equal((await advance(r.deps, JOB)).step, "copy_discarded");
  assert.ok(!r.storage.objects.has(`ai-songs/${JOB}/v1.mp3`));
  assert.ok(!r.db.calls.some((c) => c.startsWith("release")));
});

Deno.test("advance: a finish that changed nothing does not clean up", async () => {
  const r = setup(generating(), { poll: async () => ({ kind: "failed", reason: "error" }) });
  r.db.finishAnswer = false;
  await advance(r.deps, JOB);
  assert.deepEqual(r.db.calls.slice(1), ["finish failed provider_error"]);
  assert.ok(r.storage.objects.has(SOURCE));
});

Deno.test("advance: a cleanup that fails is left to the sweep", async () => {
  const r = setup(generating(), { poll: async () => ({ kind: "failed", reason: "error" }) });
  r.storage.fail.delete = true;
  await advance(r.deps, JOB);
  assert.deepEqual(r.db.calls.slice(1), ["finish failed provider_error"]);
  assert.ok(r.logs.some((l) => l.event === "ai_song.cleanup_failed"));
});

Deno.test("advance: a database error ends the step; the stale claim is retaken later", async () => {
  const r = setup(claimed(), { submit: async () => ({ kind: "accepted", providerJobId: "p" }) });
  r.db.beginSubmission = () => Promise.reject(new Error("connection reset"));
  assert.equal((await advance(r.deps, JOB)).step, "error");
  assert.deepEqual(r.provider?.calls, []);
});

// ------------------------------------------------------------------ the fake end to end

Deno.test("advance: the fake provider through every step to ready", async () => {
  const clock = new Clock();
  const fake = fakeProvider(clock);
  let job = claimed({ provider: "fake", style_prompt: "fake-steps" });
  const storage = new MemoryStorage();
  storage.upload(SOURCE, new Uint8Array(2048), "audio/wav");
  const steps: string[] = [];
  for (let i = 0; i < 12 && job; i++) {
    const db = memoryDb(job);
    const deps: AdvanceDeps = { db, storage, provider: () => fake, log: () => {}, now: clock.now };
    const result = await advance(deps, JOB);
    steps.push(result.step);
    // Apply what the database would have done.
    const next: ClaimedJob = { ...job };
    for (const call of db.calls) {
      if (call.startsWith("release") && call.includes("continue")) next.provider_state = JSON.parse(call.split(" ").slice(3).join(" "));
      if (call.startsWith("recordSubmission")) Object.assign(next, { status: "generating", provider_job_id: call.split(" ")[1], submit_started: true });
      if (call.startsWith("recordResult")) {
        const n = Number(call.split(" ")[1]);
        next.results = [...next.results, { n, id: n === 1 ? "a" : "b", stored: true }];
      }
      if (call.startsWith("finish")) job = null as unknown as ClaimedJob;
    }
    if (job) job = next;
    clock.advance(16_000);
  }
  assert.deepEqual(steps, ["continue", "continue", "accepted", "copied", "copied", "ready"]);
  assert.ok(storage.objects.has(`ai-songs/${JOB}/v1.wav`) && storage.objects.has(`ai-songs/${JOB}/v2.wav`));
  assert.ok(!storage.objects.has(SOURCE));
});

// ------------------------------------------------------------------ the worker

Deno.test("worker: a forged or missing secret is refused; no secret configured does nothing", async () => {
  let ran = 0;
  const run = async () => {
    ran++;
    return { steps: 0 };
  };
  const req = (headers: Record<string, string>, method = "POST") =>
    new Request("https://functions.test/ai-songs-worker", { method, headers, body: method === "POST" ? "{}" : undefined });
  assert.equal((await handleWorkerRequest(req({}), "s3cret-value", run)).status, 401);
  assert.equal((await handleWorkerRequest(req({ "x-ai-song-worker-secret": "s3cret-valuX" }), "s3cret-value", run)).status, 401);
  assert.equal((await handleWorkerRequest(req({ "x-ai-song-worker-secret": "" }), "s3cret-value", run)).status, 401);
  assert.equal((await handleWorkerRequest(req({ Authorization: "Bearer s3cret-value" }), "s3cret-value", run)).status, 401);
  assert.equal((await handleWorkerRequest(req({ "x-ai-song-worker-secret": "anything" }), undefined, run)).status, 503);
  assert.equal((await handleWorkerRequest(req({ "x-ai-song-worker-secret": "s3cret-value" }, "GET"), "s3cret-value", run)).status, 405);
  assert.equal(ran, 0);
  const ok = await handleWorkerRequest(req({ "x-ai-song-worker-secret": "s3cret-value" }), "s3cret-value", run);
  assert.equal(ok.status, 200);
  assert.equal(ran, 1);
});

Deno.test("worker: advances due jobs until none is left or the time is up, then sweeps", async () => {
  const clock = new Clock();
  let left = 3;
  const calls: string[] = [];
  const base = memoryDb(null);
  const db: WorkerDb = {
    ...base,
    claim: async () => {
      calls.push("claim");
      clock.advance(5_000);
      return left-- > 0 ? generating() : null;
    },
    release: async () => true,
    sweep: async () => {
      calls.push("sweep");
      return { sources: [], prefixes: [] };
    },
  };
  const deps: AdvanceDeps = { db, storage: new MemoryStorage(), provider: () => scriptedProvider("suno", { poll: async () => ({ kind: "pending" }) }),
                              log: () => {}, now: clock.now };
  assert.deepEqual(await runWorker(deps, 40_000), { steps: 3, swept: 0 });
  assert.deepEqual(calls, ["claim", "claim", "claim", "claim", "sweep"]);
  left = 100;
  calls.length = 0;
  const result = await runWorker(deps, 12_000);
  assert.equal(result.steps, 3);
});

Deno.test("sweep: deletes what SQL lists and reports back only what was deleted", async () => {
  const storage = new MemoryStorage();
  const A = "0b6f0c1e-6a55-4d0e-9a53-00000000000a", B = "0b6f0c1e-6a55-4d0e-9a53-00000000000b";
  storage.upload(`ai-songs/${A}/source.wav`, new Uint8Array(1), "audio/wav");
  storage.upload(`ai-songs/${B}/v1.mp3`, new Uint8Array(1), "audio/mpeg");
  storage.upload(`ai-songs/${B}/source.wav`, new Uint8Array(1), "audio/wav");
  const db = memoryDb(null);
  db.sweep = async () => ({ sources: [{ job: A, key: `ai-songs/${A}/source.wav` }], prefixes: [{ job: B, prefix: `ai-songs/${B}/` }] });
  const deps: AdvanceDeps = { db, storage, provider: () => null, log: () => {}, now: () => 0 };
  assert.equal(await sweep(deps), 2);
  assert.equal(storage.objects.size, 0);
  assert.deepEqual(db.calls, [`swept source ${A}`, `swept all ${B}`]);
  storage.fail.delete = true;
  db.calls.length = 0;
  assert.equal(await sweep(deps), 0);
  assert.deepEqual(db.calls, []);
});

// ------------------------------------------------------------------ the Suno MCP adapter, end to end

/**
 * Runs a job through `advance` step after step, applying to the claimed row what the database
 * functions would do (continue keeps the state and gives the attempt back, recordSubmission moves
 * it to generating, a recorded result is stored, finish ends it).
 */
async function runJob(provider: AISongProvider, start: ClaimedJob, onStep?: (step: string, n: number) => void) {
  let job: ClaimedJob | null = start;
  const storage = new MemoryStorage();
  storage.upload(SOURCE, new Uint8Array(2048), "audio/wav");
  const steps: string[] = [];
  const allCalls: string[] = [];
  const logs: LogEvent[] = [];
  for (let i = 0; i < 30 && job; i++) {
    const db = memoryDb(job);
    db.slot = (id) => {
      const known = job?.results.find((r) => r.id === id);
      return known ? known.n : (job?.results.length ?? 0) + 1;
    };
    const deps: AdvanceDeps = { db, storage, provider: () => provider, log: (e) => logs.push(e), now: () => 0 };
    const result = await advance(deps, JOB);
    steps.push(result.step);
    onStep?.(result.step, i);
    allCalls.push(...db.calls);
    const next: ClaimedJob = { ...job, claim: CLAIM };
    for (const call of db.calls) {
      const words = call.split(" ");
      if (call.startsWith("gate")) Object.assign(next, { submit_started: true, submit_attempts: next.submit_attempts + 1 });
      if (call.startsWith("release") && words[2] === "continue") {
        Object.assign(next, { provider_state: JSON.parse(words.slice(3).join(" ")), submit_started: false,
                              submit_attempts: next.submit_attempts - 1 });
      }
      if (call.startsWith("release") && words[2] === "not_accepted") next.submit_started = false;
      if (call.startsWith("recordSubmission")) Object.assign(next, { status: "generating", provider_job_id: words[1] });
      if (call.startsWith("reserveResult")) {
        const id = words[1];
        if (!next.results.some((r) => r.id === id)) next.results = [...next.results, { n: next.results.length + 1, id, stored: false }];
      }
      if (call.startsWith("recordEmbedResult") || call.startsWith("recordResult")) {
        const n = Number(words[1]);
        next.results = next.results.map((r) => (r.n === n ? { ...r, stored: true } : r));
      }
      if (call.startsWith("finish")) job = null;
    }
    if (job) job = next;
  }
  return { steps, calls: allCalls, logs, storage };
}

Deno.test("advance: a Suno job end to end against a fake Suno: upload, cover, publish, embed versions, nothing downloaded", async () => {
  const suno = fakeSunoServer();
  const provider = sunoProvider({
    fetch: suno.fetch, now: () => 0, auth: apiKeyAuth(SUNO_TEST_TOKEN),
    config: async () => ({ songsPlaylistId: SUNO_SONGS_PLAYLIST, uploadsPlaylistId: SUNO_UPLOADS_PLAYLIST, uploadHosts: [SUNO_UPLOAD_HOST] }),
  });
  const { steps, calls, logs, storage } = await runJob(provider, claimed({ style_prompt: "lo-fi, warm keys" }));
  assert.deepEqual(steps, [
    "continue", "continue", "continue", "accepted", // upload, still processing, filed, the cover
    "pending", "published", "published", "ready",
  ]);
  const [a, b] = [...suno.clips.keys()];
  assert.ok(calls.includes(`recordSubmission ${a},${b} 10`));
  const embeds = calls.filter((c) => c.startsWith("recordEmbedResult"));
  assert.equal(embeds.length, 2);
  assert.ok(embeds[0].startsWith("recordEmbedResult 1 55.16 "));
  assert.deepEqual(JSON.parse(embeds[0].split(" ").slice(3).join(" ")), {
    title: "HandStrudel AI song", style: "lo-fi, warm keys", songUrl: `https://suno.com/song/${a}`,
    coverImageUrl: `https://cdn2.suno.ai/image_${a}.jpeg`,
  });
  assert.ok(!calls.some((c) => c.startsWith("recordResult")), "no file is stored");
  assert.deepEqual([...storage.objects.keys()], [], "the source is removed once ready; nothing else was written");
  assert.equal(suno.clips.get(a)?.visibility, "public");
  assert.equal(suno.clips.get(b)?.canRemix, false);
  assert.deepEqual(suno.playlists.get(SUNO_SONGS_PLAYLIST)?.clips, [a, b]);
  assert.equal(suno.credits(), 10, "one cover call");
  assert.deepEqual(suno.invalid, []);
  noLeaks(logs);
  assert.ok(!JSON.stringify(logs).includes(SUNO_TEST_TOKEN));
});

Deno.test("advance: a Suno cover whose answer was lost is recovered with the same key, not made twice", async () => {
  const suno = fakeSunoServer();
  suno.behaviour.cover.push("lost");
  const provider = sunoProvider({ fetch: suno.fetch, now: () => 0, auth: apiKeyAuth(SUNO_TEST_TOKEN) });
  const { steps } = await runJob(provider, claimed());
  assert.deepEqual(steps.slice(0, 5), ["continue", "continue", "continue", "submit_unknown", "recovered"]);
  assert.equal(steps[steps.length - 1], "ready");
  assert.equal(suno.credits(), 10);
  const keys = suno.calls.filter((c) => c.tool === "audio-covers-create").map((c) => c.args.idempotency_key);
  const upload = [...suno.uploads.keys()][0];
  assert.deepEqual(keys, [`handstrudel-${JOB}-${upload}-1`, `handstrudel-${JOB}-${upload}-1`]);
});

Deno.test("advance: a recover that knows nothing was started frees the try instead of charging a failure", async () => {
  const unknown = (attempts: number) => claimed({
    submit_started: true, submit_attempts: attempts, submit_age_seconds: 30, provider_state: { phase: "uploaded", upload_id: "u" },
  });
  let r = setup(unknown(1), { recover: async () => ({ nothingStarted: true }) });
  assert.equal((await advance(r.deps, JOB)).step, "recover_nothing");
  assert.deepEqual(r.db.calls.slice(1), ["release 30 not_accepted"], "not a charged provider_error");
  r = setup(unknown(3), { recover: async () => ({ nothingStarted: true }) });
  assert.equal((await advance(r.deps, JOB)).step, "recover_nothing_final");
  assert.deepEqual(r.db.calls.slice(1), ["finish failed provider_error nothing_started", `swept all ${JOB}`]);
  // null still means "none, or unknowable": a charged failure.
  r = setup(unknown(1), { recover: async () => null });
  assert.equal((await advance(r.deps, JOB)).step, "recover_none");
  assert.deepEqual(r.db.calls.slice(1, 2), ["finish failed provider_error"]);

  // The real adapter: an unknown answer before the costly step, then a fresh try.
  const suno = fakeSunoServer();
  const provider = sunoProvider({ fetch: suno.fetch, now: () => 0, auth: apiKeyAuth(SUNO_TEST_TOKEN) });
  r = setup(unknown(1), provider);
  assert.equal((await advance(r.deps, JOB)).step, "recover_nothing");
  assert.deepEqual(suno.calls, [], "nothing is asked of Suno for a free step");
});

Deno.test("advance: Suno's daily quota ends the job as daily_cap and a lost sign-in as unavailable, both uncharged", async () => {
  let r = setup(claimed(), { submit: async () => ({ kind: "not_accepted", reason: "quota" }) });
  assert.equal((await advance(r.deps, JOB)).step, "provider_quota");
  assert.deepEqual(r.db.calls.slice(2), ["finish failed daily_cap nothing_started", `swept all ${JOB}`]);
  r = setup(claimed(), { submit: async () => ({ kind: "not_accepted", reason: "unavailable" }) });
  assert.equal((await advance(r.deps, JOB)).step, "provider_unavailable");
  assert.deepEqual(r.db.calls.slice(2), ["finish failed unavailable nothing_started", `swept all ${JOB}`]);
  assert.ok(!r.db.calls.some((c) => c.startsWith("pause")), "the feature is not paused");
});

Deno.test("advance: ready() may be async; a ready() that throws counts as not ready", async () => {
  let r = setup(claimed(), { readyValue: Promise.resolve(false) });
  assert.equal((await advance(r.deps, JOB)).step, "unavailable");
  r = setup(claimed(), { readyValue: Promise.reject(new Error("database down")), submit: async () => ({ kind: "accepted", providerJobId: "p" }) });
  assert.equal((await advance(r.deps, JOB)).step, "unavailable");
});

Deno.test("advance: submit is told its attempt, recover gets the state and attempt to repeat the same call", async () => {
  let seen: number | undefined;
  let r = setup(claimed({ submit_attempts: 1, provider_state: { phase: "ready" } }), {
    submit: async (request) => {
      seen = request.attempt;
      return { kind: "accepted", providerJobId: "p" };
    },
  });
  await advance(r.deps, JOB);
  assert.equal(seen, 2);
  r = setup(claimed({ submit_started: true, submit_attempts: 2, submit_age_seconds: 30, provider_state: { phase: "ready", upload_id: "u" } }),
    { recover: async () => ({ providerJobId: "p" }) });
  await advance(r.deps, JOB);
  assert.deepEqual(r.provider?.calls, [
    `recover ${JOB} {"state":{"phase":"ready","upload_id":"u"},"attempt":2,"stylePrompt":"secret prompt words","instrumental":true}`,
  ]);
});

Deno.test("advance: an embed result is published, then recorded; pending looks again later; a late record unpublishes", async () => {
  const embed = { title: "t", style: "s", songUrl: null, coverImageUrl: null };
  const script = (publish: () => Promise<{ kind: "published" } | { kind: "pending"; retryAfterSeconds: number }>): ProviderScript => ({
    poll: async () => ({ kind: "succeeded", results: [{ id: "a", seconds: 55.16, embed }] }),
    publishResult: publish,
    unpublish: async () => {},
  });
  let r = setup(generating(), script(async () => ({ kind: "published" })));
  assert.equal((await advance(r.deps, JOB)).step, "published");
  assert.deepEqual(r.db.calls.slice(1), ["reserveResult a embed", `recordEmbedResult 1 55.16 ${JSON.stringify(embed)}`, "release 0 wait"]);
  assert.deepEqual(r.provider?.calls, ["poll p-1", "publishResult p-1 a"], "never fetchResult");

  r = setup(generating(), script(async () => ({ kind: "pending", retryAfterSeconds: 900 })));
  assert.equal((await advance(r.deps, JOB)).step, "publish_pending");
  assert.deepEqual(r.db.calls.slice(1), ["reserveResult a embed", "release 900 wait"]);

  r = setup(generating(), script(async () => ({ kind: "published" })));
  r.db.recordAnswer = false;
  // SQL queues the clip when it refuses the record (ai_song_record_embed_result); the worker
  // drains this job's queue at once, and a failure there is retried by SQL, not dropped.
  r.db.unpublishQueue = [{ provider: "suno", clip_id: "a", reason: "discarded" }];
  assert.equal((await advance(r.deps, JOB)).step, "publish_discarded");
  assert.deepEqual(r.provider?.calls, ["poll p-1", "publishResult p-1 a", "unpublish a"]);
  assert.deepEqual(r.db.calls.slice(-2), [`unpublishClaim ${JOB} 10`, "unpublishDone suno a true null"]);

  r = setup(generating(), { ...script(async () => ({ kind: "published" })), unpublish: async () => { throw new Error("503"); } });
  r.db.recordAnswer = false;
  r.db.unpublishQueue = [{ provider: "suno", clip_id: "a", reason: "discarded" }];
  assert.equal((await advance(r.deps, JOB)).step, "publish_discarded");
  assert.deepEqual(r.db.calls.slice(-1), ["unpublishDone suno a false Error"], "reported back for a retry");

  r = setup(generating(), script(async () => { throw new Error("403"); }));
  assert.equal((await advance(r.deps, JOB)).step, "copy_failed");
  assert.deepEqual(r.db.calls.slice(1), ["reserveResult a embed", "release 15 copy_failed"]);
});

Deno.test("advance: the fake-embed scenario runs to ready with two embed versions", async () => {
  const clock = new Clock();
  const fake = fakeProvider(clock);
  const { steps, calls } = await runJob(fake, claimed({ provider: "fake", style_prompt: "fake-embed" }), () => clock.advance(16_000));
  assert.equal(steps[0], "accepted");
  assert.deepEqual(steps.slice(1), ["published", "published", "ready"]);
  assert.equal(calls.filter((c) => c.startsWith("recordEmbedResult")).length, 2);
  assert.ok(calls.some((c) => c.includes(`https://suno.com/song/${FAKE_EMBED_CLIPS[1]}`)));
});

Deno.test("unpublish: due work goes to each provider's unpublish and is reported back; failures are retried by SQL", async () => {
  const db = memoryDb(null);
  db.unpublishQueue = [
    { provider: "suno", clip_id: "c-ok", reason: "deleted" },
    { provider: "suno", clip_id: "c-down", reason: "reported" },
  ];
  const provider = scriptedProvider("suno", {
    unpublish: async (id) => {
      if (id === "c-down") throw new Error("socket hang up https://api.suno.com");
    },
  });
  const logs: LogEvent[] = [];
  const deps: AdvanceDeps = { db, storage: new MemoryStorage(), provider: () => provider, log: (e) => logs.push(e), now: () => 0 };
  assert.equal(await unpublishDue(deps, JOB), 1);
  assert.deepEqual(db.calls, [
    `unpublishClaim ${JOB} 10`, "unpublishDone suno c-ok true null", "unpublishDone suno c-down false Error",
  ]);
  noLeaks(logs);

  // No provider for the row: reported back as failed, never thrown.
  db.calls.length = 0;
  db.unpublishQueue = [{ provider: "suno", clip_id: "c-x", reason: "deleted" }];
  assert.equal(await unpublishDue({ ...deps, provider: () => null }, null), 0);
  assert.deepEqual(db.calls, ["unpublishClaim null 10", "unpublishDone suno c-x false Error"]);

  // The worker drains the queue after its steps.
  db.calls.length = 0;
  db.unpublishQueue = [{ provider: "suno", clip_id: "c-ok", reason: "deleted" }];
  await runWorker(deps, 1_000);
  assert.ok(db.calls.includes("unpublishDone suno c-ok true null"));
});
