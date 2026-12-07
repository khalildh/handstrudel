import assert from "node:assert/strict";
import { type Authenticate, handleRequest, MAX_BODY_BYTES } from "./api.ts";
import { sineWav } from "./provider-fake.ts";
import { OTHER, scriptedProvider, T0, testApi, type TestApi, USER } from "./test-support.ts";
import { AISongError, ERROR_CODES, sourceKey } from "./types.ts";

// ------------------------------------------------------------------ helpers

const signedIn: Authenticate = async () => ({ id: USER });
const signedOut: Authenticate = async () => {
  throw new AISongError("SIGNED_OUT");
};

async function call(t: TestApi, body: unknown, options: { method?: string; auth?: Authenticate; raw?: string } = {}) {
  const req = new Request("https://functions.test/ai-songs", {
    method: options.method ?? "POST",
    headers: { "Content-Type": "application/json", Authorization: "Bearer token" },
    body: options.method === "GET" || options.method === "OPTIONS" ? undefined : options.raw ?? JSON.stringify(body),
  });
  const res = await handleRequest(req, options.auth ?? signedIn, () => t.deps, t.deps.log);
  const text = await res.text();
  const json = text ? JSON.parse(text) : null;
  for (const url of urlsIn(json)) {
    assert.ok(!url.toLowerCase().includes(USER), `a link names the account: ${url}`);
  }
  return { status: res.status, json, headers: res.headers };
}

function urlsIn(value: unknown): string[] {
  if (typeof value === "string") return /^https?:/.test(value) ? [value] : [];
  if (Array.isArray(value)) return value.flatMap(urlsIn);
  if (value && typeof value === "object") return Object.values(value).flatMap(urlsIn);
  return [];
}

const create = (overrides: Record<string, unknown> = {}) => ({
  v: 1, action: "create", request_id: "7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e5f", platform: "ios", build: 44, region: "us",
  style: { preset: "lofi" }, instrumental: true,
  source: { kind: "draft", id: "5D2C7A52-58A0-4F8D-B5F3-2B0D1F6C9E10", format: "wav", bytes: 0, seconds: 10 },
  ...overrides,
});

/** A valid 10 s stereo WAV, as the app would upload it. */
function takeWav(seconds = 10): Uint8Array {
  const frames = seconds * 44_100;
  const bytes = new Uint8Array(44 + frames * 4);
  const dv = new DataView(bytes.buffer);
  const text = (o: number, s: string) => [...s].forEach((c, i) => (bytes[o + i] = c.charCodeAt(0)));
  text(0, "RIFF"); dv.setUint32(4, 36 + frames * 4, true); text(8, "WAVE"); text(12, "fmt ");
  dv.setUint32(16, 16, true); dv.setUint16(20, 1, true); dv.setUint16(22, 2, true); dv.setUint32(24, 44_100, true);
  dv.setUint32(28, 44_100 * 4, true); dv.setUint16(32, 4, true); dv.setUint16(34, 16, true);
  text(36, "data"); dv.setUint32(40, frames * 4, true);
  return bytes;
}

const WAV = takeWav();
const createWith = (overrides: Record<string, unknown> = {}) =>
  create({ source: { kind: "draft", id: null, format: "wav", bytes: WAV.byteLength, seconds: 10 }, ...overrides });

async function reserved(t: TestApi) {
  const r = await call(t, createWith());
  assert.equal(r.status, 200, JSON.stringify(r.json));
  return r.json.job.id as string;
}

// ------------------------------------------------------------------ the envelope

Deno.test("api: the HTTP status of every code is the one in the contract table", () => {
  const table: Record<string, number> = {
    BAD_REQUEST: 400, SIGNED_OUT: 401, PROFILE_REQUIRED: 403, CONSENT_REQUIRED: 403, PLUS_REQUIRED: 403, NOT_FOUND: 404,
    UPDATE_REQUIRED: 409, ANOTHER_IN_PROGRESS: 409, STILL_IN_PROGRESS: 409, UPLOAD_MISSING: 409, SOURCE_TOO_LARGE: 413,
    SOURCE_TOO_SHORT: 422, SOURCE_TOO_LONG: 422, SOURCE_FORMAT: 422, STYLE_INVALID: 422, STYLE_BLOCKED: 422,
    VOCALS_UNAVAILABLE: 422, ALLOWANCE_USED: 429, DAILY_CAP: 429, RATE_LIMITED: 429, AI_SONG_UNAVAILABLE: 503,
    PLUS_CHECK_FAILED: 503, TRY_AGAIN: 503, INTERNAL: 500,
  };
  assert.deepEqual(Object.keys(ERROR_CODES).sort(), Object.keys(table).sort());
  for (const [code, status] of Object.entries(table)) {
    assert.equal(ERROR_CODES[code as keyof typeof ERROR_CODES].status, status, code);
    assert.ok(ERROR_CODES[code as keyof typeof ERROR_CODES].message.endsWith("."), code);
  }
});

Deno.test("api: OPTIONS answers CORS; anything but POST is 405 BAD_REQUEST", async () => {
  const t = testApi();
  const options = await call(t, null, { method: "OPTIONS" });
  assert.equal(options.status, 200);
  assert.equal(options.headers.get("Access-Control-Allow-Origin"), "*");
  const get = await call(t, null, { method: "GET" });
  assert.deepEqual([get.status, get.json.code], [405, "BAD_REQUEST"]);
  assert.equal(get.headers.get("Access-Control-Allow-Origin"), "*");
});

Deno.test("api: signed out is 401 SIGNED_OUT for every action, before the body is read", async () => {
  const t = testApi();
  for (const action of ["create", "submit", "get", "list", "delete", "report"]) {
    const r = await call(t, { v: 1, action }, { auth: signedOut });
    assert.deepEqual([r.status, r.json.code], [401, "SIGNED_OUT"]);
    assert.equal(typeof r.json.error, "string");
  }
  const garbage = await call(t, null, { auth: signedOut, raw: "{" });
  assert.deepEqual([garbage.status, garbage.json.code], [401, "SIGNED_OUT"]);
  assert.deepEqual(t.db.calls, []);
});

Deno.test("api: malformed bodies are BAD_REQUEST; another contract version is UPDATE_REQUIRED", async () => {
  const t = testApi();
  for (const raw of ["{", "[]", "null", '"x"', JSON.stringify({ action: "get" }), JSON.stringify({ v: "1", action: "get" }),
                     JSON.stringify({ v: 1, action: "explode" }), JSON.stringify({ v: 1 })]) {
    const r = await call(t, null, { raw });
    assert.deepEqual([r.status, r.json.code], [400, "BAD_REQUEST"], raw);
  }
  const big = await call(t, null, { raw: JSON.stringify({ v: 1, action: "list", pad: "x".repeat(MAX_BODY_BYTES) }) });
  assert.deepEqual([big.status, big.json.code], [400, "BAD_REQUEST"]);
  for (const v of [0, 2]) {
    const r = await call(t, { ...create(), v });
    assert.deepEqual([r.status, r.json.code], [409, "UPDATE_REQUIRED"]);
  }
  assert.deepEqual(t.db.calls, []);
});

Deno.test("api: a body without Content-Length is refused once it passes the limit, without reading the rest", async () => {
  const t = testApi();
  let pulled = 0;
  const endless = new ReadableStream<Uint8Array>({
    pull(controller) {
      pulled++;
      if (pulled > 1_000) controller.error(new Error("read far past the limit"));
      else controller.enqueue(new Uint8Array(1_024).fill(0x20));
    },
  });
  const req = new Request("https://functions.test/ai-songs", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: endless,
    // @ts-ignore: needed by Node and Deno for a streamed request body
    duplex: "half",
  });
  assert.equal(req.headers.get("Content-Length"), null);
  const res = await handleRequest(req, signedIn, () => t.deps, t.deps.log);
  assert.deepEqual([res.status, (await res.json()).code], [400, "BAD_REQUEST"]);
  assert.ok(pulled <= Math.ceil(MAX_BODY_BYTES / 1_024) + 2, `pulled ${pulled} chunks`);
  assert.deepEqual(t.db.calls, []);

  // A streamed body within the limit is read normally.
  const small = new ReadableStream<Uint8Array>({
    start(controller) {
      const text = new TextEncoder().encode(JSON.stringify({ v: 1, action: "list" }));
      controller.enqueue(text.slice(0, 5));
      controller.enqueue(text.slice(5));
      controller.close();
    },
  });
  const ok = await handleRequest(new Request("https://functions.test/ai-songs", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: small,
    // @ts-ignore: as above
    duplex: "half",
  }), signedIn, () => t.deps, t.deps.log);
  assert.equal(ok.status, 200);
});

Deno.test("api: unexpected errors are 500 INTERNAL with a fixed message and nothing of the error logged", async () => {
  const t = testApi();
  t.db.list = () => Promise.reject(new Error("secret detail: postgres://user:pw@host"));
  const r = await call(t, { v: 1, action: "list" });
  assert.deepEqual(r.json, { error: "Something went wrong.", code: "INTERNAL" });
  assert.equal(r.status, 500);
  assert.ok(!JSON.stringify(t.logs).includes("secret detail"));
});

// ------------------------------------------------------------------ create

Deno.test("create: checks the shape of every field", async () => {
  const t = testApi();
  const cases: Record<string, unknown>[] = [
    { request_id: "nope" }, { request_id: null }, { platform: "web" }, { build: -1 }, { build: 1.5 }, { build: "44" },
    { region: "USA" }, { region: 7 }, { instrumental: "yes" }, { style: null }, { source: null },
    { source: { kind: "draft", id: null, format: "wav", bytes: -1, seconds: 10 } },
    { source: { kind: "draft", id: null, format: "wav", bytes: 10.5, seconds: 10 } },
    { source: { kind: "draft", id: null, format: "wav", bytes: 2048, seconds: "10" } },
    { source: { kind: "draft", id: "not-a-uuid", format: "wav", bytes: 2048, seconds: 10 } },
    { source: { kind: 1, id: null, format: "wav", bytes: 2048, seconds: 10 } },
    // Postgres text cannot hold U+0000: refused here instead of failing in the database (500).
    { source: { kind: "draft\u0000", id: null, format: "wav", bytes: 2048, seconds: 10 } },
    { source: { kind: "draft", id: null, format: "wav\u0000", bytes: 2048, seconds: 10 } },
    { source: { kind: "draft\n", id: null, format: "wav", bytes: 2048, seconds: 10 } },
    { source: { kind: "draft", id: null, format: "\u007fwav", bytes: 2048, seconds: 10 } },
  ];
  for (const overrides of cases) {
    const r = await call(t, create(overrides));
    assert.deepEqual([r.status, r.json.code], [400, "BAD_REQUEST"], JSON.stringify(overrides));
  }
  for (const style of [{ preset: "lofi", text: "two styles" }, {}, { text: "x" }, { text: "see https://example.test" }]) {
    const r = await call(t, create({ style }));
    assert.deepEqual([r.status, r.json.code], [422, "STYLE_INVALID"], JSON.stringify(style));
  }
  assert.deepEqual(t.db.calls, []);
});

Deno.test("create: a cheap refusal answers before the provider, the bucket or RevenueCat is asked", async () => {
  const codes = ["UPDATE_REQUIRED", "AI_SONG_UNAVAILABLE", "PROFILE_REQUIRED", "CONSENT_REQUIRED", "VOCALS_UNAVAILABLE",
    "SOURCE_FORMAT", "SOURCE_TOO_LARGE", "SOURCE_TOO_SHORT", "SOURCE_TOO_LONG", "STYLE_INVALID", "STYLE_BLOCKED",
    "ANOTHER_IN_PROGRESS", "RATE_LIMITED", "ALLOWANCE_USED", "DAILY_CAP"] as const;
  for (const code of codes) {
    const t = testApi();
    t.db.settings.requiresPlus = true;
    let providerAsked = 0;
    t.deps.provider = () => {
      providerAsked++;
      return scriptedProvider("suno");
    };
    t.db.refuse = code;
    const r = await call(t, createWith());
    assert.deepEqual([r.status, r.json], [ERROR_CODES[code].status, { error: ERROR_CODES[code].message, code }]);
    assert.deepEqual(t.db.calls, ["reserve(dry)"], code);
    assert.equal(providerAsked, 0);
    assert.deepEqual(t.storage.calls, []);
    assert.deepEqual(t.plusCalls, []);
  }
});

Deno.test("create: nothing is reserved when the provider is none, not ready, or storage is not configured", async () => {
  const setups: ((t: TestApi) => void)[] = [
    (t) => (t.db.settings.provider = "none"),
    (t) => (t.providers.suno = scriptedProvider("suno", { readyValue: false })),
    (t) => (t.storage.isConfigured = false),
  ];
  for (const setup of setups) {
    const t = testApi();
    setup(t);
    const r = await call(t, createWith());
    assert.deepEqual([r.status, r.json.code], [503, "AI_SONG_UNAVAILABLE"]);
    assert.deepEqual(t.db.calls, ["reserve(dry)"]);
    assert.equal(t.db.jobs.length, 0);
  }
});

Deno.test("create: the real Suno adapter cannot create a job without a key or a working sign-in", async () => {
  const { providerFor } = await import("./providers.ts");
  const { MemorySunoStore } = await import("./test-support.ts");
  const deps = { fetch: (() => Promise.reject(new Error("no network"))) as typeof fetch };
  const store = new MemorySunoStore(testApi().clock);
  const config = async () => ({ songsPlaylistId: null, uploadsPlaylistId: null, uploadHosts: [] });
  const cases: [string, (t: TestApi) => void][] = [
    ["nothing configured", (t) => {
      t.deps.provider = (name) => providerFor(name, { get: () => undefined }, { ...deps, now: t.clock.now });
    }],
    ["no sign-in stored", (t) => {
      t.deps.provider = (name) => providerFor(name, { get: () => undefined }, { ...deps, now: t.clock.now, suno: { store, config } });
    }],
    ["a broken sign-in", (t) => {
      store.store("client", "refresh", null, 0);
      store.row!.status = "broken";
      t.deps.provider = (name) => providerFor(name, { get: () => undefined }, { ...deps, now: t.clock.now, suno: { store, config } });
    }],
    ["a key but an MCP URL off api.suno.com", (t) => {
      t.deps.provider = (name) => providerFor(name,
        { get: (k) => (k === "SUNO_API_KEY" ? "sk-test" : k === "SUNO_MCP_URL" ? "https://mcp.example.com/mcp" : undefined) },
        { ...deps, now: t.clock.now });
    }],
  ];
  for (const [what, setup] of cases) {
    const t = testApi();
    setup(t);
    const r = await call(t, createWith());
    assert.deepEqual([r.status, r.json.code], [503, "AI_SONG_UNAVAILABLE"], what);
    assert.equal(t.db.jobs.length, 0);
  }
});

Deno.test("delete and report: the job's embed songs are unpublished after the answer; a failure there is not the player's", async () => {
  const t = testApi();
  const later: string[] = [];
  t.deps.unpublishLater = (id) => later.push(id);
  const job = t.db.add();
  assert.equal((await call(t, { v: 1, action: "report", id: job.id, version: 1, reason: "offensive", note: null })).status, 200);
  assert.equal((await call(t, { v: 1, action: "delete", id: job.id })).status, 200);
  assert.deepEqual(later, [job.id, job.id]);
  t.deps.unpublishLater = () => {
    throw new Error("waitUntil refused");
  };
  const other = t.db.add();
  assert.equal((await call(t, { v: 1, action: "delete", id: other.id })).status, 200);
  assert.ok(t.logs.some((l) => l.event === "ai_song.unpublish_failed"));
});

Deno.test("create: reserves and answers a write-once upload link bound to type and size", async () => {
  const t = testApi();
  const r = await call(t, createWith({ style: { text: "  dreamy   synth pop " } }));
  assert.equal(r.status, 200);
  const job = r.json.job;
  assert.equal(job.status, "awaiting_upload");
  assert.deepEqual(job.style, { preset: null, label: "Your own", text: "dreamy synth pop" });
  assert.deepEqual(r.json.upload, {
    method: "PUT",
    url: `https://example-account.r2.cloudflarestorage.com/example-bucket/ai-songs/${job.id}/source.wav?X-Amz-Signature=put-audio/wav-${WAV.byteLength}`,
    headers: { "Content-Type": "audio/wav", "Content-Length": String(WAV.byteLength), "If-None-Match": "*" },
    expires_at: new Date(T0 + 600_000).toISOString(),
  });
  assert.deepEqual(t.db.calls, ["reserve(dry)", "reserve"]);
  assert.equal(t.db.jobs[0].sourceId, null);
});

Deno.test("create: ids and the region are normalised before the database sees them", async () => {
  const t = testApi();
  let seen: Record<string, unknown> = {};
  const reserve = t.db.reserve.bind(t.db);
  t.db.reserve = (a, dry) => {
    seen = a as unknown as Record<string, unknown>;
    return reserve(a, dry);
  };
  await call(t, create({ request_id: "7F1E2D3C-4B5A-4C6D-8E9F-0A1B2C3D4E5F",
    source: { kind: "draft", id: "5D2C7A52-58A0-4F8D-B5F3-2B0D1F6C9E10", format: "wav", bytes: 99_999_999_999, seconds: 1e12 } }));
  assert.equal(seen.request, "7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e5f");
  assert.equal(seen.sourceId, "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10");
  assert.equal(seen.region, "US");
  assert.equal(seen.user, USER);
  assert.equal(seen.contract, 1);
  // Values SQL cannot hold are clamped, so SQL still answers SOURCE_TOO_LARGE in its own order.
  assert.equal(seen.bytes, 2_147_483_647);
  assert.equal(seen.seconds, 1_000_000);
});

Deno.test("create: HandStrudel+ is checked after the cheap refusals and before the reservation", async () => {
  const t = testApi();
  t.db.settings.requiresPlus = true;
  t.plus.rcBody = { subscriber: { entitlements: {} } };
  let r = await call(t, createWith());
  assert.deepEqual([r.status, r.json.code], [403, "PLUS_REQUIRED"]);
  assert.deepEqual(t.db.calls, ["reserve(dry)"]);
  t.plus.rcStatus = 500;
  r = await call(t, createWith());
  assert.deepEqual([r.status, r.json.code], [503, "PLUS_CHECK_FAILED"]);
  t.plus.plusState = "limited";
  r = await call(t, createWith());
  assert.deepEqual([r.status, r.json.code], [429, "RATE_LIMITED"]);
  t.plus.plusState = "check";
  t.plus.rcStatus = 200;
  t.plus.rcBody = { subscriber: { entitlements: { plus_features: { expires_date: null, product_identifier: "plus_life" } } } };
  r = await call(t, createWith());
  assert.equal(r.status, 200);
  assert.ok(t.plusCalls.includes(`confirm ${USER}`));
  assert.equal(t.db.jobs.length, 1);
});

Deno.test("create: a replay returns the same job, a fresh link only while awaiting the upload", async () => {
  const t = testApi();
  const first = await call(t, createWith());
  t.clock.advance(5 * 60_000);
  // A replay skips every rule but the four of the envelope: even a refusal now in force.
  t.db.refuse = "DAILY_CAP";
  t.providers.suno = null;
  const again = await call(t, createWith({ style: { preset: "pop" }, instrumental: false }));
  assert.equal(again.status, 200);
  assert.equal(again.json.job.id, first.json.job.id);
  assert.equal(again.json.job.style.preset, "lofi");
  assert.equal(again.json.upload.expires_at, new Date(T0 + 5 * 60_000 + 600_000).toISOString());
  assert.equal(t.db.jobs.length, 1);

  t.db.jobs[0].status = "queued";
  const queued = await call(t, createWith());
  assert.equal(queued.json.job.status, "queued");
  assert.equal(queued.json.upload, null);

  t.db.jobs[0].status = "failed";
  t.db.jobs[0].failure = "rejected";
  t.db.jobs[0].deleted = true;
  const deleted = await call(t, createWith());
  assert.deepEqual([deleted.status, deleted.json.code], [404, "NOT_FOUND"]);
});

Deno.test("create: an invalid style is refused even on a replay", async () => {
  const t = testApi();
  await call(t, createWith());
  const r = await call(t, createWith({ style: { text: "no" } }));
  assert.deepEqual([r.status, r.json.code], [422, "STYLE_INVALID"]);
});

Deno.test("create: a link that cannot be signed is TRY_AGAIN", async () => {
  const t = testApi();
  t.storage.fail.presign = true;
  const r = await call(t, createWith());
  assert.deepEqual([r.status, r.json.code], [503, "TRY_AGAIN"]);
});

// ------------------------------------------------------------------ submit

Deno.test("submit: a missing upload is UPLOAD_MISSING; a storage error is TRY_AGAIN; the job waits", async () => {
  const t = testApi();
  const id = await reserved(t);
  let r = await call(t, { v: 1, action: "submit", id });
  assert.deepEqual([r.status, r.json.code], [409, "UPLOAD_MISSING"]);
  t.storage.fail.head = true;
  r = await call(t, { v: 1, action: "submit", id });
  assert.deepEqual([r.status, r.json.code], [503, "TRY_AGAIN"]);
  t.storage.fail.head = false;
  t.storage.upload(sourceKey(id, "wav"), WAV, "audio/wav");
  t.storage.fail.read = true;
  r = await call(t, { v: 1, action: "submit", id });
  assert.deepEqual([r.status, r.json.code], [503, "TRY_AGAIN"]);
  assert.equal(t.db.jobs[0].status, "awaiting_upload");
});

Deno.test("submit: a valid upload is queued and the first step runs after the answer", async () => {
  const t = testApi();
  const id = await reserved(t);
  t.storage.upload(sourceKey(id, "wav"), WAV, "audio/wav");
  const r = await call(t, { v: 1, action: "submit", id: id.toUpperCase() });
  assert.equal(r.status, 200);
  assert.equal(r.json.job.status, "queued");
  assert.deepEqual(t.advanced, [id]);
  assert.ok(t.db.calls.includes("markUploaded true 10"));
  assert.ok(t.storage.objects.has(sourceKey(id, "wav")), "the source stays until the job ends");
  // Idempotent: a second submit answers the job and changes nothing.
  const again = await call(t, { v: 1, action: "submit", id });
  assert.equal(again.json.job.status, "queued");
  assert.deepEqual(t.advanced, [id]);
});

Deno.test("submit: repeated for a ready job answers it as it is, even while the library is switched off", async () => {
  const t = testApi();
  const ready = t.db.add();
  t.db.settings.libraryEnabled = false;
  const got = await call(t, { v: 1, action: "get", id: ready.id });
  assert.deepEqual([got.status, got.json.code], [404, "NOT_FOUND"], "get hides it (4.9)");
  const r = await call(t, { v: 1, action: "submit", id: ready.id });
  assert.equal(r.status, 200, JSON.stringify(r.json));
  assert.equal(r.json.job.status, "ready");
  assert.ok(r.json.job.versions.every((v: { url: unknown }) => v.url === null), "submit never hands out links");
  assert.ok(!t.db.calls.some((c) => c.startsWith("markUploaded")));
  assert.deepEqual(t.advanced, []);
});

Deno.test("submit: a stored object unlike the declaration is not read and fails as source_invalid", async () => {
  const cases: [Uint8Array, string | null, string | null][] = [
    [WAV.slice(0, WAV.byteLength - 2), "audio/wav", null], // size
    [WAV, "audio/mpeg", null], // type
    [WAV, "audio/wav", "gzip"], // encoding
  ];
  for (const [bytes, type, encoding] of cases) {
    const t = testApi();
    const id = await reserved(t);
    t.storage.upload(sourceKey(id, "wav"), bytes, type, encoding);
    const r = await call(t, { v: 1, action: "submit", id });
    assert.equal(r.status, 200);
    assert.deepEqual([r.json.job.status, r.json.job.failure], ["failed", "source_invalid"]);
    assert.ok(!t.storage.calls.some((c) => c.startsWith("read")), "not read");
    assert.ok(!t.storage.objects.has(sourceKey(id, "wav")), "deleted");
    assert.deepEqual(t.advanced, []);
  }
});

Deno.test("submit: audio that is not what the server asks for fails as source_invalid", async () => {
  for (const bytes of [sineWav(440, 10, 22_050), (() => { const b = WAV.slice(); b.set([0x41, 0x56, 0x49, 0x20], 8); return b; })()]) {
    const t = testApi();
    const r0 = await call(t, create({ source: { kind: "draft", id: null, format: "wav", bytes: bytes.byteLength, seconds: 10 } }));
    const id = r0.json.job.id;
    t.storage.upload(sourceKey(id, "wav"), bytes, "audio/wav");
    const r = await call(t, { v: 1, action: "submit", id });
    assert.deepEqual([r.json.job.status, r.json.job.failure], ["failed", "source_invalid"]);
    assert.ok(t.db.calls.includes("markUploaded false null"));
    assert.ok(!t.storage.objects.has(sourceKey(id, "wav")));
  }
  // Its real length outside the limits (here 3 s) is decided by SQL from the measured seconds.
  const t = testApi();
  const short = takeWav(3);
  const r0 = await call(t, create({ source: { kind: "draft", id: null, format: "wav", bytes: short.byteLength, seconds: 10 } }));
  t.storage.upload(sourceKey(r0.json.job.id, "wav"), short, "audio/wav");
  const r = await call(t, { v: 1, action: "submit", id: r0.json.job.id });
  assert.ok(t.db.calls.includes("markUploaded true 3"));
  assert.equal(r.json.job.failure, "source_invalid");
});

Deno.test("submit: switched off, consent withdrawn or the day full meanwhile is an error and the source goes", async () => {
  const outcomes = [["unavailable", 503, "AI_SONG_UNAVAILABLE"], ["canceled", 403, "CONSENT_REQUIRED"],
                    ["daily_cap", 429, "DAILY_CAP"]] as const;
  for (const [outcome, status, code] of outcomes) {
    const t = testApi();
    const id = await reserved(t);
    t.storage.upload(sourceKey(id, "wav"), WAV, "audio/wav");
    t.db.markOutcome = outcome;
    const r = await call(t, { v: 1, action: "submit", id });
    assert.deepEqual([r.status, r.json.code], [status, code]);
    assert.equal(t.db.jobs[0].failure, outcome);
    assert.ok(!t.storage.objects.has(sourceKey(id, "wav")));
    assert.deepEqual(t.advanced, []);
  }
});

Deno.test("submit: an expired or otherwise failed reservation is answered and its source deleted", async () => {
  const t = testApi();
  const id = await reserved(t);
  t.storage.upload(sourceKey(id, "wav"), WAV, "audio/wav");
  t.db.end(t.db.jobs[0], "failed", "upload_expired");
  const r = await call(t, { v: 1, action: "submit", id });
  assert.equal(r.status, 200);
  assert.deepEqual([r.json.job.status, r.json.job.failure], ["failed", "upload_expired"]);
  assert.ok(!t.storage.objects.has(sourceKey(id, "wav")));
  assert.ok(!t.db.calls.some((c) => c.startsWith("markUploaded")));
});

Deno.test("submit, get, delete, report: another account's job or a bad id", async () => {
  const t = testApi();
  const job = t.db.add({ user: OTHER });
  for (const action of ["submit", "get", "delete"]) {
    const r = await call(t, { v: 1, action, id: job.id });
    assert.deepEqual([r.status, r.json.code], [404, "NOT_FOUND"], action);
    const bad = await call(t, { v: 1, action, id: "x" });
    assert.deepEqual([bad.status, bad.json.code], [400, "BAD_REQUEST"], action);
  }
  const r = await call(t, { v: 1, action: "report", id: job.id, version: 1, reason: "offensive", note: null });
  assert.deepEqual([r.status, r.json.code], [404, "NOT_FOUND"]);
  assert.equal(job.deleted, false);
});

// ------------------------------------------------------------------ get and list

Deno.test("get: a ready job carries 15-minute links for versions that are not reported", async () => {
  const t = testApi();
  const job = t.db.add();
  job.versions[1].reported = true;
  const r = await call(t, { v: 1, action: "get", id: job.id });
  assert.equal(r.status, 200);
  const [v1, v2] = r.json.job.versions;
  assert.equal(v1.url, `https://example-account.r2.cloudflarestorage.com/example-bucket/ai-songs/${job.id}/v1.mp3?X-Amz-Expires=900&X-Amz-Signature=example`);
  assert.equal(v1.url_expires_at, new Date(T0 + 900_000).toISOString());
  assert.deepEqual([v2.reported, v2.url, v2.url_expires_at], [true, null, null]);
  assert.deepEqual(t.storage.calls, [`presignGet ai-songs/${job.id}/v1.mp3`]);
});

Deno.test("get: no links for a job that is not ready; a due job is nudged; storage errors are TRY_AGAIN", async () => {
  const t = testApi();
  const generating = t.db.add({ status: "generating" });
  t.db.nudge = true;
  let r = await call(t, { v: 1, action: "get", id: generating.id });
  assert.deepEqual(r.json.job.versions, []);
  assert.deepEqual(t.advanced, [generating.id]);
  assert.deepEqual(t.storage.calls, []);
  const ready = t.db.add();
  t.storage.fail.presign = true;
  r = await call(t, { v: 1, action: "get", id: ready.id });
  assert.deepEqual([r.status, r.json.code], [503, "TRY_AGAIN"]);
});

Deno.test("list: pages with the server's own cursor, never with links", async () => {
  const t = testApi();
  const jobs = [0, 1, 2].map(() => t.db.add());
  let r = await call(t, { v: 1, action: "list", limit: 2, before: null });
  assert.equal(r.status, 200);
  assert.equal(r.json.jobs.length, 2);
  assert.ok(r.json.jobs.every((j: { versions: { url: unknown }[] }) => j.versions.every((v) => v.url === null)));
  assert.match(r.json.next, /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z\|[0-9a-f-]{36}$/);
  r = await call(t, { v: 1, action: "list", limit: 2, before: r.json.next });
  assert.equal(r.json.jobs.length, 1);
  assert.equal(r.json.next, null);
  const seen = new Set(t.db.jobs.map((j) => j.id));
  assert.equal(seen.size, jobs.length);
  r = await call(t, { v: 1, action: "list" });
  assert.equal(r.json.jobs.length, 3);
  assert.ok(t.db.calls.includes("list 20 null null"));
});

Deno.test("list: a malformed cursor or limit is BAD_REQUEST", async () => {
  const t = testApi();
  for (const before of ["x", "2026-12-10T18:04:00Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11",
                        "2026-12-10T18:04:00.000Z|' or 1=1 --", "2026-12-10T18:04:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c1",
                        "2026-13-45T18:04:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11",
                        // Shaped right but not a real date: V8 rolls these over, Postgres refuses them.
                        "2026-02-30T00:00:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11",
                        "2026-04-31T00:00:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11",
                        "2026-12-10T24:00:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11",
                        "0000-01-01T00:00:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", 7]) {
    const r = await call(t, { v: 1, action: "list", before });
    assert.deepEqual([r.status, r.json.code], [400, "BAD_REQUEST"], String(before));
  }
  for (const limit of [0, 51, 1.5, "5"]) {
    const r = await call(t, { v: 1, action: "list", limit });
    assert.deepEqual([r.status, r.json.code], [400, "BAD_REQUEST"], String(limit));
  }
  assert.ok(!t.db.calls.some((c) => c.startsWith("list")), "nothing malformed reaches the database");
  const leap = await call(t, { v: 1, action: "list", before: "2028-02-29T00:00:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11" });
  assert.equal(leap.status, 200, "a real leap day is a valid cursor");
});

// ------------------------------------------------------------------ delete and report

Deno.test("delete: removes the files and answers deleted; repeats are fine", async () => {
  const t = testApi();
  const job = t.db.add({ text: "dreamy synth pop", preset: null, label: "Your own" });
  t.storage.upload(`ai-songs/${job.id}/v1.mp3`, new Uint8Array(10), "audio/mpeg");
  let r = await call(t, { v: 1, action: "delete", id: job.id });
  assert.deepEqual([r.status, r.json], [200, { deleted: true }]);
  assert.equal(t.storage.objects.size, 0);
  assert.ok(t.db.calls.includes(`swept all ${job.id}`));
  assert.equal(job.text, null);
  r = await call(t, { v: 1, action: "delete", id: job.id });
  assert.deepEqual(r.json, { deleted: true });
});

Deno.test("delete: in the making is STILL_IN_PROGRESS; a storage failure still answers deleted", async () => {
  const t = testApi();
  const making = t.db.add({ status: "generating" });
  let r = await call(t, { v: 1, action: "delete", id: making.id });
  assert.deepEqual([r.status, r.json.code], [409, "STILL_IN_PROGRESS"]);
  const ready = t.db.add();
  t.storage.fail.delete = true;
  r = await call(t, { v: 1, action: "delete", id: ready.id });
  assert.deepEqual([r.status, r.json], [200, { deleted: true }]);
  assert.ok(!t.db.calls.includes(`swept all ${ready.id}`), "the sweep finishes the work");
  const waiting = t.db.add({ status: "awaiting_upload", uploaded: false });
  t.storage.fail.delete = false;
  r = await call(t, { v: 1, action: "delete", id: waiting.id });
  assert.deepEqual(r.json, { deleted: true });
  assert.deepEqual([waiting.status, waiting.failure], ["failed", "canceled"]);
});

Deno.test("report: flags a version; checks reason, version and note", async () => {
  const t = testApi();
  const job = t.db.add();
  let r = await call(t, { v: 1, action: "report", id: job.id, version: 2, reason: "copies_existing", note: " sounds like X " });
  assert.deepEqual([r.status, r.json], [200, { reported: true }]);
  assert.equal(job.versions[1].reported, true);
  const got = await call(t, { v: 1, action: "get", id: job.id });
  assert.equal(got.json.job.versions[1].url, null);
  for (const bad of [{ version: 5 }, { version: 0 }, { version: "1" }, { reason: "boring" }, { reason: null },
                     { note: "x".repeat(301) }, { note: 4 }, { note: "a\u0000b" }]) {
    r = await call(t, { v: 1, action: "report", id: job.id, version: 1, reason: "other", note: null, ...bad });
    assert.deepEqual([r.status, r.json.code], [400, "BAD_REQUEST"], JSON.stringify(bad));
  }
  assert.ok(!t.db.calls.includes("report 1 other"), "nothing malformed reaches the database");
  r = await call(t, { v: 1, action: "report", id: job.id, version: 1, reason: "other", note: "x".repeat(300) });
  assert.equal(r.status, 200);
  r = await call(t, { v: 1, action: "report", id: job.id, version: 1, reason: "other", note: "line one\nline two" });
  assert.equal(r.status, 200, "a note may span lines");
  r = await call(t, { v: 1, action: "report", id: job.id, version: 3, reason: "voice" });
  assert.deepEqual([r.status, r.json.code], [404, "NOT_FOUND"]);
});

Deno.test("api: no log line carries style text, links or prompts", async () => {
  const t = testApi();
  const r = await call(t, createWith({ style: { text: "secret style words" } }));
  t.storage.upload(sourceKey(r.json.job.id, "wav"), WAV, "audio/wav");
  await call(t, { v: 1, action: "submit", id: r.json.job.id });
  const ready = t.db.add();
  await call(t, { v: 1, action: "get", id: ready.id });
  const logged = JSON.stringify(t.logs);
  assert.ok(!logged.includes("secret style words"));
  assert.ok(!logged.includes("https://"));
  assert.ok(t.logs.length > 0);
});
