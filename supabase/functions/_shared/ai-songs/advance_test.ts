import assert from "node:assert/strict";
import {
  advance, type AdvanceDeps, type GateAnswer, handleWorkerRequest, MAX_SUBMIT_TIMEOUT_MS, MIN_SUBMIT_TIMEOUT_MS,
  PROVIDER_TIMEOUT_MS, providerStateBytes, runWorker, submitTimeoutFor, sweep, type WorkerDb,
} from "./advance.ts";
import { fakeProvider, sineWav } from "./provider-fake.ts";
import { sunoProvider } from "./provider-suno.ts";
import { safeDownload } from "./safe-fetch.ts";
import {
  Clock, FAKE_MCP_KEY, MemoryStorage, type ProviderScript, scriptedProvider, TEST_MCP_HOST, testGenerationServer,
  testSunoBindings,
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

type Db = WorkerDb & { calls: string[]; gate: GateAnswer; finishAnswer: boolean; recordAnswer: boolean; slot: (id: string) => number | null };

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
    async reserveResult(id, claim, resultId) {
      calls.push(`reserveResult ${resultId}`);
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

Deno.test("advance: the Suno MCP adapter with a test binding table runs a job from submit to ready", async () => {
  // Invented test bindings and server (test-support.ts), not Suno's. `ready` is forced because the
  // shipped adapter stays not ready until IMPLEMENTED is set (docs/ai-songs.md 6.8).
  const gen = testGenerationServer();
  const adapter = (): AISongProvider => {
    let hosts: readonly string[] = [];
    const provider = sunoProvider(FAKE_MCP_KEY, {
      fetch: gen.server.fetch, now: () => 0,
      download: (url, limits) => safeDownload(gen.cdnFetch, url, hosts, limits),
    }, { mcpUrl: `https://${TEST_MCP_HOST}/mcp`, bindings: testSunoBindings() });
    hosts = provider.resultHosts;
    return { ...provider, ready: () => true };
  };
  const step = async (job: ClaimedJob) => {
    const r = setup(job, adapter());
    const result = await advance(r.deps, JOB);
    noLeaks(r.logs);
    assert.ok(!JSON.stringify(r.logs).includes(FAKE_MCP_KEY));
    return { step: result.step, calls: r.db.calls.slice(1) };
  };

  const submitted = await step(claimed());
  assert.equal(submitted.step, "accepted");
  assert.deepEqual(submitted.calls, [`gate ${CLAIM}`, "recordSubmission gen-1 10"]);
  assert.equal(gen.jobs.get("gen-1")?.args.reference, JOB);

  const generating = { status: "generating" as const, provider_job_id: "gen-1", submit_started: true, submit_age_seconds: 10 };
  assert.equal((await step(claimed(generating))).step, "pending");
  const first = await step(claimed(generating));
  assert.equal(first.step, "copied");
  assert.deepEqual(first.calls.slice(0, 2), ["reserveResult a", "recordResult 1 audio/mpeg 13 120"]);
  const second = await step(claimed({ ...generating, results: [{ n: 1, id: "a", stored: true }] }));
  assert.equal(second.step, "copied");
  assert.deepEqual(second.calls.slice(0, 2), ["reserveResult b", "recordResult 2 audio/mpeg 13 118"]);
  const done = await step(claimed({ ...generating, results: [{ n: 1, id: "a", stored: true }, { n: 2, id: "b", stored: true }] }));
  assert.equal(done.step, "ready");
  assert.equal(gen.downloads.length, 2);
  assert.ok(gen.downloads.every((d) => d.headers["authorization"] === undefined));
});
