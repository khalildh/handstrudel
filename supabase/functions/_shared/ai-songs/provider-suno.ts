// The Suno adapter, as it ships (docs/ai-songs.md 6.7): deliberately not implemented.
//
// Suno's developer API is a partner-only beta with no public documentation. Nothing about its wire
// format is known here, so this file contains no address, no path, no header name and no field
// name, and it never touches `_deps`. It reports itself not ready, so even with the feature
// switched on and a key stored, no job can be created and no credit spent.
//
// Whoever receives Suno's own API documentation follows the checklist in docs/ai-songs.md
// ("Finishing the Suno adapter"), writes every method below from that documentation only (never
// from unofficial resellers or wrappers), adds tests with fixtures copied from the documentation's
// own examples, and only then sets IMPLEMENTED to true.
import type { AISongProvider, ProviderDeps } from "./types.ts";

const IMPLEMENTED = false; // flip only after every method below is written from Suno's own documentation

export function sunoProvider(apiKey: string | undefined, _deps: ProviderDeps): AISongProvider {
  const notImplemented = (): never => {
    throw new Error("Suno adapter is not implemented");
  };
  return {
    name: "suno",
    resultHosts: [],
    ready: () => IMPLEMENTED && Boolean(apiKey),
    submit: async () => notImplemented(),
    poll: async () => notImplemented(),
    fetchResult: async () => notImplemented(),
    recover: async () => null,
  };
}
