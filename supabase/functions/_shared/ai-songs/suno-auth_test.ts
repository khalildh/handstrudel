import assert from "node:assert/strict";
import { apiKeyAuth, oauthAuth, REFRESH_SKEW_MS, SUNO_OAUTH } from "./suno-auth.ts";
import { Clock, MemorySunoStore } from "./test-support.ts";
import { ProviderCallError } from "./types.ts";

type TokenAnswer = { status: number; body: unknown; delayMs?: number };

/** Suno's token endpoint: answers in order, records what it was sent. */
function tokenServer(answers: TokenAnswer[]) {
  const seen: { url: string; form: URLSearchParams; redirect: RequestRedirect | undefined; headers: Headers;
                signal: AbortSignal | null | undefined }[] = [];
  const fetchImpl = (async (input: RequestInfo | URL, init?: RequestInit) => {
    seen.push({ url: String(input), form: new URLSearchParams(String(init?.body)), redirect: init?.redirect,
                headers: new Headers(init?.headers), signal: init?.signal });
    const answer = answers.shift() ?? { status: 500, body: {} };
    if (answer.delayMs) await new Promise((resolve) => setTimeout(resolve, answer.delayMs));
    return new Response(JSON.stringify(answer.body), { status: answer.status, headers: { "Content-Type": "application/json" } });
  }) as typeof fetch;
  return { fetch: fetchImpl, seen };
}

const ok = (n: number, rotate = true): TokenAnswer => ({
  status: 200,
  body: { access_token: `access-${n}`, token_type: "Bearer", expires_in: 900, ...(rotate ? { refresh_token: `refresh-${n}` } : {}),
          scope: "api:v0 offline_access" },
});

function setup(answers: TokenAnswer[]) {
  const clock = new Clock();
  const store = new MemorySunoStore(clock);
  const server = tokenServer(answers);
  const auth = oauthAuth({ store, fetch: server.fetch, now: clock.now, sleep: async () => clock.advance(500), waitMs: 2_000 });
  return { clock, store, server, auth };
}

Deno.test("suno auth: the API key is used as is and is always ready", async () => {
  const auth = apiKeyAuth("sk-key");
  assert.equal(auth.kind, "api_key");
  assert.equal(await auth.ready(), true);
  assert.equal(await auth.token(), "sk-key");
  assert.equal(await apiKeyAuth("").ready(), false);
});

Deno.test("suno auth: a stored access token with time left is used without asking Suno", async () => {
  const { store, server, auth } = setup([]);
  store.store("client-1", "refresh-0", "access-0", 900);
  assert.equal(await auth.ready(), true);
  assert.equal(await auth.token(), "access-0");
  assert.equal(server.seen.length, 0);
});

Deno.test("suno auth: an expiring token is refreshed with the resource, and a rotated refresh token is kept", async () => {
  const { clock, store, server, auth } = setup([ok(1), ok(2, false)]);
  store.store("client-1", "refresh-0", "access-0", 900);
  clock.advance(900_000 - REFRESH_SKEW_MS + 1);
  assert.equal(await auth.token(), "access-1");
  assert.equal(server.seen.length, 1);
  const { url, form, redirect, headers } = server.seen[0];
  assert.equal(url, SUNO_OAUTH.tokenEndpoint);
  assert.equal(url, "https://studio-api-prod.suno.com/api/v2/external/oauth/token/", "the trailing slash matters");
  assert.equal(redirect, "manual", "a redirect is refused, so the refresh token goes nowhere else");
  assert.equal(headers.get("content-type"), "application/x-www-form-urlencoded");
  assert.deepEqual(Object.fromEntries(form), {
    grant_type: "refresh_token", refresh_token: "refresh-0", client_id: "client-1", resource: "https://api.suno.com/mcp",
  });
  assert.equal(store.row?.refreshToken, "refresh-1", "rotated: saved with the access token");
  assert.equal(store.row?.accessToken, "access-1");
  assert.equal(store.row?.lease, null);

  // A server that does not rotate keeps the stored refresh token.
  clock.advance(900_000);
  assert.equal(await auth.token(), "access-2");
  assert.equal(server.seen[1].form.get("refresh_token"), "refresh-1");
  assert.equal(store.row?.refreshToken, "refresh-1");
});

Deno.test("suno auth: concurrent callers refresh once; the others wait for the saved token", async () => {
  const { clock, store, server } = setup([{ ...ok(1), delayMs: 20 }]);
  store.store("client-1", "refresh-0", "access-0", 900);
  clock.advance(900_000);
  // Real sleeps here, so the waiting callers see the refresh land.
  const auth = oauthAuth({ store, fetch: server.fetch, now: clock.now, sleep: (ms) => new Promise((r) => setTimeout(r, ms / 50)) });
  const tokens = await Promise.all([auth.token(), auth.token(), auth.token(), auth.token()]);
  assert.deepEqual(tokens, ["access-1", "access-1", "access-1", "access-1"]);
  assert.equal(server.seen.length, 1, "one refresh: a rotated refresh token is never spent twice");
  assert.equal(store.calls.filter((c) => c.startsWith("finishRefresh")).length, 1);
});

Deno.test("suno auth: a lease held elsewhere for too long is 'busy', not a second refresh", async () => {
  const { clock, store, server, auth } = setup([ok(1)]);
  store.store("client-1", "refresh-0", null, 0);
  store.row!.lease = "someone-else";
  store.row!.leaseUntil = clock.now() + 60_000;
  await assert.rejects(auth.token(), (e: unknown) => e instanceof ProviderCallError && e.code === "suno_auth_busy" && e.notExecuted);
  assert.equal(server.seen.length, 0);
  // The lease runs out: this caller refreshes.
  clock.advance(60_000);
  assert.equal(await auth.token(), "access-1");
});

Deno.test("suno auth: invalid_grant marks the sign-in broken: not ready, nothing more is sent, the owner sees it", async () => {
  const { clock, store, server, auth } = setup([{ status: 400, body: { error: "invalid_grant", error_description: "refresh-0 is revoked" } }]);
  store.store("client-1", "refresh-0", "access-0", 900);
  clock.advance(900_000);
  await assert.rejects(auth.token(), (e: unknown) =>
    e instanceof ProviderCallError && e.code === "suno_signin_needed" && e.notExecuted && !e.transient);
  assert.equal(store.row?.status, "broken");
  assert.equal(store.row?.lastError, "invalid_grant");
  assert.equal(await auth.ready(), false);
  await assert.rejects(auth.token(), /suno_signin_needed/);
  assert.equal(server.seen.length, 1, "a broken sign-in is not retried");
  // Signing in again (the CLI) repairs it.
  store.store("client-2", "refresh-new", "access-new", 900);
  assert.equal(await auth.ready(), true);
  assert.equal(await auth.token(), "access-new");
});

Deno.test("suno auth: other refresh failures are temporary and leave the sign-in usable", async () => {
  for (const answer of [{ status: 503, body: {} }, { status: 200, body: { token_type: "Bearer" } }, { status: 400, body: { error: "temporarily_unavailable" } }]) {
    const { clock, store, auth } = setup([answer, ok(2)]);
    store.store("client-1", "refresh-0", "access-0", 900);
    clock.advance(900_000);
    await assert.rejects(auth.token(), (e: unknown) => e instanceof ProviderCallError && e.code === "suno_token_unavailable" && e.transient);
    assert.equal(store.row?.status, "ok");
    assert.equal(store.row?.lease, null, "the lease is given back");
    assert.equal(await auth.token(), "access-2");
  }
  // A network failure, too.
  const clock = new Clock();
  const store = new MemorySunoStore(clock);
  store.store("client-1", "refresh-0", null, 0);
  const auth = oauthAuth({ store, fetch: (() => Promise.reject(new Error("ECONNRESET"))) as typeof fetch, now: clock.now });
  await assert.rejects(auth.token(), /suno_token_unavailable/);
  assert.equal(store.row?.lastError, "token_network");
});

Deno.test("suno auth: no sign-in stored is 'sign-in needed'; refused() makes the next call refresh", async () => {
  const { store, server, auth } = setup([ok(1)]);
  assert.equal(await auth.ready(), false);
  await assert.rejects(auth.token(), /suno_signin_needed/);
  store.store("client-1", "refresh-0", "access-0", 900);
  await auth.refused();
  assert.equal(await auth.token(), "access-1");
  assert.equal(server.seen.length, 1);
});

Deno.test("suno auth: no token or refresh token ever appears in an error", async () => {
  const { clock, store, auth } = setup([{ status: 400, body: { error: "invalid_grant", error_description: "refresh-0 access-0" } }]);
  store.store("client-1", "refresh-0", "access-0", 900);
  clock.advance(900_000);
  const error = await auth.token().then(() => null, (e) => e as Error);
  const text = `${error?.message} ${error?.stack} ${JSON.stringify(error)}`;
  for (const secret of ["refresh-0", "access-0", "client-1"]) assert.ok(!text.includes(secret), secret);
  assert.ok(!JSON.stringify(store.calls).includes("refresh-0"));
});

Deno.test("suno auth: the caller's time limit never cuts off a refresh, so a rotated refresh token is not lost", async () => {
  const { clock, store, server, auth } = setup([{ ...ok(1), delayMs: 20 }]);
  store.store("client-1", "refresh-0", "access-0", 900);
  clock.advance(900_000);
  const step = new AbortController();
  const pending = auth.token(step.signal);
  step.abort(new Error("step window"));
  assert.equal(await pending, "access-1");
  assert.equal(server.seen[0].signal?.aborted, false, "the token request has its own limit only");
  assert.equal(store.row?.refreshToken, "refresh-1", "the rotation is saved");
});

Deno.test("suno auth: saving a refresh is retried, and a rotation is kept after the lease lapsed", async () => {
  // A transport error while saving: tried again.
  let { clock, store, auth } = setup([ok(1)]);
  store.store("client-1", "refresh-0", "access-0", 900);
  clock.advance(900_000);
  store.failFinish = 2;
  assert.equal(await auth.token(), "access-1");
  assert.equal(store.calls.filter((c) => c.startsWith("finishRefresh")).length, 3);
  assert.equal(store.row?.refreshToken, "refresh-1");

  // The lease ran out while Suno answered: the stored refresh token is still the spent one, so the
  // rotation is saved anyway (compare-and-swap), and another caller's lease is left alone.
  ({ clock, store, auth } = setup([{ ...ok(2), delayMs: 5 }]));
  store.store("client-1", "refresh-0", "access-0", 900);
  clock.advance(900_000);
  const pending = auth.token();
  await new Promise((r) => setTimeout(r, 1));
  store.row!.lease = "someone-else";
  store.row!.leaseUntil = clock.now() + 60_000;
  assert.equal(await pending, "access-2");
  assert.equal(store.row?.refreshToken, "refresh-2");
  assert.equal(store.row?.lease, "someone-else");

  // A newer sign-in stored meanwhile is never overwritten.
  ({ clock, store, auth } = setup([{ ...ok(3), delayMs: 5 }]));
  store.store("client-1", "refresh-0", "access-0", 900);
  clock.advance(900_000);
  const late = auth.token();
  await new Promise((r) => setTimeout(r, 1));
  store.store("client-2", "refresh-new", "access-new", 900);
  assert.equal(await late, "access-3", "still good for this call");
  assert.equal(store.row?.refreshToken, "refresh-new");
});

Deno.test("suno auth: invalid_grant for a refresh token already replaced does not break the newer one", async () => {
  const { clock, store, auth } = setup([{ status: 400, body: { error: "invalid_grant" }, delayMs: 5 }]);
  store.store("client-1", "refresh-0", "access-0", 900);
  clock.advance(900_000);
  const pending = auth.token();
  await new Promise((r) => setTimeout(r, 1));
  store.row!.refreshToken = "refresh-rotated-elsewhere";
  await assert.rejects(pending, /suno_signin_needed/);
  assert.equal(store.row?.status, "ok");
});
