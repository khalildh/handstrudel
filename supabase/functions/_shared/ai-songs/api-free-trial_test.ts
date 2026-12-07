// `create` under the free-creation model (docs/ai-songs.md 2.7, 4.6, 8.3, 15.12): one free AI song
// per account, then HandStrudel+. The database's own rules are in ai_songs_free_trial.test.sql;
// these check what the handler asks, and in which order.
import assert from "node:assert/strict";
import { type Authenticate, handleRequest, type ReserveArgs } from "./api.ts";
import { type MemoryJob, scriptedProvider, testApi, type TestApi, USER } from "./test-support.ts";

const signedIn: Authenticate = async () => ({ id: USER });

async function call(t: TestApi, body: unknown) {
  const res = await handleRequest(new Request("https://functions.test/ai-songs", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
  }), signedIn, () => t.deps, t.deps.log);
  return { status: res.status, json: await res.json() };
}

let requests = 0;
const createBody = () => ({
  v: 1, action: "create", request_id: `7f1e2d3c-4b5a-4c6d-8e9f-${(++requests).toString(16).padStart(12, "0")}`,
  platform: "ios", build: 44, region: "US", style: { preset: "lofi" }, instrumental: true,
  source: { kind: "draft", id: null, format: "wav", bytes: 7497644, seconds: 42.5 },
});

const NO_PLUS = { subscriber: { entitlements: {} } };
const PLUS = { subscriber: { entitlements: { plus_features: { expires_date: null, product_identifier: "plus_monthly" } } } };

/** HandStrudel+ required with one free creation, and one log of everything the handler asks, in order. */
function setup(options: { freeUsed?: boolean; plus?: boolean } = {}) {
  const t = testApi();
  t.db.settings.requiresPlus = true;
  t.db.settings.freeCreations = 1;
  t.plus.rcBody = options.plus ? PLUS : NO_PLUS;
  if (options.freeUsed) t.db.add({ status: "ready", uploaded: true } as Partial<MemoryJob>);
  const order: string[] = [];
  const reserve = t.db.reserve.bind(t.db);
  t.db.reserve = async (a: ReserveArgs, dryRun: boolean, plus?: boolean) => {
    order.push(dryRun ? "reserve(dry)" : plus ? "reserve(plus)" : "reserve");
    return await reserve(a, dryRun, plus);
  };
  const provider = t.deps.provider;
  t.deps.provider = (name) => {
    order.push("provider");
    return provider(name);
  };
  const begin = t.plus.begin;
  t.plus.begin = async (user) => {
    order.push("plus.begin");
    return await begin(user);
  };
  const fetch = t.plus.fetch;
  t.plus.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    order.push("revenuecat");
    return await fetch(input, init);
  }) as typeof globalThis.fetch;
  const confirm = t.plus.confirm;
  t.plus.confirm = async (user) => {
    order.push("plus.confirm");
    await confirm(user);
  };
  return { t, order };
}

Deno.test("free creation: the first AI song needs no HandStrudel+ and RevenueCat is not asked", async () => {
  const { t, order } = setup();
  const r = await call(t, createBody());
  assert.equal(r.status, 200, JSON.stringify(r.json));
  assert.equal(r.json.job.status, "awaiting_upload");
  assert.deepEqual(order, ["reserve(dry)", "provider", "reserve"]);
  assert.deepEqual(t.plusCalls, []);
});

Deno.test("free creation: once it is used, create answers PLUS_REQUIRED without HandStrudel+", async () => {
  const { t, order } = setup({ freeUsed: true });
  const r = await call(t, createBody());
  assert.deepEqual([r.status, r.json], [403, { error: "AI songs need HandStrudel+.", code: "PLUS_REQUIRED" }]);
  // 8.3: after the cheap refusals (the dry run) and the provider check, before any reservation.
  assert.deepEqual(order, ["reserve(dry)", "provider", "plus.begin", "revenuecat"]);
  assert.equal(t.db.jobs.length, 1, "nothing was reserved");
});

Deno.test("free creation: once it is used, a member creates; the reservation is told HandStrudel+ was confirmed", async () => {
  const { t, order } = setup({ freeUsed: true, plus: true });
  const r = await call(t, createBody());
  assert.equal(r.status, 200, JSON.stringify(r.json));
  assert.deepEqual(order, ["reserve(dry)", "provider", "plus.begin", "revenuecat", "plus.confirm", "reserve(plus)"]);
  assert.equal(t.db.jobs.length, 2);
});

Deno.test("free creation: a cached membership skips RevenueCat but still reserves as a member", async () => {
  const { t, order } = setup({ freeUsed: true });
  t.plus.plusState = "cached";
  const r = await call(t, createBody());
  assert.equal(r.status, 200, JSON.stringify(r.json));
  assert.deepEqual(order, ["reserve(dry)", "provider", "plus.begin", "reserve(plus)"]);
});

Deno.test("free creation: RevenueCat failures still fail closed once the free one is used", async () => {
  const { t } = setup({ freeUsed: true });
  t.plus.rcStatus = 500;
  let r = await call(t, createBody());
  assert.deepEqual([r.status, r.json.code], [503, "PLUS_CHECK_FAILED"]);
  t.plus.plusState = "limited";
  r = await call(t, createBody());
  assert.deepEqual([r.status, r.json.code], [429, "RATE_LIMITED"]);
  t.plus.plusState = "check";
  t.plus.secretKey = undefined;
  r = await call(t, createBody());
  assert.deepEqual([r.status, r.json.code], [503, "PLUS_CHECK_FAILED"]);
  assert.equal(t.db.jobs.length, 1);
});

Deno.test("free creation: cheap refusals and an unready provider answer before RevenueCat, as before", async () => {
  for (const code of ["ALLOWANCE_USED", "DAILY_CAP", "ANOTHER_IN_PROGRESS", "CONSENT_REQUIRED"] as const) {
    const { t, order } = setup({ freeUsed: true });
    t.db.refuse = code;
    const r = await call(t, createBody());
    assert.equal(r.json.code, code);
    assert.deepEqual(order, ["reserve(dry)"], code);
  }
  const { t, order } = setup({ freeUsed: true });
  t.providers.suno = scriptedProvider("suno", { readyValue: false });
  const r = await call(t, createBody());
  assert.equal(r.json.code, "AI_SONG_UNAVAILABLE");
  assert.deepEqual(order, ["reserve(dry)", "provider"]);
});

Deno.test("free creation: taken by another request after the dry run, the membership decides (asked once)", async () => {
  // A member: the reservation is retried as a member.
  let { t, order } = setup({ plus: true });
  t.db.refuseReal = "PLUS_REQUIRED";
  let r = await call(t, createBody());
  assert.equal(r.status, 200, JSON.stringify(r.json));
  assert.deepEqual(order, ["reserve(dry)", "provider", "reserve", "plus.begin", "revenuecat", "plus.confirm", "reserve(plus)"]);
  // Not a member: PLUS_REQUIRED, after one lookup, and nothing reserved.
  ({ t, order } = setup());
  t.db.refuseReal = "PLUS_REQUIRED";
  r = await call(t, createBody());
  assert.deepEqual([r.status, r.json.code], [403, "PLUS_REQUIRED"]);
  assert.deepEqual(order, ["reserve(dry)", "provider", "reserve", "plus.begin", "revenuecat"]);
  assert.equal(t.db.jobs.length, 0);
  // A member refused PLUS_REQUIRED by the database after all is not asked again.
  ({ t, order } = setup({ freeUsed: true, plus: true }));
  t.db.refuseReal = "PLUS_REQUIRED";
  r = await call(t, createBody());
  assert.deepEqual([r.status, r.json.code], [403, "PLUS_REQUIRED"]);
  assert.deepEqual(order, ["reserve(dry)", "provider", "plus.begin", "revenuecat", "plus.confirm", "reserve(plus)"]);
});

Deno.test("free creation: an older database without free_remaining reads as none left (fails closed)", async () => {
  const { t, order } = setup();
  const reserve = t.db.reserve;
  t.db.reserve = async (a, dryRun, plus) => {
    const answer = await reserve(a, dryRun, plus);
    if ("free_remaining" in answer) delete (answer as { free_remaining?: number }).free_remaining;
    return answer;
  };
  const r = await call(t, createBody());
  assert.deepEqual([r.status, r.json.code], [403, "PLUS_REQUIRED"]);
  assert.deepEqual(order, ["reserve(dry)", "provider", "plus.begin", "revenuecat"]);
});

Deno.test("free creation: with HandStrudel+ not required RevenueCat is never asked", async () => {
  const { t, order } = setup({ freeUsed: true });
  t.db.settings.requiresPlus = false;
  const r = await call(t, createBody());
  assert.equal(r.status, 200, JSON.stringify(r.json));
  assert.deepEqual(order, ["reserve(dry)", "provider", "reserve"]);
  assert.deepEqual(t.plusCalls, []);
});

Deno.test("free creation: a replay is answered without asking RevenueCat", async () => {
  const { t, order } = setup();
  const body = createBody();
  const first = await call(t, body);
  assert.equal(first.status, 200);
  // The free creation is now used by this very job (it was queued and made).
  const job = t.db.jobs.find((j) => j.id === first.json.job.id)!;
  job.uploaded = true;
  job.status = "ready";
  order.length = 0;
  const replay = await call(t, body);
  assert.equal(replay.status, 200, JSON.stringify(replay.json));
  assert.equal(replay.json.job.id, first.json.job.id);
  assert.deepEqual(order, ["reserve(dry)", "reserve"]);
  assert.deepEqual(t.plusCalls, []);
});
