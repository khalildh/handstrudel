import assert from "node:assert/strict";
import { providerFor } from "./providers.ts";
import {
  clipOf, idempotencyKey, IMPLEMENTED, SUNO_MCP_BINDINGS, type SunoConfig, sunoEndpoint, sunoErrorKind, sunoProvider,
  toolJson,
} from "./provider-suno.ts";
import { apiKeyAuth, oauthAuth } from "./suno-auth.ts";
import {
  Clock, fakeSunoServer, MemorySunoStore, SUNO_MCP, SUNO_SONGS_PLAYLIST, SUNO_TEST_TOKEN, SUNO_TOOL_SCHEMAS,
  SUNO_UPLOAD_HOST, SUNO_UPLOADS_PLAYLIST, schemaErrors, sunoError, sunoText,
} from "./test-support.ts";
import {
  type AISongProvider, type AISongRequest, ProviderCallError, type ProviderState, type SubmitOutcome,
} from "./types.ts";

const JOB = "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11";
const TAKE = new Uint8Array([82, 73, 70, 70, 1, 2, 3, 4, 5, 6, 7, 8]);

const settingsConfig = (over: Partial<SunoConfig> = {}): SunoConfig => ({
  songsPlaylistId: SUNO_SONGS_PLAYLIST, uploadsPlaylistId: SUNO_UPLOADS_PLAYLIST, uploadHosts: [SUNO_UPLOAD_HOST], ...over,
});

function adapter(suno = fakeSunoServer(), config: SunoConfig | null = settingsConfig()) {
  const provider = sunoProvider({
    fetch: suno.fetch, now: () => 0, auth: apiKeyAuth(SUNO_TEST_TOKEN),
    config: config ? async () => config : undefined,
  });
  return { suno, provider };
}

const request = (attempt = 1, prompt = "lo-fi, warm keys"): AISongRequest => ({
  jobId: JOB, stylePrompt: prompt, instrumental: true, callbackUrl: null, attempt,
  signal: AbortSignal.timeout(10_000),
  source: { format: "wav", contentType: "audio/wav", bytes: TAKE.byteLength, seconds: 10,
            read: async () => TAKE, url: async () => { throw new Error("the Suno adapter uploads; it never hands out a link"); } },
});

/** Drives submit through its continue steps, as the worker would. */
async function submitAll(provider: AISongProvider, attempt = 1, state: ProviderState | null = null) {
  const outcomes: SubmitOutcome[] = [];
  for (let i = 0; i < 10; i++) {
    const outcome = await provider.submit(request(attempt), state);
    outcomes.push(outcome);
    if (outcome.kind !== "continue") return { outcome, outcomes, state };
    state = outcome.state;
  }
  throw new Error("submit never finished");
}

// ------------------------------------------------------------------ shipped state

Deno.test("suno: the adapter is implemented; ready needs a way to authenticate and an MCP URL on api.suno.com", async () => {
  assert.equal(IMPLEMENTED, true);
  const deps = { fetch: (() => Promise.reject(new Error("no network"))) as typeof fetch, now: () => 0 };
  assert.equal(await sunoProvider({ ...deps, auth: null }).ready(), false, "no key and no sign-in");
  assert.equal(await sunoProvider({ ...deps, auth: apiKeyAuth("k") }).ready(), true);
  assert.equal(await sunoProvider({ ...deps, auth: apiKeyAuth("k") }, { mcpUrl: "https://evil.example.com/mcp" }).ready(), false);
  assert.equal(await sunoProvider({ ...deps, auth: apiKeyAuth("k") }, { mcpUrl: "http://api.suno.com/mcp" }).ready(), false);
  assert.equal(sunoEndpoint(undefined)?.toString(), SUNO_MCP);
  assert.equal(sunoEndpoint("https://api.suno.com/mcp")?.hostname, "api.suno.com");
  assert.equal(sunoEndpoint("https://api.suno.com.evil.example/mcp"), null);
  const p = sunoProvider({ ...deps, auth: apiKeyAuth("k") });
  assert.equal(p.playback, "embed");
  assert.deepEqual(p.resultHosts, [], "nothing is ever downloaded");
  assert.equal(p.submitTimeoutMs, 45_000);
});

Deno.test("suno: providerFor: SUNO_API_KEY wins over the stored sign-in; without either it is not ready", async () => {
  const clock = new Clock();
  const store = new MemorySunoStore(clock);
  const seen: string[] = [];
  const fetchSpy = (async (input: RequestInfo | URL, init?: RequestInit) => {
    seen.push(`${new URL(String(input)).hostname} ${new Headers(init?.headers).get("authorization")}`);
    return new Response("", { status: 401 });
  }) as typeof fetch;
  const config = async () => settingsConfig();
  const withKey = providerFor("suno", { get: (k) => (k === "SUNO_API_KEY" ? "sk-live-key" : undefined) },
    { fetch: fetchSpy, now: clock.now, suno: { store, config } });
  assert.equal(await withKey?.ready(), true, "a key is enough, no sign-in needed");
  await withKey?.poll("c1").catch(() => {});
  assert.ok(seen.every((s) => s === "api.suno.com Bearer sk-live-key"), "the key, not the sign-in");
  assert.deepEqual(store.calls, [], "the sign-in row is not even read");

  const noEnv = { get: () => undefined };
  assert.equal(await providerFor("suno", noEnv, { fetch: fetchSpy, now: clock.now })?.ready(), false);
  const signIn = providerFor("suno", noEnv, { fetch: fetchSpy, now: clock.now, suno: { store, config } });
  assert.equal(await signIn?.ready(), false, "no sign-in stored yet");
  store.store("client-1", "refresh-1", "access-1", 900);
  assert.equal(await signIn?.ready(), true);
  store.row!.status = "broken";
  assert.equal(await signIn?.ready(), false, "a broken sign-in is not ready");
});

Deno.test("suno: the tool names are the server's, and every argument the adapter sends fits its schema", async () => {
  for (const tool of Object.values(SUNO_MCP_BINDINGS.tools)) assert.ok(SUNO_TOOL_SCHEMAS[tool], tool);
  assert.deepEqual(schemaErrors(SUNO_TOOL_SCHEMAS["audio-covers-create"], { id: "x" }), ["$.idempotency_key: required"]);
  assert.deepEqual(schemaErrors(SUNO_TOOL_SCHEMAS["audio-settings"], { id: "x", visibility: "unlisted" }),
    ["$.visibility: not one of public, private"]);
  const { suno, provider } = adapter();
  const { outcome } = await submitAll(provider);
  assert.equal(outcome.kind, "accepted");
  const ids = (outcome as { providerJobId: string }).providerJobId;
  await provider.poll(ids);
  const done = await provider.poll(ids);
  assert.equal(done.kind, "succeeded");
  for (const r of (done as { results: { id: string; seconds: number | null }[] }).results) {
    await provider.publishResult!(ids, r);
    await provider.unpublish!(r.id);
  }
  assert.deepEqual(suno.invalid, []);
  assert.ok(suno.calls.length >= 12);
});

// ------------------------------------------------------------------ the pipeline

Deno.test("suno: submit uploads the take, waits for it, files it, then makes one cover; nothing blocks", async () => {
  const { suno, provider } = adapter();
  const { outcome, outcomes } = await submitAll(provider);
  assert.deepEqual(outcomes.map((o) => o.kind), ["continue", "continue", "continue", "accepted"]);
  const [uploaded, processing, ready] = outcomes as { state: ProviderState; delaySeconds: number }[];
  const upload = [...suno.uploads.keys()][0];
  assert.deepEqual(uploaded.state, { phase: "uploaded", upload_id: upload });
  assert.equal(uploaded.delaySeconds, 5);
  assert.deepEqual(processing.state, { phase: "uploaded", upload_id: upload }, "still processing: the same state");
  assert.deepEqual(ready.state, { phase: "ready", upload_id: upload });
  assert.ok(!JSON.stringify(outcomes).includes("X-Amz"), "the upload link is never kept");

  assert.deepEqual(suno.tools(), [
    "audio-upload-create", "audio-upload-complete", "audio-retrieve", "audio-retrieve", "playlists-add-clips",
    "audio-covers-create",
  ]);
  assert.equal(suno.puts.length, 1);
  assert.equal(suno.puts[0].headers["content-type"], "audio/wav");
  assert.equal(suno.puts[0].headers["authorization"], undefined, "the Suno token never goes to the upload host");
  assert.deepEqual(suno.uploads.get(upload)?.bytes, TAKE);
  assert.deepEqual(suno.playlists.get(SUNO_UPLOADS_PLAYLIST)?.clips, [upload]);

  const cover = suno.calls.find((c) => c.tool === "audio-covers-create")!.args;
  assert.deepEqual(cover, {
    id: upload, idempotency_key: `handstrudel-${JOB}-${upload}-1`, style: "lo-fi, warm keys", title: "HandStrudel AI song",
  });
  assert.ok(!("lyrics" in cover), "no lyrics: an instrumental cover");
  assert.equal(suno.credits(), 10);
  const clips = [...suno.clips.keys()];
  assert.deepEqual(outcome, { kind: "accepted", providerJobId: clips.join(",") });
  // Every request carries the token; there is no session to close.
  assert.ok(suno.mcp.requests.every((r) => r.headers["authorization"] === `Bearer ${SUNO_TEST_TOKEN}`));
  assert.ok(suno.mcp.requests.every((r) => r.headers["mcp-session-id"] === undefined));
});

Deno.test("suno: poll waits for every clip, then answers their metadata for the embed player (no audio)", async () => {
  const { suno, provider } = adapter();
  const { outcome } = await submitAll(provider);
  const ids = (outcome as { providerJobId: string }).providerJobId;
  assert.deepEqual(await provider.poll(ids), { kind: "pending" });
  const done = await provider.poll(ids);
  const [a, b] = [...suno.clips.keys()];
  assert.deepEqual(done, {
    kind: "succeeded",
    results: [
      { id: a, seconds: 55.16, embed: { title: "HandStrudel AI song", style: "lo-fi, warm keys",
                                         songUrl: `https://suno.com/song/${a}`, coverImageUrl: `https://cdn2.suno.ai/image_${a}.jpeg` } },
      { id: b, seconds: 137.12, embed: { title: "HandStrudel AI song", style: "lo-fi, warm keys",
                                          songUrl: `https://suno.com/song/${b}`, coverImageUrl: `https://cdn2.suno.ai/image_${b}.jpeg` } },
    ],
  });
  await assert.rejects(provider.fetchResult(ids, a, { maxBytes: 1, timeoutMs: 1 }), /suno_results_are_embedded/);
});

Deno.test("suno: a clip that ends in error is left out; all in error fails the job", async () => {
  const { suno, provider } = adapter();
  suno.behaviour.secondClipError = true;
  suno.behaviour.clipPolls = 0;
  const { outcome } = await submitAll(provider);
  const ids = (outcome as { providerJobId: string }).providerJobId;
  const done = await provider.poll(ids);
  assert.equal(done.kind, "succeeded");
  assert.deepEqual((done as { results: { id: string }[] }).results.map((r) => r.id), [ids.split(",")[0]]);
  assert.deepEqual(await provider.poll("zz000001-0000-4000-8000-000000000000"), { kind: "failed", reason: "error" }, "unknown clip");
  assert.deepEqual(await provider.poll("not a clip id!"), { kind: "failed", reason: "error" });
});

Deno.test("suno: links from Suno are kept only on its own hosts", () => {
  const clip = clipOf({
    id: "c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b", status: "complete", title: " t ", metadata: { duration: 55.16, style: "s" },
    song_url: "https://evil.example/song/c7208d82", cover_image_url: "https://cdn2.suno.ai.evil.example/x.jpeg",
  });
  assert.deepEqual(clip?.embed, { title: "t", style: "s", songUrl: null, coverImageUrl: null });
  const ok = clipOf({
    id: "c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b", status: "complete", metadata: {},
    song_url: "https://suno.com/song/c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b",
    cover_image_url: "https://cdn2.suno.ai/image_c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b.jpeg?token=x",
  });
  assert.equal(ok?.embed.songUrl, "https://suno.com/song/c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b");
  assert.equal(ok?.embed.coverImageUrl, null, "no query strings");
  assert.equal(ok?.seconds, null);
  assert.equal(clipOf({ id: "../x", status: "complete" }), null);
  assert.deepEqual(toolJson({ content: [{ type: "text", text: "hello" }, { type: "text", text: "{\"a\":1}" }], structuredContent: null, isError: false }), { a: 1 });
});

Deno.test("suno: an upload link off the allow-list (or not https) is never used", async () => {
  for (const hosts of [["other-bucket.s3.amazonaws.com"], ["amazonaws.com"]]) {
    const { suno, provider } = adapter(fakeSunoServer(), settingsConfig({ uploadHosts: hosts }));
    assert.deepEqual(await provider.submit(request(), null), { kind: "not_accepted" });
    assert.equal(suno.puts.length, 0, hosts.join());
    assert.ok(!suno.tools().includes("audio-upload-complete"));
  }
});

Deno.test("suno: failures before the cover cost nothing and are not_accepted (or a restart)", async () => {
  let { suno, provider } = adapter();
  suno.behaviour.putStatus = 500;
  assert.deepEqual(await provider.submit(request(), null), { kind: "not_accepted" });

  ({ suno, provider } = adapter());
  suno.behaviour.completeConflict = true; // 409: the first complete is still starting it
  const first = await provider.submit(request(), null);
  assert.equal(first.kind, "continue");

  // The upload is gone at Suno: start again from nothing.
  ({ suno, provider } = adapter());
  assert.deepEqual(await provider.submit(request(), { phase: "uploaded", upload_id: "aa00ffff-0000-4000-8000-000000000000" }),
    { kind: "continue", state: {}, delaySeconds: 1 });
  assert.deepEqual(await provider.submit(request(), { phase: "ready", upload_id: "aa00ffff-0000-4000-8000-000000000000" }),
    { kind: "continue", state: {}, delaySeconds: 1 });
  assert.equal(suno.credits(), 0);

  // A state that is not ours starts over.
  ({ suno, provider } = adapter());
  assert.equal((await provider.submit(request(), { phase: "ready", upload_id: "../../x" })).kind, "continue");
  assert.equal(suno.tools()[0], "audio-upload-create");
});

Deno.test("suno: playlist failures never fail a job", async () => {
  // Configured playlists that Suno refuses, then no playlists configured and none findable or creatable.
  for (const config of [settingsConfig(), settingsConfig({ songsPlaylistId: null, uploadsPlaylistId: null })]) {
    const { suno, provider } = adapter(fakeSunoServer(), config);
    suno.behaviour.playlistsFail = true;
    const { outcome } = await submitAll(provider);
    assert.equal(outcome.kind, "accepted");
    const ids = (outcome as { providerJobId: string }).providerJobId;
    await provider.poll(ids);
    const done = await provider.poll(ids) as { results: { id: string; seconds: number | null }[] };
    assert.deepEqual(await provider.publishResult!(ids, done.results[0]), { kind: "published" });
    await provider.unpublish!(done.results[0].id);
    assert.equal(suno.clips.get(done.results[0].id)?.visibility, "private");
  }
});

Deno.test("suno: without playlist ids in the settings, finds them by name, or creates them once", async () => {
  let { suno, provider } = adapter(fakeSunoServer(), settingsConfig({ songsPlaylistId: null, uploadsPlaylistId: null }));
  await submitAll(provider);
  assert.ok(suno.tools().includes("playlists-list"));
  assert.ok(!suno.tools().includes("playlists-create"), "the existing one is found by name");
  assert.equal(suno.playlists.get(SUNO_UPLOADS_PLAYLIST)?.clips.length, 1);

  ({ suno, provider } = adapter(fakeSunoServer(), settingsConfig({ songsPlaylistId: null, uploadsPlaylistId: null })));
  suno.playlists.clear();
  await submitAll(provider);
  await submitAll(provider);
  assert.equal(suno.tools().filter((t) => t === "playlists-create").length, 1, "created once, then remembered");
  const made = [...suno.playlists.values()];
  assert.deepEqual(made.map((p) => [p.name, p.visibility, p.clips.length]), [["HandStrudel Uploads", "private", 2]]);
});

// ------------------------------------------------------------------ the costly call and its errors

Deno.test("suno: covers-create answers map onto the provider outcomes", async () => {
  const cases: [ReturnType<typeof sunoError>, SubmitOutcome][] = [
    [sunoError(400, "invalid_request"), { kind: "rejected" }],
    [sunoError(402, "insufficient_credits"), { kind: "not_accepted", reason: "no_credit" }],
    [sunoError(403, "feature_not_on_plan"), { kind: "not_accepted", reason: "unavailable" }],
    [sunoError(429, "quota_exceeded"), { kind: "not_accepted", reason: "quota" }],
    [sunoError(429, "quota_exceeded", true), { kind: "not_accepted", reason: "quota" }],
    [sunoError(429, "rate_limited"), { kind: "not_accepted", retryAfterSeconds: 60 }],
    [sunoError(409, "conflict"), { kind: "not_accepted", retryAfterSeconds: 10 }],
    [sunoError(404, "not_found"), { kind: "continue", state: {}, delaySeconds: 1 }],
    // 503: the source is still finishing (the tool's own description); nothing was made.
    [sunoError(503, "unavailable"), { kind: "not_accepted", retryAfterSeconds: 30 }],
  ];
  for (const [answer, expected] of cases) {
    // Drive to the ready phase, then force the answer of the costly call.
    const { suno, provider } = adapter();
    const st = await readyState(provider);
    suno.behaviour.cover.push(answer);
    assert.deepEqual(await provider.submit(request(), st), expected, JSON.stringify(answer.content));
    assert.equal(suno.credits(), 0);
  }
  // Other 5xx and anything unknown may have made the cover: unknown (throws), for recover to settle.
  for (const answer of [sunoError(502, "bad_gateway"), sunoText({ surprise: true }), sunoError(500, "boom", true)]) {
    const { suno, provider } = adapter();
    const st = await readyState(provider);
    suno.behaviour.cover.push(answer);
    await assert.rejects(provider.submit(request(), st), ProviderCallError);
  }
});

/** The state after upload, processing and filing: the next submit makes the cover. */
async function readyState(provider: AISongProvider, attempt = 1): Promise<ProviderState> {
  let st: ProviderState | null = null;
  for (let i = 0; i < 3; i++) st = (await provider.submit(request(attempt), st) as { state: ProviderState }).state;
  assert.equal(st?.phase, "ready");
  return st as ProviderState;
}

Deno.test("suno: an answer lost after the cover was made is unknown; recover repeats the same key and finds it", async () => {
  const { suno, provider } = adapter();
  let st: ProviderState | null = null;
  for (let i = 0; i < 3; i++) st = (await provider.submit(request(1), st) as { state: ProviderState }).state;
  suno.behaviour.cover.push("lost");
  await assert.rejects(provider.submit(request(1), st));
  assert.equal(suno.credits(), 10, "made once");

  const found = await provider.recover(JOB, { state: st, attempt: 1, stylePrompt: "lo-fi, warm keys", instrumental: true });
  assert.deepEqual(found, { providerJobId: [...suno.clips.keys()].join(",") });
  assert.equal(suno.credits(), 10, "the same key answered the first cover: no second charge");
  const keys = suno.calls.filter((c) => c.tool === "audio-covers-create").map((c) => c.args.idempotency_key);
  const upload = String(st!.upload_id);
  assert.deepEqual(keys, [`handstrudel-${JOB}-${upload}-1`, `handstrudel-${JOB}-${upload}-1`]);

  // Recover only ever repeats the costly step; before it nothing can have been made.
  const before = suno.calls.length;
  assert.deepEqual(await provider.recover(JOB, { state: { phase: "uploaded", upload_id: upload }, attempt: 1, stylePrompt: "x", instrumental: true }),
                   { nothingStarted: true });
  assert.deepEqual(await provider.recover(JOB, { state: null, attempt: 1, stylePrompt: "x", instrumental: true }),
                   { nothingStarted: true });
  assert.equal(suno.calls.length, before, "and nothing is asked of Suno for it");
  assert.equal(await provider.recover(JOB), null, "without the context nothing is known");
  // A definite refusal on recovery: nothing was made (a made cover would be answered instead).
  suno.behaviour.cover.push(sunoError(402, "insufficient_credits"));
  assert.deepEqual(await provider.recover(JOB, { state: st, attempt: 2, stylePrompt: "x", instrumental: true }), { nothingStarted: true });
  suno.behaviour.cover.push(sunoError(503, "unavailable"));
  assert.deepEqual(await provider.recover(JOB, { state: st, attempt: 2, stylePrompt: "x", instrumental: true }), { nothingStarted: true });
});

Deno.test("suno: a take uploaded again after a 404 gets a new key, so a key is never reused with other arguments", async () => {
  const { suno, provider } = adapter();
  const first = await readyState(provider);
  suno.behaviour.cover.push(sunoError(404, "not_found"));
  const restart = await provider.submit(request(1), first);
  assert.deepEqual(restart, { kind: "continue", state: {}, delaySeconds: 1 });
  // `continue` takes the attempt back: the worker's next tries are attempt 1 again.
  const second = await readyState(provider);
  assert.notEqual(second.upload_id, first.upload_id);
  assert.equal((await provider.submit(request(1), second)).kind, "accepted");
  const covers = suno.calls.filter((c) => c.tool === "audio-covers-create").map((c) => c.args);
  assert.equal(covers.length, 2);
  assert.notEqual(covers[0].idempotency_key, covers[1].idempotency_key);
  assert.deepEqual(covers.map((c) => [c.id, c.idempotency_key]), [
    [first.upload_id, `handstrudel-${JOB}-${first.upload_id}-1`],
    [second.upload_id, `handstrudel-${JOB}-${second.upload_id}-1`],
  ]);
  assert.ok(covers.every((c) => String(c.idempotency_key).length <= 255));
});

Deno.test("suno: a retry after a definite refusal is a new attempt with a new key; a 503 is never retried with a new key", async () => {
  const { suno, provider } = adapter();
  let st: ProviderState | null = null;
  for (let i = 0; i < 3; i++) st = (await provider.submit(request(1), st) as { state: ProviderState }).state;
  suno.behaviour.cover.push(sunoError(429, "rate_limited"));
  assert.equal((await provider.submit(request(1), st)).kind, "not_accepted");
  // The worker's next try counts as attempt 2, with the same state (not_accepted keeps it).
  assert.equal((await provider.submit(request(2), st)).kind, "accepted");
  const keys = suno.calls.filter((c) => c.tool === "audio-covers-create").map((c) => c.args.idempotency_key);
  const upload = String(st!.upload_id);
  assert.deepEqual(keys, [idempotencyKey(JOB, upload, 1), idempotencyKey(JOB, upload, 2)]);
  assert.equal(idempotencyKey(JOB.toUpperCase(), upload, 0), `handstrudel-${JOB}-${upload}-1`);
});

// ------------------------------------------------------------------ publishing and unpublishing

Deno.test("suno: publishResult makes the clip public, not remixable, and adds it to the songs playlist", async () => {
  const { suno, provider } = adapter();
  const { outcome } = await submitAll(provider);
  const ids = (outcome as { providerJobId: string }).providerJobId;
  const [a] = ids.split(",");
  // Not streaming yet: 409, look again soon.
  assert.deepEqual(await provider.publishResult!(ids, { id: a, seconds: null }), { kind: "pending", retryAfterSeconds: 10 });
  await provider.poll(ids);
  await provider.poll(ids);
  suno.behaviour.publishPending = 1;
  assert.deepEqual(await provider.publishResult!(ids, { id: a, seconds: null }), { kind: "pending", retryAfterSeconds: 15 });
  assert.deepEqual(suno.playlists.get(SUNO_SONGS_PLAYLIST)?.clips, [], "not on the playlist until public");
  assert.deepEqual(await provider.publishResult!(ids, { id: a, seconds: null }), { kind: "published" });
  assert.equal(suno.clips.get(a)?.visibility, "public");
  assert.equal(suno.clips.get(a)?.canRemix, false);
  assert.deepEqual(suno.playlists.get(SUNO_SONGS_PLAYLIST)?.clips, [a]);
  const settings = suno.calls.filter((c) => c.tool === "audio-settings").map((c) => c.args);
  assert.ok(settings.every((s) => s.visibility === "public" && s.can_remix === false && s.id === a));

  // Limits: the 100-a-day publish quota and rate limits wait; anything else is a failure.
  for (const [answer, expected] of [
    [sunoError(429, "quota_exceeded"), { kind: "pending", retryAfterSeconds: 900 }],
    [sunoError(429, "rate_limited"), { kind: "pending", retryAfterSeconds: 60 }],
    [sunoError(503, "unavailable"), { kind: "pending", retryAfterSeconds: 30 }],
  ] as const) {
    suno.behaviour.settings.push(answer);
    assert.deepEqual(await provider.publishResult!(ids, { id: a, seconds: null }), expected);
  }
  suno.behaviour.settings.push(sunoError(403, "forbidden"));
  await assert.rejects(provider.publishResult!(ids, { id: a, seconds: null }), ProviderCallError);
  await assert.rejects(provider.publishResult!(ids, { id: "../etc", seconds: null }), ProviderCallError);
});

Deno.test("suno: unpublish makes the clip private and takes it off the songs playlist; a gone clip counts as done", async () => {
  const { suno, provider } = adapter();
  const { outcome } = await submitAll(provider);
  const ids = (outcome as { providerJobId: string }).providerJobId;
  const [a] = ids.split(",");
  await provider.poll(ids);
  await provider.poll(ids);
  await provider.publishResult!(ids, { id: a, seconds: null });
  await provider.unpublish!(a);
  assert.equal(suno.clips.get(a)?.visibility, "private");
  assert.deepEqual(suno.playlists.get(SUNO_SONGS_PLAYLIST)?.clips, []);
  await provider.unpublish!("cc00ffff-0000-4000-8000-000000000000");
  suno.behaviour.settings.push(sunoError(503, "unavailable"));
  await assert.rejects(provider.unpublish!(a), ProviderCallError, "retried later by the queue");
});

// ------------------------------------------------------------------ authentication on the wire

Deno.test("suno: with the stored sign-in, an expired token is refreshed first; a 401 refreshes once and retries", async () => {
  const clock = new Clock();
  const store = new MemorySunoStore(clock);
  store.store("client-1", "refresh-1", "access-old", 900);
  let valid = "access-old";
  const suno = fakeSunoServer({ token: () => valid });
  const tokenCalls: string[] = [];
  const fetchAll = (async (input: RequestInfo | URL, init?: RequestInit) => {
    if (new URL(String(input)).hostname === "studio-api-prod.suno.com") {
      const form = new URLSearchParams(String(init?.body));
      tokenCalls.push(`${form.get("grant_type")} ${form.get("refresh_token")} ${form.get("resource")}`);
      valid = `access-${tokenCalls.length + 1}`;
      return new Response(JSON.stringify({ access_token: valid, expires_in: 900, refresh_token: `refresh-${tokenCalls.length + 1}` }),
        { status: 200, headers: { "Content-Type": "application/json" } });
    }
    return suno.fetch(input, init);
  }) as typeof fetch;
  const provider = sunoProvider({ fetch: fetchAll, now: clock.now, auth: oauthAuth({ store, fetch: fetchAll, now: clock.now }),
                                  config: async () => settingsConfig() });
  assert.equal((await provider.submit(request(), null)).kind, "continue");
  assert.deepEqual(tokenCalls, [], "a fresh token is used as stored");

  clock.advance(15 * 60_000);
  assert.equal((await provider.submit(request(), null)).kind, "continue");
  assert.deepEqual(tokenCalls, ["refresh_token refresh-1 https://api.suno.com/mcp"]);
  assert.equal(store.row?.refreshToken, "refresh-2", "the rotated refresh token is kept");

  // Suno stops taking the stored token early: one refresh, one retry.
  valid = "access-somewhere-else";
  assert.equal((await provider.submit(request(), null)).kind, "continue");
  assert.equal(tokenCalls.length, 2);
  assert.ok(store.calls.includes("invalidate"));
});

Deno.test("suno: a broken sign-in makes submit not_accepted as unavailable, before anything is sent", async () => {
  const clock = new Clock();
  const store = new MemorySunoStore(clock);
  store.store("client-1", "refresh-1", null, 0);
  store.row!.status = "broken";
  const suno = fakeSunoServer();
  const provider = sunoProvider({ fetch: suno.fetch, now: clock.now, auth: oauthAuth({ store, fetch: suno.fetch, now: clock.now }) });
  assert.equal(await provider.ready(), false);
  assert.deepEqual(await provider.submit(request(), null), { kind: "not_accepted", reason: "unavailable" });
  assert.deepEqual(await provider.submit(request(), { phase: "ready", upload_id: "aa000001-0000-4000-8000-000000000000" }),
    { kind: "not_accepted", reason: "unavailable" });
  assert.equal(suno.mcp.requests.length, 0);
});

Deno.test("suno: error kinds come from the JSON, the prose, or a JSON-RPC error's detail word", () => {
  const r = (text: string) => ({ content: [{ type: "text", text }], structuredContent: null, isError: true });
  assert.equal(sunoErrorKind(r('{"status":429,"code":"quota_exceeded"}')), "quota");
  assert.equal(sunoErrorKind(r('{"error":{"status":429,"code":"rate_limited"}}')), "rate_limited");
  assert.equal(sunoErrorKind(r("HTTP 402: not enough credits")), "no_credit");
  assert.equal(sunoErrorKind(r("Suno answered 409, try again")), "conflict");
  assert.equal(sunoErrorKind(r("Suno answered 503")), "busy");
  assert.equal(sunoErrorKind(r("Suno answered 502")), "later");
  assert.equal(sunoErrorKind(r("something odd")), "unknown");
  assert.equal(sunoErrorKind(new ProviderCallError("rpc_error", { transient: false, detail: "quota_exceeded" })), "quota");
  assert.equal(sunoErrorKind(new ProviderCallError("rpc_error", { transient: false, detail: "status_402" })), "no_credit");
  assert.equal(sunoErrorKind(new ProviderCallError("http_status", { transient: false, http: 404 })), "not_found");
});

Deno.test("suno: the token, the upload link and the prompt never appear in an error", async () => {
  const { suno, provider } = adapter();
  let st: ProviderState | null = null;
  for (let i = 0; i < 3; i++) st = (await provider.submit(request(), st) as { state: ProviderState }).state;
  suno.behaviour.cover.push(sunoError(500, "unavailable"));
  const error = await provider.submit(request(), st).then(() => null, (e) => e as Error);
  const text = `${error?.message} ${error?.stack} ${JSON.stringify(error)}`;
  for (const secret of [SUNO_TEST_TOKEN, "X-Amz", "lo-fi, warm keys"]) assert.ok(!text.includes(secret), secret);
});
