// Picks the provider named by `ai_song_settings.provider` (or by a job's own `provider`).
import { fakeProvider } from "./provider-fake.ts";
import { sunoProvider } from "./provider-suno.ts";
import { safeDownload } from "./safe-fetch.ts";
import type { AISongProvider, DownloadLimits, ProviderDeps } from "./types.ts";

export type ProviderEnv = { get(name: string): string | undefined };

/** null for 'none' and anything unknown. Each adapter's downloads are bound to its own resultHosts. */
export function providerFor(name: string | null | undefined, env: ProviderEnv,
                            deps: Pick<ProviderDeps, "fetch" | "now">): AISongProvider | null {
  const bound = (hosts: () => readonly string[]): ProviderDeps => ({
    fetch: deps.fetch,
    now: deps.now,
    download: (url: string, limits: DownloadLimits) => safeDownload(deps.fetch, url, hosts(), limits),
  });
  if (name === "fake") return fakeProvider(deps);
  if (name === "suno") {
    let provider: AISongProvider | null = null;
    provider = sunoProvider(env.get("SUNO_API_KEY"), bound(() => provider?.resultHosts ?? []),
                            { mcpUrl: env.get("SUNO_MCP_URL") });
    return provider;
  }
  return null;
}
