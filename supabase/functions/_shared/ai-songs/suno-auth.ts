// How the Suno adapter authenticates to Suno's MCP server (docs/ai-songs.md 6.7).
//
// Two ways, the first that is configured wins:
//   1. `SUNO_API_KEY` (a function secret): sent as `Authorization: Bearer <key>`. For when Suno
//      approves HandStrudel's developer API application.
//   2. The owner's own Suno sign-in (OAuth 2.1 with PKCE, done once by the owner with
//      tools/suno-signin.ts): one row in `public.ai_song_suno_credential`. The access token lives
//      15 minutes; it is refreshed against Suno's token endpoint with `resource` set to the MCP
//      server. Refreshes are serialized by a lease the database hands out under the row lock, and
//      a rotated refresh token is saved in the same statement as the new access token, so two
//      workers never spend the same refresh token. Suno refusing the refresh token
//      (`invalid_grant`) marks the sign-in broken: the provider is then not ready, Suno AI songs
//      close (SQL `open_to`) and the owner sees it in `ai_song_suno_status()`.
//
// No token is ever logged, put in an error, or returned by anything here but `token()`.
// Pure TypeScript with injected I/O.
import { safeRequest } from "./safe-fetch.ts";
import { ProviderCallError } from "./types.ts";

/** Suno's authorization server for its MCP server, from the protected-resource and
 *  authorization-server metadata the server publishes (FINDINGS 2026-12-06). Note the slashes. */
export const SUNO_OAUTH = {
  issuer: "https://studio-api-prod.suno.com/api/v2/external/oauth",
  host: "studio-api-prod.suno.com",
  authorizeEndpoint: "https://studio-api-prod.suno.com/api/v2/external/oauth/authorize/",
  tokenEndpoint: "https://studio-api-prod.suno.com/api/v2/external/oauth/token/",
  registerEndpoint: "https://studio-api-prod.suno.com/api/v2/external/oauth/register/",
  /** The MCP server, sent as `resource` with every authorization and token request. */
  resource: "https://api.suno.com/mcp",
  /** What the adapter uses: generation (credits), uploads and library writes (publish, playlists),
   *  reads, and a refresh token. `download` is deliberately not asked for. */
  scopes: ["api:v0", "credits:spend", "library:read", "library:search", "library:write", "offline_access", "profile:read"],
  redirectUri: "http://localhost:8976/callback",
} as const;

/** Refresh when less than this is left on the access token. */
export const REFRESH_SKEW_MS = 60_000;
export const TOKEN_TIMEOUT_MS = 15_000;
/** How long a caller waits for another worker's refresh before giving up for this step. */
export const REFRESH_WAIT_MS = 6_000;
const REFRESH_POLL_MS = 500;
const MAX_TOKEN_BYTES = 65_536;
const SAVE_ATTEMPTS = 3;
const SAVE_RETRY_MS = 250;

/** The stored sign-in as the adapter sees it. `accessToken` is the only secret here. */
export type SunoCredential = {
  status: "ok" | "broken";
  accessToken: string | null;
  /** Epoch ms, or null. */
  accessExpiresAt: number | null;
  hasRefreshToken: boolean;
};

export type RefreshLease =
  | { state: "fresh" | "busy" | "missing" | "broken" }
  | { state: "refresh"; lease: string; clientId: string; refreshToken: string };

export type RefreshAnswer = { accessToken: string; expiresIn: number; refreshToken: string | null; scope: string | null };

/** The database side of the sign-in (store.ts; an in-memory one in tests). */
export type SunoCredentialStore = {
  read(): Promise<SunoCredential | null>;
  /** `ai_song_suno_begin_refresh`, plus the client id and refresh token for the lease holder. */
  beginRefresh(): Promise<RefreshLease>;
  /** Saves the answer while the lease is held, or while the stored refresh token is still the one
   *  spent (`spent`), so a rotation is never thrown away because the lease ran out. False when
   *  neither holds (someone stored a newer sign-in meanwhile). */
  finishRefresh(lease: string, answer: RefreshAnswer, spent: string): Promise<boolean>;
  /** `broken` only sticks while the stored refresh token is still `spent`. */
  refreshFailed(lease: string, error: string, broken: boolean, spent: string): Promise<void>;
  /** The MCP server refused the stored access token. */
  invalidate(): Promise<void>;
};

export type SunoAuth = {
  readonly kind: "api_key" | "oauth";
  ready(): Promise<boolean>;
  /** A bearer token for the MCP server, or a `ProviderCallError` marked not executed:
   *  `suno_signin_needed` (permanent until the owner signs in again), `suno_token_unavailable` or
   *  `suno_auth_busy` (try again later). */
  token(signal?: AbortSignal): Promise<string>;
  /** The server answered 401 to the token: the next `token()` gets a fresh one. */
  refused(): Promise<void>;
};

export const signInNeeded = () => new ProviderCallError("suno_signin_needed", { transient: false, notExecuted: true });
const unavailable = (code: string) => new ProviderCallError(code, { transient: true, notExecuted: true });

export function apiKeyAuth(key: string): SunoAuth {
  return {
    kind: "api_key",
    ready: async () => key.length > 0,
    token: async () => key,
    refused: async () => {},
  };
}

export type OAuthDeps = {
  store: SunoCredentialStore;
  fetch: typeof fetch;
  now(): number;
  sleep?(ms: number): Promise<void>;
  /** Tests only. */
  waitMs?: number;
};

const OAUTH_ERRORS_THAT_END_THE_SIGN_IN = new Set(["invalid_grant", "invalid_client", "unauthorized_client"]);

export function oauthAuth(deps: OAuthDeps): SunoAuth {
  const sleep = deps.sleep ?? ((ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms)));
  const waitMs = deps.waitMs ?? REFRESH_WAIT_MS;

  const usable = (c: SunoCredential | null): c is SunoCredential & { accessToken: string } =>
    c !== null && c.status === "ok" && typeof c.accessToken === "string" && c.accessToken !== "" &&
    c.accessExpiresAt !== null && c.accessExpiresAt - deps.now() > REFRESH_SKEW_MS;

  /** Saves a refresh's answer; a transport error is retried, as a rotated refresh token that is
   *  not saved leaves only a spent one behind. */
  async function save(lease: Extract<RefreshLease, { state: "refresh" }>, answer: RefreshAnswer): Promise<void> {
    for (let attempt = 1; ; attempt++) {
      try {
        await deps.store.finishRefresh(lease.lease, answer, lease.refreshToken);
        return;
      } catch {
        if (attempt >= SAVE_ATTEMPTS) return; // the access token still serves this call
        await sleep(SAVE_RETRY_MS * attempt);
      }
    }
  }

  // The caller's signal is deliberately not passed on: once Suno has the refresh token it may
  // rotate it, and an answer cut off then would leave only the spent token stored. The request has
  // its own limit (TOKEN_TIMEOUT_MS) instead.
  async function refresh(lease: Extract<RefreshLease, { state: "refresh" }>): Promise<string> {
    const body = new URLSearchParams({
      grant_type: "refresh_token", refresh_token: lease.refreshToken, client_id: lease.clientId,
      resource: SUNO_OAUTH.resource,
    });
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(new Error("token request timed out")), TOKEN_TIMEOUT_MS);
    let status = 0;
    let answer: Record<string, unknown> = {};
    try {
      // Exactly the token endpoint's host, no redirects: the refresh token goes nowhere else.
      const response = await safeRequest(deps.fetch, SUNO_OAUTH.tokenEndpoint, [SUNO_OAUTH.host], {
        method: "POST",
        headers: { "Content-Type": "application/x-www-form-urlencoded", "Accept": "application/json" },
        body: body.toString(),
        signal: controller.signal,
      });
      status = response.status;
      const text = await response.text();
      if (text.length <= MAX_TOKEN_BYTES) {
        try {
          const parsed = JSON.parse(text);
          if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) answer = parsed;
        } catch {
          // not JSON: handled as an unknown answer below
        }
      }
    } catch {
      await deps.store.refreshFailed(lease.lease, "token_network", false, lease.refreshToken).catch(() => {});
      throw unavailable("suno_token_unavailable");
    } finally {
      clearTimeout(timer);
    }

    const accessToken = answer.access_token;
    if (status === 200 && typeof accessToken === "string" && accessToken !== "") {
      const expiresIn = typeof answer.expires_in === "number" && Number.isFinite(answer.expires_in)
        ? Math.max(0, Math.round(answer.expires_in)) : 900;
      const refreshToken = typeof answer.refresh_token === "string" && answer.refresh_token !== "" ? answer.refresh_token : null;
      const scope = typeof answer.scope === "string" ? answer.scope : null;
      // Saved in one statement with the rotated refresh token. Should saving fail even so, this
      // access token is still good for this call.
      await save(lease, { accessToken, expiresIn, refreshToken, scope });
      return accessToken;
    }
    const error = typeof answer.error === "string" ? answer.error : null;
    if (error !== null && OAUTH_ERRORS_THAT_END_THE_SIGN_IN.has(error)) {
      await deps.store.refreshFailed(lease.lease, error, true, lease.refreshToken).catch(() => {});
      throw signInNeeded();
    }
    await deps.store.refreshFailed(lease.lease, `token_http_${status}`, false, lease.refreshToken).catch(() => {});
    throw unavailable("suno_token_unavailable");
  }

  return {
    kind: "oauth",
    async ready() {
      try {
        const c = await deps.store.read();
        return c !== null && c.status === "ok" && (c.hasRefreshToken || usable(c));
      } catch {
        return false;
      }
    },
    async token(signal) {
      let waited = 0;
      for (let round = 0; round < 50; round++) {
        const current = await deps.store.read();
        if (!current || current.status !== "ok") throw signInNeeded();
        if (usable(current)) return current.accessToken;
        const lease = await deps.store.beginRefresh();
        if (lease.state === "missing" || lease.state === "broken") throw signInNeeded();
        if (lease.state === "refresh") return await refresh(lease);
        if (lease.state === "fresh") {
          // Another worker refreshed between the read and the lease: use what it saved.
          const fresh = await deps.store.read();
          if (fresh?.status === "ok" && typeof fresh.accessToken === "string" && fresh.accessToken !== "") {
            return fresh.accessToken;
          }
          continue;
        }
        // busy: another worker holds the lease.
        if (waited >= waitMs || signal?.aborted) throw unavailable("suno_auth_busy");
        await sleep(REFRESH_POLL_MS);
        waited += REFRESH_POLL_MS;
      }
      throw unavailable("suno_auth_busy");
    },
    async refused() {
      await deps.store.invalidate().catch(() => {});
    },
  };
}
