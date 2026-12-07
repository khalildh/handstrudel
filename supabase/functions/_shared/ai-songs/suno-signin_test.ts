import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { SUNO_OAUTH } from "./suno-auth.ts";
import { authorizeUrl, base64url, codeFrom, main, pkce, projectUrl, signIn, type SigninIo } from "./tools/suno-signin.ts";

const PROJECT = "http://127.0.0.1:54321";
const SERVICE_KEY = "service-role-key-for-tests";

/** Suno's OAuth endpoints and a local Supabase REST endpoint, in process. */
function world(options: { tokenAnswer?: Record<string, unknown>; register?: number } = {}) {
  const requests: { url: string; headers: Headers; body: string; redirect: RequestRedirect | undefined }[] = [];
  let stored: Record<string, unknown> | null = null;
  const fetchImpl = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const body = String(init?.body ?? "");
    requests.push({ url, headers: new Headers(init?.headers), body, redirect: init?.redirect });
    const json = (status: number, value: unknown) =>
      new Response(JSON.stringify(value), { status, headers: { "Content-Type": "application/json" } });
    if (url === SUNO_OAUTH.registerEndpoint) {
      return options.register ? json(options.register, { error: "invalid_client_metadata" }) : json(201, { client_id: "client-registered" });
    }
    if (url === SUNO_OAUTH.tokenEndpoint) {
      return json(200, options.tokenAnswer ?? {
        access_token: "access-from-code", refresh_token: "refresh-from-code", expires_in: 900, token_type: "Bearer",
        scope: "api:v0 offline_access visuals",
      });
    }
    if (url === `${PROJECT}/rest/v1/rpc/ai_song_suno_store_credential`) {
      stored = JSON.parse(body);
      return json(200, { connected: true, status: "ok", has_refresh_token: true });
    }
    return new Response("", { status: 404 });
  }) as typeof fetch;
  return { fetch: fetchImpl, requests, stored: () => stored };
}

function io(w: ReturnType<typeof world>, answers: (state: () => string) => string[], env: Record<string, string> = {}) {
  const out: string[] = [];
  const err: string[] = [];
  let counter = 0;
  const queue: string[] = [];
  const stateOf = () => new URL(out.find((l) => l.startsWith(SUNO_OAUTH.authorizeEndpoint)) ?? "https://x/").searchParams.get("state") ?? "";
  const given = answers(stateOf);
  const value: SigninIo = {
    env: (name) => ({ SUPABASE_URL: PROJECT, SUPABASE_SERVICE_ROLE_KEY: SERVICE_KEY, ...env })[name],
    ask: async (prompt) => {
      out.push(prompt);
      queue.push(prompt);
      const next = given.shift() ?? "";
      return next === "<redirect>" ? `${SUNO_OAUTH.redirectUri}?code=the-code&state=${stateOf()}` : next;
    },
    out: (text) => out.push(text),
    err: (text) => err.push(text),
    fetch: w.fetch,
    random: (n) => new Uint8Array(n).map(() => ++counter % 256),
  };
  return { io: value, out, err };
}

Deno.test("signin: registers a public client, signs in with PKCE S256 and stores the tokens with the service role", async () => {
  const w = world();
  const { io: s, out } = io(w, () => ["127.0.0.1:54321", "<redirect>"]);
  const status = await signIn(s);
  assert.deepEqual(status, { connected: true, status: "ok", has_refresh_token: true });

  const register = JSON.parse(w.requests[0].body);
  assert.equal(w.requests[0].url, "https://studio-api-prod.suno.com/api/v2/external/oauth/register/");
  assert.deepEqual(register.redirect_uris, ["http://localhost:8976/callback"]);
  assert.equal(register.token_endpoint_auth_method, "none");
  assert.ok(!register.scope.split(" ").includes("download"), "download credits are never asked for");

  const link = new URL(out.find((l) => l.startsWith(SUNO_OAUTH.authorizeEndpoint))!);
  assert.equal(link.origin + link.pathname, "https://studio-api-prod.suno.com/api/v2/external/oauth/authorize/");
  const p = Object.fromEntries(link.searchParams);
  assert.equal(p.client_id, "client-registered");
  assert.equal(p.code_challenge_method, "S256");
  assert.equal(p.resource, "https://api.suno.com/mcp");
  assert.equal(p.redirect_uri, "http://localhost:8976/callback");

  const token = new URLSearchParams(w.requests[1].body);
  assert.equal(w.requests[1].url, SUNO_OAUTH.tokenEndpoint);
  assert.equal(token.get("grant_type"), "authorization_code");
  assert.equal(token.get("code"), "the-code");
  assert.equal(token.get("resource"), "https://api.suno.com/mcp");
  const verifier = token.get("code_verifier")!;
  assert.equal(createHash("sha256").update(verifier).digest("base64url"), p.code_challenge, "S256 of the verifier");

  assert.deepEqual(w.stored(), {
    p_client_id: "client-registered", p_refresh_token: "refresh-from-code", p_access_token: "access-from-code",
    p_expires_in: 900, p_scope: "api:v0 offline_access visuals",
  });
  const store = w.requests[2];
  assert.equal(store.headers.get("apikey"), SERVICE_KEY);
  assert.equal(store.headers.get("authorization"), `Bearer ${SERVICE_KEY}`);
  assert.ok(w.requests.every((r) => r.redirect === "manual"));
  assert.ok(w.requests.slice(0, 2).every((r) => !r.body.includes(SERVICE_KEY) && r.headers.get("apikey") === null),
    "the service key goes to the project only");

  const printed = out.join("\n");
  for (const secret of ["access-from-code", "refresh-from-code", "the-code", SERVICE_KEY, verifier]) {
    assert.ok(!printed.includes(secret), secret);
  }
});

Deno.test("signin: nothing happens without typing the project's host back", async () => {
  const w = world();
  const { io: s } = io(w, () => ["yes"]);
  await assert.rejects(signIn(s), /Not confirmed/);
  assert.equal(w.requests.length, 0);
});

Deno.test("signin: a wrong state, an error answer or another address stores nothing", async () => {
  for (const [pasted, message] of [
    [`${SUNO_OAUTH.redirectUri}?code=c&state=forged`, /state does not match/],
    ["https://evil.example/callback?code=c&state=x", /starts with/],
    ["not a url", /not an address/],
  ] as const) {
    const w = world();
    const { io: s } = io(w, () => ["127.0.0.1:54321", pasted]);
    await assert.rejects(signIn(s), message);
    assert.equal(w.stored(), null);
    assert.ok(!w.requests.some((r) => r.url === SUNO_OAUTH.tokenEndpoint), "the code is never exchanged");
  }
  assert.throws(() => codeFrom(`${SUNO_OAUTH.redirectUri}?error=access_denied&state=s`, "s"), /access_denied/);
});

Deno.test("signin: no refresh token, or a refused registration, stores nothing", async () => {
  let w = world({ tokenAnswer: { access_token: "a", expires_in: 900 } });
  let r = io(w, () => ["127.0.0.1:54321", "<redirect>"]);
  await assert.rejects(signIn(r.io), /no refresh token/);
  assert.equal(w.stored(), null);

  w = world({ register: 400 });
  r = io(w, () => ["127.0.0.1:54321"]);
  await assert.rejects(signIn(r.io), /client registration/);

  // An existing client id skips the registration.
  w = world();
  r = io(w, () => ["127.0.0.1:54321", "<redirect>"], { SUNO_CLIENT_ID: "client-kept" });
  await signIn(r.io);
  assert.ok(!w.requests.some((x) => x.url === SUNO_OAUTH.registerEndpoint));
  assert.equal(w.stored()?.p_client_id, "client-kept");
});

Deno.test("signin: the project URL must be https, or http on this machine; main reports errors without secrets", async () => {
  assert.equal(projectUrl("https://abc.supabase.co/").host, "abc.supabase.co");
  assert.equal(projectUrl("http://127.0.0.1:54321").host, "127.0.0.1:54321");
  for (const bad of ["http://abc.supabase.co", "https://user:pw@abc.supabase.co", "ftp://x", undefined]) {
    assert.throws(() => projectUrl(bad));
  }
  const errors: string[] = [];
  let failed = false;
  await main({ env: () => undefined, ask: async () => "", out: () => {}, err: (t) => errors.push(t), fail: () => (failed = true) },
    world().fetch);
  assert.equal(failed, true);
  assert.deepEqual(errors, ["Set SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY."]);
});

Deno.test("signin: PKCE and the sign-in address follow RFC 7636 and Suno's metadata", async () => {
  const { verifier, challenge } = await pkce((n) => new Uint8Array(n).fill(7));
  assert.match(verifier, /^[A-Za-z0-9_-]{43}$/);
  assert.equal(challenge, createHash("sha256").update(verifier).digest("base64url"));
  assert.equal(base64url(new Uint8Array([251, 255])), "-_8");
  const url = new URL(authorizeUrl("c", "s", challenge));
  assert.equal(url.searchParams.get("scope"), SUNO_OAUTH.scopes.join(" "));
  assert.equal(url.searchParams.get("response_type"), "code");
});
