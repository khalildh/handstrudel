import assert from "node:assert/strict";
import { FAKE_EMBED_CLIPS, fakeProvider } from "./provider-fake.ts";
import { providerFor } from "./providers.ts";
import { readWav } from "./source-audio.ts";
import type { AISongRequest } from "./types.ts";

const JOB = "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11";
const LIMITS = { maxBytes: 26_214_400, timeoutMs: 45_000 };

function setup() {
  let t = 1_765_000_000_000;
  const clock = { now: () => t, advance: (ms: number) => (t += ms) };
  return { clock, provider: fakeProvider(clock) };
}

const request = (stylePrompt: string, jobId = JOB): AISongRequest => ({
  jobId,
  stylePrompt,
  instrumental: true,
  callbackUrl: null,
  signal: new AbortController().signal,
  source: {
    format: "wav", contentType: "audio/wav", bytes: 2048, seconds: 10,
    read: () => Promise.reject(new Error("the fake never reads")),
    url: () => Promise.reject(new Error("the fake never links")),
  },
});

async function accept(provider: ReturnType<typeof fakeProvider>, prompt: string) {
  const outcome = await provider.submit(request(prompt), null);
  assert.equal(outcome.kind, "accepted");
  return outcome.kind === "accepted" ? outcome.providerJobId : "";
}

Deno.test("fake: is ready, lists no hosts and recovers nothing", async () => {
  const { provider } = setup();
  assert.equal(provider.name, "fake");
  assert.equal(provider.ready(), true);
  assert.deepEqual(provider.resultHosts, []);
  assert.equal(await provider.recover(JOB), null);
});

Deno.test("fake: by default pending for 15 s, then two results a and b", async () => {
  const { provider, clock } = setup();
  const id = await accept(provider, "lo-fi hip hop, mellow");
  assert.match(id, /^fake:default:\d+:0b6f0c1e-/);
  assert.deepEqual(await provider.poll(id), { kind: "pending" });
  clock.advance(14_999);
  assert.deepEqual(await provider.poll(id), { kind: "pending" });
  clock.advance(1);
  assert.deepEqual(await provider.poll(id), { kind: "succeeded", results: [{ id: "a", seconds: 8 }, { id: "b", seconds: 8 }] });
});

Deno.test("fake: fake-one, fake-slow, fake-fail and fake-stuck", async () => {
  const { provider, clock } = setup();
  const one = await accept(provider, "fake-one please");
  const slow = await accept(provider, "fake-slow");
  const fail = await accept(provider, "Fake-Fail");
  const stuck = await accept(provider, "fake-stuck");
  clock.advance(15_000);
  assert.deepEqual(await provider.poll(one), { kind: "succeeded", results: [{ id: "a", seconds: 8 }] });
  assert.deepEqual(await provider.poll(slow), { kind: "pending" });
  assert.deepEqual(await provider.poll(fail), { kind: "failed", reason: "error" });
  clock.advance(105_000);
  assert.equal((await provider.poll(slow)).kind, "succeeded");
  clock.advance(10 * 60 * 60_000);
  assert.deepEqual(await provider.poll(stuck), { kind: "pending" });
});

Deno.test("fake: fake-embed answers two embed results like Suno's, published and unpublished offline", async () => {
  const { provider, clock } = setup();
  const id = await accept(provider, "fake-embed dreamy");
  clock.advance(15_000);
  const done = await provider.poll(id);
  assert.equal(done.kind, "succeeded");
  const results = done.kind === "succeeded" ? done.results : [];
  assert.deepEqual(results.map((r) => r.id), [...FAKE_EMBED_CLIPS]);
  assert.equal(results[0].embed?.songUrl, `https://suno.com/song/${FAKE_EMBED_CLIPS[0]}`);
  assert.deepEqual(await provider.publishResult!(id, results[0]), { kind: "published" });
  await provider.unpublish!(FAKE_EMBED_CLIPS[1]);
  await assert.rejects(provider.publishResult!(id, { id: "a", seconds: 8 }));
  // The default scenarios stay audio: no embed metadata.
  const audio = await accept(provider, "lo-fi");
  clock.advance(15_000);
  const plain = await provider.poll(audio);
  assert.ok(plain.kind === "succeeded" && plain.results.every((r) => r.embed === undefined));
});

Deno.test("fake: fake-reject, fake-busy and fake-steps", async () => {
  const { provider } = setup();
  assert.deepEqual(await provider.submit(request("fake-reject"), null), { kind: "rejected" });
  assert.deepEqual(await provider.submit(request("fake-busy"), null), { kind: "not_accepted" });
  assert.deepEqual(await provider.submit(request("fake-busy"), null), { kind: "not_accepted" });
  const first = await provider.submit(request("fake-steps"), null);
  assert.deepEqual(first, { kind: "continue", state: { step: 1 }, delaySeconds: 1 });
  const second = await provider.submit(request("fake-steps"), { step: 1 });
  assert.deepEqual(second, { kind: "continue", state: { step: 2 }, delaySeconds: 1 });
  const third = await provider.submit(request("fake-steps"), { step: 2 });
  assert.equal(third.kind, "accepted");
});

Deno.test("fake: two jobs submitted in the same millisecond get different ids", async () => {
  const { provider } = setup();
  const a = await provider.submit(request("pop", "0b6f0c1e-6a55-4d0e-9a53-000000000001"), null);
  const b = await provider.submit(request("pop", "0b6f0c1e-6a55-4d0e-9a53-000000000002"), null);
  assert.ok(a.kind === "accepted" && b.kind === "accepted");
  if (a.kind === "accepted" && b.kind === "accepted") assert.notEqual(a.providerJobId, b.providerJobId);
});

Deno.test("fake: results are 8 s mono 16-bit 22.05 kHz WAVs, readable by source-audio's reader", async () => {
  const { provider } = setup();
  const id = await accept(provider, "pop");
  const a = await provider.fetchResult(id, "a", LIMITS);
  const b = await provider.fetchResult(id, "b", LIMITS);
  assert.equal(a.byteLength, 44 + 8 * 22_050 * 2);
  assert.notDeepEqual(a, b);
  const info = readWav(a);
  assert.ok(info);
  assert.equal(info?.channels, 1);
  assert.equal(info?.sampleRate, 22_050);
  assert.equal(info?.bitsPerSample, 16);
  assert.equal(info?.pcm16, true);
  assert.equal(info?.seconds, 8);
  await assert.rejects(provider.fetchResult(id, "c", LIMITS));
  await assert.rejects(provider.fetchResult(id, "a", { maxBytes: 1000, timeoutMs: 1 }));
  await assert.rejects(provider.poll("https://elsewhere"));
});

Deno.test("providers: none and unknown names are null; fake and suno resolve", () => {
  const env = { get: () => undefined };
  const deps = { fetch: (() => Promise.reject(new Error("no network"))) as typeof fetch, now: () => 0 };
  assert.equal(providerFor("none", env, deps), null);
  assert.equal(providerFor("other", env, deps), null);
  assert.equal(providerFor(null, env, deps), null);
  assert.equal(providerFor("fake", env, deps)?.name, "fake");
  assert.equal(providerFor("suno", env, deps)?.name, "suno");
});
