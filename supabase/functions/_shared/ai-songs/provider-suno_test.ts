import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { providerFor } from "./providers.ts";
import {
  bindingsComplete, IMPLEMENTED, SUNO_MCP_BINDINGS, type SunoMcpBindings, sunoEndpoint, sunoProvider, sunoReady,
} from "./provider-suno.ts";
import { safeDownload, UnsafeLinkError } from "./safe-fetch.ts";
import {
  FAKE_MCP_KEY, TEST_MCP_HOST, TEST_MP3, TEST_RESULT_HOST, testGenerationServer, testSunoBindings,
} from "./test-support.ts";
import type { AISongRequest, DownloadLimits, ProviderDeps } from "./types.ts";

const JOB = "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11";
const MCP_URL = `https://${TEST_MCP_HOST}/mcp`;

function spies() {
  const calls: string[] = [];
  return {
    calls,
    deps: {
      fetch: ((input: RequestInfo | URL) => {
        calls.push(`fetch ${String(input)}`);
        return Promise.reject(new Error("no network"));
      }) as typeof fetch,
      download: (url: string) => {
        calls.push(`download ${url}`);
        return Promise.reject(new Error("no network"));
      },
      now: () => 0,
    },
  };
}

const sourceLinks: number[] = [];
const request = (signal = new AbortController().signal): AISongRequest => ({
  jobId: JOB, stylePrompt: "pop", instrumental: true, callbackUrl: null, signal,
  source: { format: "wav", contentType: "audio/wav", bytes: 2048, seconds: 10,
            read: () => Promise.resolve(new Uint8Array(0)),
            url: (seconds: number) => {
              sourceLinks.push(seconds);
              return Promise.resolve(`https://storage.example.com/ai-songs/${JOB}/source.wav?sig=x`);
            } },
});

// ------------------------------------------------------------------ as it ships

// Shipped state only: replace when SUNO_MCP_BINDINGS is filled and IMPLEMENTED is set (6.8 step 9).
Deno.test("suno: with a key and MCP URL set, the shipped adapter is not ready and calls nothing", async () => {
  const { deps, calls } = spies();
  const provider = sunoProvider("sk-not-a-real-key", deps, { mcpUrl: "https://mcp.example.com/mcp" });
  assert.equal(provider.name, "suno");
  assert.equal(provider.ready(), false);
  assert.deepEqual(provider.resultHosts, []);
  await assert.rejects(provider.submit(request(), null), /not bound/);
  await assert.rejects(provider.poll("x"), /not bound/);
  await assert.rejects(provider.fetchResult("x", "a", { maxBytes: 1, timeoutMs: 1 }), /not bound/);
  assert.equal(await provider.recover(JOB), null);
  assert.deepEqual(calls, []);
});

// Shipped state only: replace this test when IMPLEMENTED is set (docs/ai-songs.md 6.8 step 9).
Deno.test("suno: unbound, providerFor with SUNO_API_KEY and SUNO_MCP_URL set is not ready", () => {
  const values: Record<string, string> = { SUNO_API_KEY: "sk-not-a-real-key", SUNO_MCP_URL: "https://mcp.example.com/mcp" };
  const env = { get: (name: string) => values[name] };
  assert.equal(providerFor("suno", env, spies().deps)?.ready(), false);
});

// Holds forever, implemented or not: no key means no Suno job (docs/ai-songs.md 6.8 step 9).
Deno.test("suno: without SUNO_API_KEY it is not ready", () => {
  assert.equal(sunoProvider(undefined, spies().deps).ready(), false);
  assert.equal(sunoProvider("", spies().deps).ready(), false);
  const noKey = { get: (_name: string) => undefined };
  assert.equal(providerFor("suno", noKey, spies().deps)?.ready(), false);
  const emptyKey = { get: (name: string) => (name === "SUNO_API_KEY" ? "" : undefined) };
  assert.equal(providerFor("suno", emptyKey, spies().deps)?.ready(), false);
});

// Shipped state only: drop with the fixture tests when the binding table is filled (6.8 step 9).
Deno.test("suno: the shipped binding table is unbound and the adapter names no address", () => {
  assert.equal(IMPLEMENTED, false);
  assert.equal(SUNO_MCP_BINDINGS.generate.tool, null);
  assert.equal(SUNO_MCP_BINDINGS.status.tool, null);
  assert.equal(SUNO_MCP_BINDINGS.lookup?.tool ?? null, null);
  assert.equal(SUNO_MCP_BINDINGS.prepare, null);
  assert.deepEqual(SUNO_MCP_BINDINGS.serverHosts, []);
  assert.deepEqual(SUNO_MCP_BINDINGS.resultHosts, []);
  assert.equal(bindingsComplete(SUNO_MCP_BINDINGS), false);
  assert.throws(() => SUNO_MCP_BINDINGS.status.arguments("x"), /not bound/);
  const source = readFileSync(new URL("./provider-suno.ts", import.meta.url), "utf8");
  assert.ok(!/https?:\/\//i.test(source), "no URL");
  assert.ok(!/suno\.(com|ai)/i.test(source), "no Suno host");
  assert.match(source, /export const IMPLEMENTED = false;/);
});

// ------------------------------------------------------------------ the readiness rule

Deno.test("suno: ready needs IMPLEMENTED, a complete binding table, a key and an MCP URL on a listed host", () => {
  const bindings = testSunoBindings();
  const ok = { implemented: true, bindings, apiKey: "k", mcpUrl: MCP_URL };
  assert.equal(sunoReady(ok), true);
  assert.equal(sunoReady({ ...ok, implemented: false }), false);
  assert.equal(sunoReady({ ...ok, apiKey: undefined }), false);
  assert.equal(sunoReady({ ...ok, apiKey: "" }), false);
  assert.equal(sunoReady({ ...ok, mcpUrl: undefined }), false);
  assert.equal(sunoReady({ ...ok, bindings: SUNO_MCP_BINDINGS }), false);
  for (const partial of [
    { generate: { ...bindings.generate, tool: null } },
    { status: { ...bindings.status, tool: "" } },
    { serverHosts: [] },
    { resultHosts: [] },
    { prepare: { tool: null, arguments: () => ({}), state: () => ({}), delaySeconds: 1 } },
  ] as Partial<SunoMcpBindings>[]) {
    assert.equal(sunoReady({ ...ok, bindings: testSunoBindings(partial) }), false, JSON.stringify(Object.keys(partial)));
  }
  // The URL's host must be exactly a listed server host, over https, without tricks.
  for (const url of [`http://${TEST_MCP_HOST}/mcp`, `https://evil.${TEST_MCP_HOST}/mcp`, `https://${TEST_MCP_HOST}.evil.net/mcp`,
                     `https://${TEST_MCP_HOST}:444/mcp`, `https://u:p@${TEST_MCP_HOST}/mcp`, "https://93.184.216.34/mcp"]) {
    assert.equal(sunoEndpoint(url, bindings), null, url);
    assert.equal(sunoReady({ ...ok, mcpUrl: url }), false, url);
  }
  assert.equal(sunoEndpoint(`https://${TEST_MCP_HOST.toUpperCase()}/v2/mcp`, bindings)?.hostname, TEST_MCP_HOST);
});

Deno.test("suno: test bindings alone do not make the shipped adapter ready (IMPLEMENTED is false)", () => {
  const provider = sunoProvider(FAKE_MCP_KEY, spies().deps, { mcpUrl: MCP_URL, bindings: testSunoBindings() });
  assert.equal(provider.ready(), false);
});

// ------------------------------------------------------------------ round trip with a test binding table

function wired(options: Parameters<typeof testGenerationServer>[0] = {}, bindings = testSunoBindings(), key = FAKE_MCP_KEY,
               extra: { callTimeoutMs?: number; stepWindowMs?: number; now?: () => number } = {}) {
  const gen = testGenerationServer(options);
  let hosts: readonly string[] = [];
  const downloadLimits: DownloadLimits[] = [];
  const deps: ProviderDeps = {
    fetch: gen.server.fetch,
    now: extra.now ?? (() => 0),
    download: (url, limits) => {
      downloadLimits.push(limits);
      return safeDownload(gen.cdnFetch, url, hosts, limits);
    },
  };
  const provider = sunoProvider(key, deps, {
    mcpUrl: MCP_URL, bindings, callTimeoutMs: extra.callTimeoutMs, stepWindowMs: extra.stepWindowMs,
  });
  hosts = provider.resultHosts;
  return { ...gen, provider, downloadLimits };
}

for (const respond of ["json", "sse"] as const) {
  Deno.test(`suno: submit, poll and fetchResult round-trip through MCP tools (${respond})`, async () => {
    const { provider, server, jobs, downloads } = wired({ respond });
    assert.equal(provider.submitTimeoutMs, 30_000);
    assert.deepEqual(provider.resultHosts, [TEST_RESULT_HOST]);

    const submitted = await provider.submit(request(), null);
    assert.deepEqual(submitted, { kind: "accepted", providerJobId: "gen-1" });
    assert.deepEqual(jobs.get("gen-1")?.args, {
      reference: JOB, style: "pop", instrumental: true,
      audio_url: `https://storage.example.com/ai-songs/${JOB}/source.wav?sig=x`, upload_id: null,
    });

    assert.deepEqual(await provider.poll("gen-1"), { kind: "pending" });
    assert.deepEqual(await provider.poll("gen-1"),
                     { kind: "succeeded", results: [{ id: "a", seconds: 120 }, { id: "b", seconds: 118 }] });
    const bytes = await provider.fetchResult("gen-1", "b", { maxBytes: 1000, timeoutMs: 1000 });
    assert.deepEqual(bytes, TEST_MP3);

    // One MCP session per provider call, each closed (DELETE with its id) once the call is done.
    const session = ["initialize", "notifications/initialized", "tools/call", "DELETE"];
    assert.equal(server.state.initializeCount, 4);
    assert.deepEqual(server.methods(), [...session, ...session, ...session, ...session]);
    const deletes = server.requests.filter((r) => r.httpMethod === "DELETE").map((r) => r.headers["mcp-session-id"]);
    assert.deepEqual(deletes, ["session-1", "session-2", "session-3", "session-4"]);
    assert.ok(server.requests.every((r) => r.headers["authorization"] === `Bearer ${FAKE_MCP_KEY}`));
    assert.deepEqual(downloads.map((d) => d.url), [`https://${TEST_RESULT_HOST}/clips/gen-1-b.mp3`]);
    assert.equal(downloads[0].headers["authorization"], undefined, "the key never goes to a result host");
  });
}

Deno.test("suno: a prepare step answers continue with its state, then generate uses it", async () => {
  const bindings = testSunoBindings({
    prepare: {
      tool: "test_upload",
      arguments: async (input) => ({ reference: input.jobId, bytes: (await input.source.read()).byteLength }),
      state: (result) => ({ upload_id: String(result.structuredContent?.upload_id) }),
      delaySeconds: 2,
    },
  });
  const { provider, jobs } = wired({}, bindings);
  const first = await provider.submit(request(), null);
  assert.deepEqual(first, { kind: "continue", state: { prepared: { upload_id: "up-1" } }, delaySeconds: 2 });
  assert.equal(jobs.size, 0, "nothing generated yet");
  const second = await provider.submit(request(), first.kind === "continue" ? first.state : null);
  assert.deepEqual(second, { kind: "accepted", providerJobId: "gen-1" });
  assert.equal(jobs.get("gen-1")?.args.upload_id, "up-1");
  assert.equal(jobs.get("gen-1")?.args.audio_url, null);
});

Deno.test("suno: the generate tool's error answers map through the binding", async () => {
  const { provider, behaviour } = wired();
  behaviour.generate = "content";
  assert.deepEqual(await provider.submit(request(), null), { kind: "rejected" });
  behaviour.generate = "busy";
  assert.deepEqual(await provider.submit(request(), null), { kind: "not_accepted", retryAfterSeconds: 45 });
  behaviour.generate = "credits";
  assert.deepEqual(await provider.submit(request(), null), { kind: "not_accepted", reason: "no_credit" });
});

Deno.test("suno: failures where nothing can have started are not_accepted; anything else is unknown (throws)", async () => {
  // Wrong key: the session never opens.
  assert.deepEqual(await wired({}, testSunoBindings(), "sk-wrong").provider.submit(request(), null), { kind: "not_accepted" });
  // A tool name the server does not have: JSON-RPC invalid params, not executed.
  const renamed = testSunoBindings();
  renamed.generate = { ...renamed.generate, tool: "no_such_tool" };
  assert.deepEqual(await wired({}, renamed).provider.submit(request(), null), { kind: "not_accepted" });
  // 429 on the generate call itself.
  const limited = wired();
  limited.server.state.failNextCall = () => new Response("", { status: 429, headers: { "Retry-After": "90" } });
  assert.deepEqual(await limited.provider.submit(request(), null), { kind: "not_accepted", retryAfterSeconds: 90 });
  assert.equal(limited.jobs.size, 0);
  // The session expired (404) on the generate call, and opening a new one failed (503): no
  // generate call ever ran, so this is not_accepted, not unknown.
  const expired = wired();
  expired.server.state.failNextCall = () => new Response("", { status: 404 });
  expired.server.state.failNextInitialize = () => new Response("", { status: 503 });
  assert.deepEqual(await expired.provider.submit(request(), null), { kind: "not_accepted" });
  assert.equal(expired.jobs.size, 0);
  // The same expiry with a working re-open just generates.
  const reopened = wired();
  reopened.server.state.failNextCall = () => new Response("", { status: 404 });
  assert.deepEqual(await reopened.provider.submit(request(), null), { kind: "accepted", providerJobId: "gen-1" });
  assert.equal(reopened.server.state.initializeCount, 2);
  // The step's time limit passes while generate is in flight: unknown.
  const slow = wired();
  slow.behaviour.generate = "hang";
  const controller = new AbortController();
  setTimeout(() => controller.abort(new Error("submit time limit")), 50);
  await assert.rejects(slow.provider.submit(request(controller.signal), null), /timeout/);
  // A 500 on the generate call: unknown.
  const broken = wired();
  broken.server.state.failNextCall = () => new Response("", { status: 500 });
  await assert.rejects(broken.provider.submit(request(), null), /HTTP 500/);
  // An answer the binding does not know: unknown.
  const odd = testSunoBindings();
  odd.generate = { ...odd.generate, outcome: () => ({ kind: "accepted", providerJobId: "" }) };
  await assert.rejects(wired({}, odd).provider.submit(request(), null), /unusable job id/);
});

Deno.test("suno: recover finds the generation by job id through the lookup tool", async () => {
  const { provider } = wired();
  assert.equal(await provider.recover(JOB), null);
  await provider.submit(request(), null);
  assert.deepEqual(await provider.recover(JOB), { providerJobId: "gen-1" });
  // Without a lookup binding there is nothing to ask.
  const { provider: noLookup, server } = wired({}, testSunoBindings({ lookup: null }));
  assert.equal(await noLookup.recover(JOB), null);
  assert.equal(server.requests.length, 0);
});

Deno.test("suno: a result link outside resultHosts is refused by the guarded download", async () => {
  const { provider, downloads } = wired({ pollsUntilDone: 0, links: { a: "https://elsewhere.example.org/a.mp3" } });
  await provider.submit(request(), null);
  await assert.rejects(provider.fetchResult("gen-1", "a", { maxBytes: 1000, timeoutMs: 1000 }), UnsafeLinkError);
  await assert.rejects(provider.fetchResult("gen-1", "zzz", { maxBytes: 1000, timeoutMs: 1000 }), /no link/);
  assert.deepEqual(downloads, []);
});

Deno.test("suno: poll failures and unknown answers", async () => {
  const { provider, server } = wired();
  // The status tool answers isError for an unknown job: the test binding does not know that answer.
  await assert.rejects(provider.poll("gen-404"), /unknown answer/);
  // The session is closed even when the call fails.
  assert.deepEqual(server.methods(), ["initialize", "notifications/initialized", "tools/call", "DELETE"]);
});

// ------------------------------------------------------------------ time limits (scaled down: 1 ms here stands for 100 ms)

Deno.test("suno: a generate slower than the per-call limit still gets the whole submit window", async () => {
  // submitTimeoutMs 300 (standing for 30 s), per-call limit 150 (15 s), generate answers after 200 (20 s).
  const { provider, behaviour, jobs, server } = wired({}, testSunoBindings({ submitTimeoutMs: 300 }), FAKE_MCP_KEY,
                                                     { callTimeoutMs: 150 });
  behaviour.delayMs = 200;
  const controller = new AbortController();
  const limit = setTimeout(() => controller.abort(new Error("submit time limit")), 300);
  try {
    assert.deepEqual(await provider.submit(request(controller.signal), null), { kind: "accepted", providerJobId: "gen-1" });
  } finally {
    clearTimeout(limit);
  }
  assert.equal(jobs.size, 1);
  assert.equal(server.methods().at(-1), "DELETE", "the session is closed after submit");
  // Outside submit the per-call limit holds: the same 200 ms status call is cut off.
  await assert.rejects(provider.poll("gen-1"), /timeout/);
});

Deno.test("suno: poll and recover run inside their own step window", async () => {
  const { provider, behaviour } = wired({}, testSunoBindings(), FAKE_MCP_KEY, { stepWindowMs: 100 });
  await provider.submit(request(), null);
  behaviour.delayMs = 1_000;
  const started = Date.now();
  await assert.rejects(provider.poll("gen-1"), /timeout/);
  assert.ok(Date.now() - started < 900, "cut off by the step window, not the per-call limit");
});

Deno.test("suno: fetchResult gives the download only the time the status call left", async () => {
  let clock = 0;
  const { provider, downloadLimits } = wired({ pollsUntilDone: 0 }, testSunoBindings(), FAKE_MCP_KEY, {
    now: () => (clock += 4_000) - 4_000, // the status call "takes" 4 s
  });
  await provider.submit(request(), null);
  assert.deepEqual(await provider.fetchResult("gen-1", "a", { maxBytes: 1000, timeoutMs: 45_000 }), TEST_MP3);
  assert.deepEqual(downloadLimits, [{ maxBytes: 1000, timeoutMs: 41_000 }]);
  // Never below a second, never above the caller's limit.
  clock = 0;
  const late = wired({ pollsUntilDone: 0 }, testSunoBindings(), FAKE_MCP_KEY, { now: () => (clock += 60_000) - 60_000 });
  await late.provider.submit(request(), null);
  await late.provider.fetchResult("gen-1", "a", { maxBytes: 1000, timeoutMs: 45_000 });
  assert.deepEqual(late.downloadLimits, [{ maxBytes: 1000, timeoutMs: 1_000 }]);
});
