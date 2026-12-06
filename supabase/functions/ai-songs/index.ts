// AI songs for the apps (docs/ai-songs.md 4.4): create, submit, get, list, delete, report.
// Every failure answers `{ error, code }`. Switched off on the server by default; the apps never
// talk to the provider.
import { handleRequest } from "../_shared/ai-songs/api.ts";
import { advance } from "../_shared/ai-songs/advance.ts";
import { advanceDeps, apiDeps, authenticate, log } from "../_shared/ai-songs/store.ts";

declare const EdgeRuntime: { waitUntil(promise: Promise<unknown>): void };

/** One step for the job after the answer is sent. A step cut short is done again by the worker. */
const advanceLater = (jobId: string) => {
  EdgeRuntime.waitUntil(advance(advanceDeps(), jobId).catch(() => log({ event: "ai_song.advance_failed", job: jobId })));
};

Deno.serve((req) => handleRequest(req, authenticate, () => apiDeps(advanceLater), log));
