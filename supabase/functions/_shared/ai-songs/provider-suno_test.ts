import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { providerFor } from "./providers.ts";
import { sunoProvider } from "./provider-suno.ts";
import type { AISongRequest } from "./types.ts";

const JOB = "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11";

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

const request: AISongRequest = {
  jobId: JOB, stylePrompt: "pop", instrumental: true, callbackUrl: null, signal: new AbortController().signal,
  source: { format: "wav", contentType: "audio/wav", bytes: 2048, seconds: 10,
            read: () => Promise.resolve(new Uint8Array(0)), url: () => Promise.resolve("") },
};

Deno.test("suno: with a key set, the shipped adapter is not ready and calls nothing", async () => {
  const { deps, calls } = spies();
  const provider = sunoProvider("sk-not-a-real-key", deps);
  assert.equal(provider.name, "suno");
  assert.equal(provider.ready(), false);
  assert.deepEqual(provider.resultHosts, []);
  await assert.rejects(provider.submit(request, null), /not implemented/);
  await assert.rejects(provider.poll("x"), /not implemented/);
  await assert.rejects(provider.fetchResult("x", "a", { maxBytes: 1, timeoutMs: 1 }), /not implemented/);
  assert.equal(await provider.recover(JOB), null);
  assert.deepEqual(calls, []);
});

Deno.test("suno: without a key it is not ready either", () => {
  assert.equal(sunoProvider(undefined, spies().deps).ready(), false);
  assert.equal(sunoProvider("", spies().deps).ready(), false);
  const env = { get: (name: string) => (name === "SUNO_API_KEY" ? "sk-not-a-real-key" : undefined) };
  assert.equal(providerFor("suno", env, spies().deps)?.ready(), false);
});

Deno.test("suno: the adapter's source names no address, scheme or wire field", () => {
  const source = readFileSync(new URL("./provider-suno.ts", import.meta.url), "utf8");
  assert.ok(!/http/i.test(source), "no http string");
  assert.ok(!/suno\.(com|ai)/i.test(source), "no Suno host");
  assert.ok(!/\bfetch\(|_deps\./.test(source), "never touches its deps");
  assert.match(source, /const IMPLEMENTED = false;/);
});
