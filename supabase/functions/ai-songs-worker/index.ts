// POST from pg_cron (ai_song_internal.kick_worker) while an AI song job is due: advances jobs one
// step at a time for up to 40 s, then sweeps storage. Authenticated only by the shared
// AI_SONG_WORKER_SECRET header; without the secret it answers 503 and does nothing.
import { handleWorkerRequest, runWorker } from "../_shared/ai-songs/advance.ts";
import { advanceDeps } from "../_shared/ai-songs/store.ts";

Deno.serve((req) =>
  handleWorkerRequest(req, Deno.env.get("AI_SONG_WORKER_SECRET") || undefined, () => runWorker(advanceDeps()))
);
