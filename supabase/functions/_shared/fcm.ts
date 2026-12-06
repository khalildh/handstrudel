// FCM HTTP v1 for Android: service-account auth (OAuth 2 JWT bearer grant) and data
// messages. No npm imports, so the tests also run under Node's test runner.
import { base64url, type DeliveryOutcome, type PushMessage } from "./apns.ts";

export const fcmTokenUrl = "https://oauth2.googleapis.com/token";
export const fcmScope = "https://www.googleapis.com/auth/firebase.messaging";

const encoder = new TextEncoder();

/** Imports the `private_key` of a Firebase service-account key. Accepts `\n` escapes from secret stores. */
export function importFcmKey(pem: string): Promise<CryptoKey> {
  const body = pem.replace(/\\n/g, "\n")
    .replace(/-----(BEGIN|END) PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  if (!body) throw new Error("FCM_PRIVATE_KEY is empty");
  const der = Uint8Array.from(atob(body), (c) => c.charCodeAt(0));
  return crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
}

/** RS256 assertion for the token endpoint: the service account asks for the messaging scope for an hour. */
export async function serviceAccountJwt(key: CryptoKey, clientEmail: string, issuedAt: number): Promise<string> {
  const claims = { iss: clientEmail, sub: clientEmail, aud: fcmTokenUrl, scope: fcmScope, iat: issuedAt, exp: issuedAt + 60 * 60 };
  const input = `${base64url(JSON.stringify({ alg: "RS256", typ: "JWT" }))}.${base64url(JSON.stringify(claims))}`;
  const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, encoder.encode(input));
  return `${input}.${base64url(new Uint8Array(signature))}`;
}

/**
 * Exchanges the service-account assertion for an OAuth access token and reuses it until five
 * minutes before it expires. Sends that run at the same time share one exchange.
 */
export class FcmAccessTokenCache {
  private token?: { value: string; expiresAt: number };
  private pending?: Promise<string>;
  private key: () => Promise<CryptoKey>;
  private clientEmail: string;
  private fetch: (request: Request) => Promise<Response>;
  private now: () => number;

  constructor(key: () => Promise<CryptoKey>, clientEmail: string, fetch: (request: Request) => Promise<Response>,
              now: () => number = () => Math.floor(Date.now() / 1000)) {
    this.key = key;
    this.clientEmail = clientEmail;
    this.fetch = fetch;
    this.now = now;
  }

  get(): Promise<string> {
    const now = this.now();
    if (this.token && now < this.token.expiresAt - 5 * 60) return Promise.resolve(this.token.value);
    this.pending ??= this.exchange(now).finally(() => { this.pending = undefined; });
    return this.pending;
  }

  /** Call after a 401 from FCM: the next `get()` asks for a new token. */
  invalidate() {
    this.token = undefined;
  }

  private async exchange(now: number): Promise<string> {
    const assertion = await serviceAccountJwt(await this.key(), this.clientEmail, now);
    const response = await this.fetch(new Request(fcmTokenUrl, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }).toString(),
    }));
    const body = (await response.json().catch(() => ({}))) as { access_token?: unknown; expires_in?: unknown; error?: unknown };
    if (response.status !== 200 || typeof body.access_token !== "string" || !body.access_token) {
      // Never include the response body: it can echo the assertion.
      throw new Error(`FCM auth ${response.status} ${typeof body.error === "string" ? body.error : ""}`.trim());
    }
    const lifetime = Number(body.expires_in);
    this.token = { value: body.access_token, expiresAt: now + (lifetime > 0 ? lifetime : 60 * 60) };
    return this.token.value;
  }
}

/**
 * One data message for one device. Data-only on purpose: the app builds the notification itself
 * (`HandStrudelMessagingService`), so it is shown the same way in the foreground and background
 * and a tap always carries the link and the kind. FCM requires every data value to be a string.
 * Title, body, link and collapse id are the ones `pushMessage` built for APNs; the collapse id
 * travels in the data only.
 */
export function fcmRequest(projectId: string, token: string, accessToken: string, message: PushMessage): Request {
  const alert = (message.payload.aps.alert ?? {}) as { title?: string; body?: string };
  const data: Record<string, string> = {
    title: String(alert.title ?? ""),
    body: String(alert.body ?? ""),
    kind: message.payload.kind,
  };
  if (message.payload.link) data.link = message.payload.link;
  // The app replaces an earlier notification that has the same `collapse` value (it is the
  // notification tag). No `android.collapse_key` on purpose: FCM keeps at most four different
  // collapse keys for a device that is offline, so a key per liked post would drop like pushes
  // once five posts were liked while the phone was off.
  if (message.collapseId) data.collapse = message.collapseId;
  // Give up after a day, like APNs; stale social pushes aren't useful.
  const android: Record<string, string> = { priority: "HIGH", ttl: "86400s" };
  return new Request(`https://fcm.googleapis.com/v1/projects/${encodeURIComponent(projectId)}/messages:send`, {
    method: "POST",
    headers: { authorization: `Bearer ${accessToken}`, "content-type": "application/json" },
    body: JSON.stringify({ message: { token, data, android } }),
  });
}

/** The `error` object of a failed FCM v1 response. */
export type FcmError = {
  status?: string;
  message?: string;
  details?: Array<Record<string, unknown>>;
};

/** FCM's own code (`UNREGISTERED`, `SENDER_ID_MISMATCH`, …) when the response has one, else the RPC status. */
export function fcmErrorCode(error: FcmError | undefined): string | undefined {
  for (const detail of error?.details ?? []) {
    if (typeof detail.errorCode === "string" && detail.errorCode) return detail.errorCode;
  }
  return error?.status || undefined;
}

/** True when an INVALID_ARGUMENT is about the registration token, not about our payload. */
function namesToken(error: FcmError | undefined): boolean {
  if (/registration token/i.test(error?.message ?? "")) return true;
  return (error?.details ?? []).some((detail) =>
    Array.isArray(detail.fieldViolations) && detail.fieldViolations.some((violation) =>
      /(^|\.)token$/i.test(String((violation as { field?: unknown })?.field ?? ""))));
}

/**
 * What to do with an FCM response. A token FCM no longer knows (UNREGISTERED), one that is
 * malformed, and one that belongs to another Firebase project can never be delivered: remove it.
 *
 * A token is removed only when FCM's own error code is about the token. A 404 without
 * UNREGISTERED can be about the request (for example a wrong FCM_PROJECT_ID) and would
 * otherwise delete every Android token the run touches; it is a failed send instead.
 */
export function fcmOutcome(status: number, error?: FcmError): DeliveryOutcome {
  if (status === 200) return "sent";
  const code = fcmErrorCode(error);
  if (code === "UNREGISTERED") return "remove-token";
  if (status === 400 && code === "INVALID_ARGUMENT" && namesToken(error)) return "remove-token";
  if (status === 403 && code === "SENDER_ID_MISMATCH") return "remove-token";
  if (status === 401) return "refresh-auth";
  return "failed";
}
