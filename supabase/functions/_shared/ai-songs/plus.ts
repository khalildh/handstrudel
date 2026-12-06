// The HandStrudel+ requirement for AI songs (docs/ai-songs.md 8.3). Only the server decides; the
// app's own belief is never sent or trusted. Fails closed.
import { revenueCatUserId } from "../invite-rewards.ts";
import { AISongError } from "./types.ts";

export const PLUS_ENTITLEMENT = "plus_features";

export type PlusDeps = {
  /** `ai_song_plus_begin`: 'cached' | 'limited' | 'check'. */
  begin(userId: string): Promise<string>;
  /** `ai_song_plus_confirm`: marks the newest lookup positive. */
  confirm(userId: string): Promise<void>;
  fetch: typeof fetch;
  secretKey: string | undefined;
  /** From `revenueCatBaseURL()`. */
  baseURL: string;
  timeoutMs?: number;
};

/** Resolves when the account may create; throws RATE_LIMITED, PLUS_CHECK_FAILED or PLUS_REQUIRED. */
export async function requirePlus(deps: PlusDeps, userId: string, countsPromotional: boolean, now: number): Promise<void> {
  const state = await deps.begin(userId);
  if (state === "cached") return;
  if (state === "limited") throw new AISongError("RATE_LIMITED");
  if (state !== "check") throw new AISongError("PLUS_CHECK_FAILED");
  if (!deps.secretKey) throw new AISongError("PLUS_CHECK_FAILED");

  let body: unknown;
  try {
    const response = await deps.fetch(`${deps.baseURL}/subscribers/${encodeURIComponent(revenueCatUserId(userId))}`, {
      headers: { Authorization: `Bearer ${deps.secretKey}`, "Content-Type": "application/json", "X-Platform": "ios" },
      signal: AbortSignal.timeout(deps.timeoutMs ?? 4_000),
    });
    if (response.status !== 200) {
      await response.body?.cancel().catch(() => {});
      throw new Error(`RevenueCat lookup: HTTP ${response.status}`);
    }
    body = await response.json();
  } catch {
    throw new AISongError("PLUS_CHECK_FAILED");
  }

  if (!hasPlus(body, countsPromotional, now)) throw new AISongError("PLUS_REQUIRED");
  await deps.confirm(userId);
}

/** The entitlement is present and unexpired (null expiry = lifetime); promotional grants count only when allowed. */
export function hasPlus(body: unknown, countsPromotional: boolean, now: number): boolean {
  const entitlement = (body as { subscriber?: { entitlements?: Record<string, unknown> } } | null)
    ?.subscriber?.entitlements?.[PLUS_ENTITLEMENT] as { expires_date?: unknown; product_identifier?: unknown } | undefined;
  if (!entitlement || typeof entitlement !== "object") return false;
  const expires = entitlement.expires_date;
  if (expires !== null && expires !== undefined) {
    const at = typeof expires === "string" ? Date.parse(expires) : NaN;
    if (!Number.isFinite(at) || at <= now) return false;
  }
  const product = typeof entitlement.product_identifier === "string" ? entitlement.product_identifier : "";
  // RevenueCat names promotional products `rc_promo_<entitlement>_<duration>` (invite rewards).
  if (product.startsWith("rc_promo") && !countsPromotional) return false;
  return true;
}
