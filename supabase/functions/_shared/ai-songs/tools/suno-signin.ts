// Owner tool: signs HandStrudel in to the owner's Suno account once, and stores the sign-in in a
// Supabase project for the Suno adapter (docs/ai-songs.md 6.7, "Connecting Suno").
//
//   SUPABASE_URL=https://<project>.supabase.co SUPABASE_SERVICE_ROLE_KEY=... \
//     node supabase/functions/_shared/ai-songs/tools/suno-signin.ts
//   (or: deno run --allow-net --allow-env supabase/functions/_shared/ai-songs/tools/suno-signin.ts)
//
// What it does, in order:
//   1. Registers a public OAuth client with Suno (dynamic client registration, RFC 7591), unless
//      SUNO_CLIENT_ID names one registered before.
//   2. Prints a Suno sign-in address (PKCE S256, a random `state`, `resource` = the MCP server).
//      Open it in a browser signed in to the owner's Suno account and approve.
//   3. The browser then goes to http://localhost:8976/callback?code=...&state=..., which shows an
//      error page (nothing listens there): copy that whole address from the address bar and paste
//      it here. The `state` must match, or nothing is stored.
//   4. Exchanges the code for tokens and stores them with `ai_song_suno_store_credential` (the
//      service role only), which replaces any earlier sign-in and clears a "broken" state.
//
// It prints the project's host and asks you to type it back before storing anything. It never
// prints a token, a code or the service key; it prints the stored status (`ai_song_suno_status`),
// which holds no secret. Run it again whenever `ai_song_suno_status()` says `broken`.
import { SUNO_OAUTH } from "../suno-auth.ts";

export type SigninIo = {
  env(name: string): string | undefined;
  /** Shows `prompt` and returns one line typed by the owner. */
  ask(prompt: string): Promise<string>;
  out(text: string): void;
  err(text: string): void;
  fetch: typeof fetch;
  random(bytes: number): Uint8Array;
};

export class SigninError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SigninError";
  }
}

const MAX_ANSWER_BYTES = 65_536;

export const base64url = (bytes: Uint8Array) => {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
};

/** The PKCE pair (RFC 7636, S256). */
export async function pkce(random: (n: number) => Uint8Array) {
  const verifier = base64url(random(32));
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier)));
  return { verifier, challenge: base64url(digest) };
}

/** The Supabase project's base URL: https, or http on this machine (a local stack). */
export function projectUrl(raw: string | undefined): URL {
  if (!raw) throw new SigninError("Set SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY.");
  let url: URL;
  try {
    url = new URL(raw.trim());
  } catch {
    throw new SigninError("SUPABASE_URL is not a URL.");
  }
  const local = url.protocol === "http:" && (url.hostname === "127.0.0.1" || url.hostname === "localhost");
  if ((url.protocol !== "https:" && !local) || url.username || url.password || url.search || url.hash) {
    throw new SigninError("SUPABASE_URL must be https (or http://127.0.0.1 for a local stack).");
  }
  return new URL(url.origin);
}

async function readJson(response: Response): Promise<Record<string, unknown>> {
  const text = await response.text();
  if (text.length > MAX_ANSWER_BYTES) return {};
  try {
    const parsed = JSON.parse(text);
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed : {};
  } catch {
    return {};
  }
}

/** A POST to one fixed address that never follows a redirect (so nothing is re-sent elsewhere). */
async function post(io: SigninIo, url: string, headers: Record<string, string>, body: string) {
  const response = await io.fetch(url, { method: "POST", headers, body, redirect: "manual" });
  if (response.type === "opaqueredirect" || (response.status >= 300 && response.status < 400)) {
    await response.body?.cancel().catch(() => {});
    throw new SigninError(`${new URL(url).host} answered with a redirect; nothing was sent on.`);
  }
  return response;
}

export async function registerClient(io: SigninIo): Promise<string> {
  const response = await post(io, SUNO_OAUTH.registerEndpoint, { "Content-Type": "application/json", Accept: "application/json" },
    JSON.stringify({
      client_name: "HandStrudel AI songs",
      redirect_uris: [SUNO_OAUTH.redirectUri],
      grant_types: ["authorization_code", "refresh_token"],
      response_types: ["code"],
      token_endpoint_auth_method: "none",
      scope: SUNO_OAUTH.scopes.join(" "),
    }));
  const answer = await readJson(response);
  if (response.status < 200 || response.status > 299 || typeof answer.client_id !== "string" || answer.client_id === "") {
    throw new SigninError(`Suno refused the client registration (HTTP ${response.status}).`);
  }
  return answer.client_id;
}

export function authorizeUrl(clientId: string, state: string, challenge: string): string {
  const url = new URL(SUNO_OAUTH.authorizeEndpoint);
  url.search = new URLSearchParams({
    response_type: "code", client_id: clientId, redirect_uri: SUNO_OAUTH.redirectUri, scope: SUNO_OAUTH.scopes.join(" "),
    state, code_challenge: challenge, code_challenge_method: "S256", resource: SUNO_OAUTH.resource,
  }).toString();
  return url.toString();
}

/** The code from the pasted redirect address, once its address and `state` are the expected ones. */
export function codeFrom(pasted: string, state: string): string {
  let url: URL;
  try {
    url = new URL(pasted.trim());
  } catch {
    throw new SigninError("That is not an address. Paste the whole address from the browser's address bar.");
  }
  const expected = new URL(SUNO_OAUTH.redirectUri);
  if (url.origin !== expected.origin || url.pathname !== expected.pathname) {
    throw new SigninError(`Paste the address that starts with ${SUNO_OAUTH.redirectUri}.`);
  }
  if (url.searchParams.get("state") !== state) {
    throw new SigninError("The state does not match this sign-in. Nothing was stored; run the tool again.");
  }
  const error = url.searchParams.get("error");
  if (error) throw new SigninError(`Suno did not sign in: ${error.replace(/[^a-z_]/gi, "").slice(0, 40)}.`);
  const code = url.searchParams.get("code");
  if (!code) throw new SigninError("The address has no code. Paste the whole address.");
  return code;
}

export type Tokens = { accessToken: string; refreshToken: string; expiresIn: number; scope: string | null };

export async function exchangeCode(io: SigninIo, clientId: string, code: string, verifier: string): Promise<Tokens> {
  const response = await post(io, SUNO_OAUTH.tokenEndpoint,
    { "Content-Type": "application/x-www-form-urlencoded", Accept: "application/json" },
    new URLSearchParams({
      grant_type: "authorization_code", code, redirect_uri: SUNO_OAUTH.redirectUri, client_id: clientId,
      code_verifier: verifier, resource: SUNO_OAUTH.resource,
    }).toString());
  const answer = await readJson(response);
  if (response.status !== 200 || typeof answer.access_token !== "string" || answer.access_token === "") {
    const error = typeof answer.error === "string" ? answer.error.replace(/[^a-z_]/gi, "").slice(0, 40) : `HTTP ${response.status}`;
    throw new SigninError(`Suno refused the code (${error}). Run the tool again.`);
  }
  if (typeof answer.refresh_token !== "string" || answer.refresh_token === "") {
    throw new SigninError("Suno gave no refresh token (offline_access not granted). Nothing was stored.");
  }
  return {
    accessToken: answer.access_token,
    refreshToken: answer.refresh_token,
    expiresIn: typeof answer.expires_in === "number" && Number.isFinite(answer.expires_in) ? Math.round(answer.expires_in) : 900,
    scope: typeof answer.scope === "string" ? answer.scope : null,
  };
}

/** Stores the sign-in through the service-only database function; answers its status (no secrets). */
export async function storeCredential(io: SigninIo, project: URL, serviceKey: string, clientId: string, tokens: Tokens) {
  const response = await post(io, new URL("/rest/v1/rpc/ai_song_suno_store_credential", project).toString(),
    { "Content-Type": "application/json", Accept: "application/json", apikey: serviceKey, Authorization: `Bearer ${serviceKey}` },
    JSON.stringify({
      p_client_id: clientId, p_refresh_token: tokens.refreshToken, p_access_token: tokens.accessToken,
      p_expires_in: tokens.expiresIn, p_scope: tokens.scope,
    }));
  const status = await readJson(response);
  if (response.status !== 200) throw new SigninError(`The project refused to store the sign-in (HTTP ${response.status}).`);
  return status;
}

/** The whole sign-in. Throws SigninError with a message that names no secret. */
export async function signIn(io: SigninIo): Promise<Record<string, unknown>> {
  const project = projectUrl(io.env("SUPABASE_URL"));
  const serviceKey = io.env("SUPABASE_SERVICE_ROLE_KEY")?.trim();
  if (!serviceKey) throw new SigninError("Set SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY.");

  io.out(`This stores a Suno sign-in in the Supabase project at ${project.host}.`);
  io.out("Every AI song will then be made with the Suno account you approve, and published on it.");
  const confirm = (await io.ask(`Type ${project.host} to continue: `)).trim();
  if (confirm !== project.host) throw new SigninError("Not confirmed. Nothing was done.");

  const clientId = io.env("SUNO_CLIENT_ID")?.trim() || await registerClient(io);
  const state = base64url(io.random(16));
  const { verifier, challenge } = await pkce(io.random);
  io.out("");
  io.out("1. Open this address in a browser signed in to the Suno account, and approve:");
  io.out("");
  io.out(authorizeUrl(clientId, state, challenge));
  io.out("");
  io.out(`2. The browser then opens ${SUNO_OAUTH.redirectUri}?code=... and shows an error page.`);
  io.out("   Copy that whole address from the address bar.");
  const code = codeFrom(await io.ask("3. Paste it here: "), state);
  const tokens = await exchangeCode(io, clientId, code, verifier);
  const status = await storeCredential(io, project, serviceKey, clientId, tokens);
  io.out("");
  io.out(`Stored. Suno sign-in status: ${JSON.stringify(status)}`);
  return status;
}

type Runtime = Omit<SigninIo, "fetch" | "random"> & { fail(): void };

export async function main(runtime: Runtime, fetchImpl: typeof fetch): Promise<void> {
  try {
    await signIn({ ...runtime, fetch: fetchImpl, random: (n) => crypto.getRandomValues(new Uint8Array(n)) });
  } catch (error) {
    runtime.err(error instanceof SigninError ? error.message : "Sign-in failed: unexpected error.");
    runtime.fail();
  }
}

// Run directly (Deno sets import.meta.main; Node is detected from its argv). Needs a terminal.
const g = globalThis as unknown as {
  Deno?: { env: { get(name: string): string | undefined }; exit(code: number): void; stdin: { isTerminal(): boolean } };
  process?: { argv: string[]; env: Record<string, string | undefined>; exitCode?: number; stdin: { isTTY?: boolean };
              stdout: unknown };
};
const meta = import.meta as unknown as { main?: boolean; url: string };
const isMain = meta.main === true ||
  (g.process !== undefined && typeof g.process.argv?.[1] === "string" &&
    decodeURIComponent(new URL(meta.url).pathname) === g.process.argv[1]);
if (isMain) {
  const fail = () => {
    if (g.process) g.process.exitCode = 1;
    else g.Deno?.exit(1);
  };
  const tty = g.process ? g.process.stdin.isTTY === true : g.Deno?.stdin.isTerminal() === true;
  if (!tty) {
    console.error("Run this in a terminal: it asks you to confirm and to paste the sign-in address.");
    fail();
  } else {
    const ask = async (prompt: string) => {
      if (!g.process) return (globalThis as unknown as { prompt(p: string): string | null }).prompt(prompt) ?? "";
      const readline = await import("node:readline/promises");
      const rl = readline.createInterface({ input: g.process.stdin as never, output: g.process.stdout as never });
      try {
        return await rl.question(prompt);
      } finally {
        rl.close();
      }
    };
    await main({
      env: (name) => g.process ? g.process.env[name] : g.Deno?.env.get(name),
      ask,
      out: (text) => console.log(text),
      err: (text) => console.error(text),
      fail,
    }, (input, init) => fetch(input, init));
  }
}
