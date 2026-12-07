// Picks the provider named by `ai_song_settings.provider` (or by a job's own `provider`).
import { fakeProvider } from "./provider-fake.ts";
import { type SunoConfig, sunoProvider } from "./provider-suno.ts";
import { apiKeyAuth, oauthAuth, type SunoAuth, type SunoCredentialStore } from "./suno-auth.ts";
import type { AISongProvider, ProviderDeps } from "./types.ts";

export type ProviderEnv = { get(name: string): string | undefined };

/** What the Suno adapter reads from the database: the owner's sign-in and the Suno settings. */
export type SunoStoreDeps = { store: SunoCredentialStore; config(): Promise<SunoConfig> };

/** How the Suno adapter authenticates: SUNO_API_KEY when that secret is set (it wins), else the
 *  owner's stored sign-in, else nothing (the adapter is then not ready). */
export function sunoAuthFor(env: ProviderEnv, deps: Pick<ProviderDeps, "fetch" | "now"> & { suno?: SunoStoreDeps }):
  SunoAuth | null {
  const key = env.get("SUNO_API_KEY")?.trim();
  if (key) return apiKeyAuth(key);
  if (deps.suno) return oauthAuth({ store: deps.suno.store, fetch: deps.fetch, now: deps.now });
  return null;
}

/** null for 'none' and anything unknown. */
export function providerFor(name: string | null | undefined, env: ProviderEnv,
                            deps: Pick<ProviderDeps, "fetch" | "now"> & { suno?: SunoStoreDeps }): AISongProvider | null {
  if (name === "fake") return fakeProvider(deps);
  if (name === "suno") {
    return sunoProvider({ fetch: deps.fetch, now: deps.now, auth: sunoAuthFor(env, deps), config: deps.suno?.config },
                        { mcpUrl: env.get("SUNO_MCP_URL") });
  }
  return null;
}
