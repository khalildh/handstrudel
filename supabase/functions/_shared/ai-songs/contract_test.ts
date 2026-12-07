import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { type Authenticate, envelope, handleRequest, parseCreate } from "./api.ts";
import { embedVersion, testApi, type TestApi, USER } from "./test-support.ts";
import { sourceKey } from "./types.ts";

const FILE = new URL("./contract-v1.json", import.meta.url);
const raw = readFileSync(FILE);
const fixtures = JSON.parse(raw.toString("utf8")) as Record<string, unknown>;
const ID = "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11";

/** Every key path in a value; array items share one path. Null leaves end a path. */
function paths(value: unknown, prefix = "$", out = new Set<string>()): Set<string> {
  if (Array.isArray(value)) {
    for (const item of value) paths(item, `${prefix}[]`, out);
  } else if (value && typeof value === "object") {
    for (const [key, child] of Object.entries(value)) {
      out.add(`${prefix}.${key}`);
      paths(child, `${prefix}.${key}`, out);
    }
  }
  return out;
}

function sameShape(actual: unknown, fixture: string) {
  assert.deepEqual([...paths(actual)].sort(), [...paths(fixtures[fixture])].sort(), fixture);
}

const signedIn: Authenticate = async () => ({ id: USER });

async function post(t: TestApi, body: unknown) {
  const res = await handleRequest(new Request("https://functions.test/ai-songs", { method: "POST", body: JSON.stringify(body) }),
    signedIn, () => t.deps, t.deps.log);
  return { status: res.status, json: await res.json() };
}

function wav(): Uint8Array {
  const frames = 10 * 44_100;
  const bytes = new Uint8Array(44 + frames * 4);
  const dv = new DataView(bytes.buffer);
  const text = (o: number, s: string) => [...s].forEach((c, i) => (bytes[o + i] = c.charCodeAt(0)));
  text(0, "RIFF"); dv.setUint32(4, 36 + frames * 4, true); text(8, "WAVE"); text(12, "fmt ");
  dv.setUint32(16, 16, true); dv.setUint16(20, 1, true); dv.setUint16(22, 2, true); dv.setUint32(24, 44_100, true);
  dv.setUint32(28, 44_100 * 4, true); dv.setUint16(32, 4, true); dv.setUint16(34, 16, true);
  text(36, "data"); dv.setUint32(40, frames * 4, true);
  return bytes;
}

Deno.test("contract: the fixture file has the bytes of Appendix A", () => {
  assert.equal(raw.byteLength, 24587);
  assert.equal(createHash("sha256").update(raw).digest("hex"), "4a0425e20dce58d3919527da8c7b15a2b077c6363de6175d599bec944f192ba2");
  assert.equal(fixtures.contract, 1);
});

Deno.test("contract: every request fixture passes the handler's body check", () => {
  for (const name of ["create_request", "create_request_own_style", "submit_request", "get_request", "list_request",
                      "delete_request", "report_request"]) {
    const { action, body } = envelope(fixtures[name]);
    if (action === "create") parseCreate(body, { id: USER });
  }
});

Deno.test("contract: request fixtures are answered, not refused for their shape", async () => {
  const t = testApi();
  t.db.add({ id: ID, sourceId: "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10" });
  for (const name of ["get_request", "list_request", "report_request", "submit_request", "delete_request",
                      "create_request", "create_request_own_style"]) {
    const r = await post(t, fixtures[name]);
    assert.equal(r.status, 200, `${name}: ${JSON.stringify(r.json)}`);
  }
});

Deno.test("contract: create, replay and submit answers have the fixtures' key sets", async () => {
  const t = testApi();
  const body = wav();
  const request = { ...(fixtures.create_request as Record<string, unknown>) };
  request.source = { ...(request.source as Record<string, unknown>), bytes: body.byteLength, seconds: 10 };
  const created = await post(t, request);
  sameShape(created.json, "create_response");
  const id = created.json.job.id;
  t.storage.upload(sourceKey(id, "wav"), body, "audio/wav");
  const submitted = await post(t, { v: 1, action: "submit", id });
  assert.equal(submitted.json.job.status, "queued");
  sameShape(submitted.json, "submit_response");
  const replay = await post(t, request);
  assert.equal(replay.json.upload, null);
  sameShape(replay.json, "create_response_replay_after_upload");
});

Deno.test("contract: get, list, delete, report and error answers have the fixtures' key sets", async () => {
  const t = testApi();
  const ready = t.db.add({ id: ID });
  sameShape((await post(t, { v: 1, action: "get", id: ready.id })).json, "get_response_ready");
  ready.versions[1].reported = true;
  const oneReported = (await post(t, { v: 1, action: "get", id: ready.id })).json;
  sameShape(oneReported, "get_response_ready_one_reported");
  assert.equal(oneReported.job.versions[1].url, null);
  // An embed (Suno) job: no file links, its player in `playback` (15.10); a reported version has none.
  const embed = t.db.add({ versions: [embedVersion(1, "c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b", 55.16),
                                      embedVersion(2, "8e75a127-da75-401d-b7a7-c90bc567ad2a", 137.12)] });
  await t.deps.db.report(USER, embed.id, 2, "offensive", null);
  const embedGet = (await post(t, { v: 1, action: "get", id: embed.id })).json;
  sameShape(embedGet, "get_response_ready_embed");
  assert.deepEqual(embedGet.job.versions.map((v: { url: unknown; playback: unknown }) => [v.url, v.playback]), [
    [null, { kind: "embed", embed_url: "https://suno.com/embed/c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b" }],
    [null, { kind: "embed", embed_url: null }],
  ]);
  assert.deepEqual(embedGet.job.versions.map((v: { clip_id: unknown }) => v.clip_id),
    ["c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b", null], "nor the clip id the player link could be rebuilt from");
  assert.ok(!t.storage.calls.some((c) => c.includes(embed.id)), "nothing presigned for an embed job");
  const fixtureVersions = (fixtures.get_response_ready_embed as { job: { versions: unknown[] } }).job.versions;
  assert.deepEqual(embedGet.job.versions.map((v: Record<string, unknown>) => Object.keys(v).sort()),
    fixtureVersions.map((v) => Object.keys(v as object).sort()));
  const making = t.db.add({ status: "generating" });
  sameShape((await post(t, { v: 1, action: "get", id: making.id })).json, "get_response_generating");
  const failed = t.db.add({ status: "failed", failure: "rejected", preset: null, label: "Your own", text: "dreamy synth pop" });
  sameShape((await post(t, { v: 1, action: "get", id: failed.id })).json, "get_response_failed");
  sameShape((await post(t, { v: 1, action: "list", limit: 1, before: null })).json, "list_response");
  const empty = testApi();
  sameShape((await post(empty, { v: 1, action: "list", limit: 20, before: null })).json, "list_response_empty");
  sameShape((await post(t, { v: 1, action: "report", id: ready.id, version: 1, reason: "offensive", note: null })).json,
    "report_response");
  sameShape((await post(t, { v: 1, action: "delete", id: failed.id })).json, "delete_response");
  t.db.refuse = "ALLOWANCE_USED";
  const refused = await post(t, { ...(fixtures.create_request as object), request_id: "7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e99" });
  assert.deepEqual(refused.json, fixtures.error_response);
  assert.equal(refused.status, 429);
});

// The free creation (15.12): two additive status keys, signed in only, the same set in every
// signed-in answer (the SQL key set is pinned by ai_songs.test.sql and ai_songs_free_trial.test.sql).
const SIGNED_IN_STATUS_KEYS = ["active_job", "allowance", "available", "consent", "contract", "copy", "daily_capacity",
  "daily_resets_at", "free_remaining", "library", "plus_active", "poll_seconds", "requires_plus", "save", "share",
  "signed_in", "source", "style", "vocals"];

Deno.test("contract: every signed-in status fixture has the nineteen keys, free_remaining and plus_active included", () => {
  const signedIn = Object.keys(fixtures).filter((name) => name.startsWith("status_signed_in"));
  assert.deepEqual(signedIn, ["status_signed_in_first_use", "status_signed_in", "status_signed_in_making",
    "status_signed_in_off_with_library", "status_signed_in_free_trial", "status_signed_in_free_used",
    "status_signed_in_plus_member"]);
  for (const name of signedIn) {
    const status = fixtures[name] as Record<string, unknown>;
    assert.deepEqual(Object.keys(status).sort(), SIGNED_IN_STATUS_KEYS, name);
    assert.ok(Number.isInteger(status.free_remaining) && (status.free_remaining as number) >= 0, name);
    assert.equal(typeof status.plus_active, "boolean", name);
    if (status.requires_plus === false) assert.equal(status.free_remaining, 0, `${name}: nothing is free without the requirement`);
  }
  for (const name of ["status_signed_out_unavailable", "status_signed_out_available"]) {
    const status = fixtures[name] as Record<string, unknown>;
    assert.ok(!("free_remaining" in status) && !("plus_active" in status), `${name} keeps its exact keys`);
  }
  const trial = fixtures.status_signed_in_free_trial as Record<string, unknown>;
  assert.deepEqual([trial.requires_plus, trial.free_remaining, trial.plus_active], [true, 1, false]);
  const member = fixtures.status_signed_in_plus_member as Record<string, unknown>;
  assert.deepEqual([member.requires_plus, member.free_remaining, member.plus_active], [true, 0, true]);
});

Deno.test("contract: PLUS_REQUIRED after the free creation is the fixture's error answer", async () => {
  const t = testApi();
  t.db.settings.requiresPlus = true;
  t.db.settings.freeCreations = 1;
  t.db.add({ status: "ready" });
  t.plus.rcBody = { subscriber: { entitlements: {} } };
  const refused = await post(t, { ...(fixtures.create_request as object), request_id: "7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e98" });
  assert.deepEqual(refused.json, fixtures.error_response_plus_required);
  assert.equal(refused.status, 403);
});
