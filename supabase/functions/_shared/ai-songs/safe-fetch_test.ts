import assert from "node:assert/strict";
import { checkLink, safeDownload, safeRequest, UnsafeLinkError } from "./safe-fetch.ts";

const HOSTS = ["cdn.provider.test"];
const LIMITS = { maxBytes: 1_000, timeoutMs: 1_000 };

type Seen = { url: string; init: RequestInit | undefined };

function fakeFetch(routes: Record<string, () => Response>, seen: Seen[] = []): typeof fetch {
  return (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    seen.push({ url, init });
    const route = routes[url];
    if (!route) throw new Error(`unexpected fetch ${url}`);
    return route();
  }) as typeof fetch;
}

const unsafe = async (promise: Promise<unknown>, reason: RegExp) =>
  await assert.rejects(promise, (e) => e instanceof UnsafeLinkError && reason.test(e.message));

Deno.test("safe-fetch: only https, no credentials, no port, no IP literal, listed hosts", () => {
  assert.equal(checkLink("https://cdn.provider.test/a.mp3", HOSTS).hostname, "cdn.provider.test");
  assert.equal(checkLink("https://eu.cdn.provider.test/a.mp3", HOSTS).hostname, "eu.cdn.provider.test");
  assert.throws(() => checkLink("http://cdn.provider.test/a.mp3", HOSTS), /not https/);
  assert.throws(() => checkLink("https://user:pw@cdn.provider.test/a.mp3", HOSTS), /credentials/);
  assert.throws(() => checkLink("https://user@cdn.provider.test/a.mp3", HOSTS), /credentials/);
  assert.throws(() => checkLink("https://cdn.provider.test:8443/a.mp3", HOSTS), /port/);
  assert.throws(() => checkLink("https://127.0.0.1/a.mp3", ["127.0.0.1"]), /IP literal/);
  assert.throws(() => checkLink("https://2130706433/a.mp3", HOSTS), /IP literal/);
  assert.throws(() => checkLink("https://[::1]/a.mp3", ["::1"]), /IP literal/);
  assert.throws(() => checkLink("https://evil.test/a.mp3", HOSTS), /not listed/);
  assert.throws(() => checkLink("https://cdn.provider.test.evil.test/a.mp3", HOSTS), /not listed/);
  assert.throws(() => checkLink("https://xcdn.provider.test/a.mp3", HOSTS), /not listed/);
  assert.throws(() => checkLink("https://cdn.provider.test/a.mp3", []), /not listed/);
  assert.throws(() => checkLink("not a url", HOSTS), /not a URL/);
  assert.throws(() => checkLink("file:///etc/passwd", HOSTS), /not https/);
});

Deno.test("safe-fetch: downloads with no headers of ours and manual redirects", async () => {
  const seen: Seen[] = [];
  const body = await safeDownload(fakeFetch({ "https://cdn.provider.test/a.mp3": () => new Response("ID3data") }, seen),
    "https://cdn.provider.test/a.mp3", HOSTS, LIMITS);
  assert.equal(new TextDecoder().decode(body), "ID3data");
  assert.equal(seen.length, 1);
  assert.equal(seen[0].init?.redirect, "manual");
  assert.equal(seen[0].init?.headers, undefined);
  assert.equal(seen[0].init?.method, "GET");
});

Deno.test("safe-fetch: follows a redirect to a listed host", async () => {
  const body = await safeDownload(fakeFetch({
    "https://cdn.provider.test/a.mp3": () => new Response(null, { status: 302, headers: { Location: "https://eu.cdn.provider.test/x" } }),
    "https://eu.cdn.provider.test/x": () => new Response(null, { status: 307, headers: { Location: "/y" } }),
    "https://eu.cdn.provider.test/y": () => new Response("ok"),
  }), "https://cdn.provider.test/a.mp3", HOSTS, LIMITS);
  assert.equal(new TextDecoder().decode(body), "ok");
});

Deno.test("safe-fetch: refuses a redirect to an unlisted host, to http, and a third redirect", async () => {
  await unsafe(safeDownload(fakeFetch({
    "https://cdn.provider.test/a": () => new Response(null, { status: 302, headers: { Location: "https://metadata.internal/" } }),
  }), "https://cdn.provider.test/a", HOSTS, LIMITS), /not listed/);
  await unsafe(safeDownload(fakeFetch({
    "https://cdn.provider.test/a": () => new Response(null, { status: 301, headers: { Location: "http://cdn.provider.test/a" } }),
  }), "https://cdn.provider.test/a", HOSTS, LIMITS), /not https/);
  await unsafe(safeDownload(fakeFetch({
    "https://cdn.provider.test/1": () => new Response(null, { status: 302, headers: { Location: "/2" } }),
    "https://cdn.provider.test/2": () => new Response(null, { status: 302, headers: { Location: "/3" } }),
    "https://cdn.provider.test/3": () => new Response(null, { status: 302, headers: { Location: "/4" } }),
    "https://cdn.provider.test/4": () => new Response("never"),
  }), "https://cdn.provider.test/1", HOSTS, LIMITS), /too many redirects/);
});

Deno.test("safe-fetch: a body over the cap is refused, declared or streamed", async () => {
  await assert.rejects(safeDownload(fakeFetch({
    "https://cdn.provider.test/a": () => new Response("x".repeat(1_001)),
  }), "https://cdn.provider.test/a", HOSTS, LIMITS), /size limit/);
  const stream = () => new Response(new ReadableStream({
    start(controller) {
      for (let i = 0; i < 5; i++) controller.enqueue(new Uint8Array(300));
      controller.close();
    },
  }));
  await assert.rejects(safeDownload(fakeFetch({ "https://cdn.provider.test/s": stream }),
    "https://cdn.provider.test/s", HOSTS, LIMITS), /size limit/);
  const exact = await safeDownload(fakeFetch({ "https://cdn.provider.test/e": () => new Response("x".repeat(1_000)) }),
    "https://cdn.provider.test/e", HOSTS, LIMITS);
  assert.equal(exact.byteLength, 1_000);
});

Deno.test("safe-fetch: HTTP errors are errors", async () => {
  await assert.rejects(safeDownload(fakeFetch({ "https://cdn.provider.test/a": () => new Response("no", { status: 403 }) }),
    "https://cdn.provider.test/a", HOSTS, LIMITS), /HTTP 403/);
});

Deno.test("safe-fetch: a time-out stops a stalled response", async () => {
  const stalled = (async (_input: RequestInfo | URL, init?: RequestInit) =>
    new Response(new ReadableStream({
      start(controller) {
        controller.enqueue(new Uint8Array(10));
        init?.signal?.addEventListener("abort", () => controller.error(new Error("aborted")));
      },
    }))) as typeof fetch;
  await assert.rejects(safeDownload(stalled, "https://cdn.provider.test/a", HOSTS, { maxBytes: 1_000, timeoutMs: 30 }));
  const hanging = ((_input: RequestInfo | URL, init?: RequestInit) =>
    new Promise<Response>((_, reject) => init?.signal?.addEventListener("abort", () => reject(new Error("aborted"))))) as typeof fetch;
  await assert.rejects(safeDownload(hanging, "https://cdn.provider.test/a", HOSTS, { maxBytes: 1_000, timeoutMs: 30 }));
});

Deno.test("checkLink: exact allows only the listed host itself", () => {
  assert.equal(checkLink("https://cdn.provider.test/x", HOSTS, { exact: true }).hostname, "cdn.provider.test");
  assert.throws(() => checkLink("https://a.cdn.provider.test/x", HOSTS, { exact: true }), /host not listed/);
  assert.equal(checkLink("https://a.cdn.provider.test/x", HOSTS).hostname, "a.cdn.provider.test");
});

Deno.test("safeRequest: sends our request to the exact host only and refuses redirects", async () => {
  const seen: Seen[] = [];
  const fetchImpl = fakeFetch({
    "https://cdn.provider.test/api": () => new Response("ok"),
    "https://cdn.provider.test/moved": () => new Response(null, { status: 302, headers: { Location: "https://evil.test/api" } }),
  }, seen);
  const init = { method: "POST", headers: { Authorization: "Bearer k" }, body: "{}" };
  const response = await safeRequest(fetchImpl, "https://cdn.provider.test/api", HOSTS, init);
  assert.equal(await response.text(), "ok");
  assert.equal(seen[0].init?.redirect, "manual");
  assert.deepEqual(seen[0].init?.headers, { Authorization: "Bearer k" });
  await unsafe(safeRequest(fetchImpl, "https://cdn.provider.test/moved", HOSTS, init), /redirect refused/);
  await unsafe(safeRequest(fetchImpl, "https://sub.cdn.provider.test/api", HOSTS, init), /host not listed/);
  await unsafe(safeRequest(fetchImpl, "http://cdn.provider.test/api", HOSTS, init), /not https/);
  assert.deepEqual(seen.map((s) => s.url), ["https://cdn.provider.test/api", "https://cdn.provider.test/moved"]);
});
