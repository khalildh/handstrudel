// The send-push loop, with the database and network injected so it can be tested
// against a mocked APNs and a mocked FCM.
import {
  type ApnsEnvironment, apnsEnvironment, type ApnsTokenCache, apnsRequest, type ClaimedPush, type DeliveryOutcome,
  deliveryOutcome, type PushMessage, pushMessage,
} from "./apns.ts";
import { type FcmAccessTokenCache, type FcmError, fcmErrorCode, fcmOutcome, fcmRequest } from "./fcm.ts";

export type DispatchDb = {
  /** `claim_push_notifications`: marks due rows as sending and returns them. */
  claim(batchSize: number, env: ApnsEnvironment): Promise<ClaimedPush[]>;
  finish(id: string, result: { delivered: true } | { delivered: false; error: string }): Promise<void>;
  /** Deletes dead tokens, APNs and FCM alike (a token is unique across both). */
  removeTokens(tokens: string[]): Promise<void>;
};

/** iOS devices. Present when the five `APNS_*` secrets are set. */
export type ApnsTransport = { env: ApnsEnvironment; bundleId: string; auth: ApnsTokenCache };
/** Android devices. Present when the three `FCM_*` secrets are set. */
export type FcmTransport = { projectId: string; auth: FcmAccessTokenCache };

export type DispatchOptions = {
  db: DispatchDb;
  /**
   * The two transports are independent; at least one should be given. A device whose transport
   * is missing is left alone: nothing is sent to it, its token is kept, and it does not count
   * as delivered.
   */
  apns?: ApnsTransport;
  fcm?: FcmTransport;
  fetch: (request: Request) => Promise<Response>;
  /** Stop claiming new batches after this time (ms since epoch). */
  deadline: number;
  batchSize?: number;
};

export type DispatchTotals = { sent: number; failed: number; removedTokens: number };

type SendResult = { outcome: DeliveryOutcome; detail: string };

export async function dispatch(options: DispatchOptions): Promise<DispatchTotals> {
  const { db, apns, fcm, deadline } = options;
  const batchSize = options.batchSize ?? 100;
  const totals = { sent: 0, failed: 0, removedTokens: 0 };
  while (Date.now() < deadline) {
    // Without APNs the environment only decides which iOS tokens are listed; none are used.
    const batch = await db.claim(batchSize, apns?.env ?? "production");
    if (!batch.length) break;

    const deadTokens = new Set<string>();
    for (let i = 0; i < batch.length; i += 10) {
      await Promise.all(batch.slice(i, i + 10).map(async (notification) => {
        let delivered = false;
        let lastError = "no devices";
        let message: PushMessage | undefined;
        try {
          message = pushMessage(notification);
        } catch (e) {
          lastError = e instanceof Error ? e.message : String(e);
        }
        const iosDevices = notification.tokens ?? [];
        // A database from before the Android migration returns no such column.
        const androidDevices = notification.android_tokens ?? [];
        const record = (device: string, result: SendResult) => {
          if (result.outcome === "sent") delivered = true;
          else if (result.outcome === "remove-token") deadTokens.add(device);
          else lastError = result.detail;
        };
        if (message) {
          if (iosDevices.length && !apns) lastError = "APNs is not configured";
          if (androidDevices.length && !fcm) lastError = "FCM is not configured";
          for (const device of apns ? iosDevices : []) record(device, await sendApns(apns!, device, message));
          for (const device of fcm ? androidDevices : []) record(device, await sendFcm(fcm!, device, message));
        }
        await db.finish(notification.id, delivered ? { delivered } : { delivered, error: lastError.slice(0, 200) });
        if (delivered) totals.sent++;
        else totals.failed++;
      }));
    }
    if (deadTokens.size) {
      await db.removeTokens([...deadTokens]);
      totals.removedTokens += deadTokens.size;
    }
    if (batch.length < batchSize) break;
  }
  return totals;

  async function sendApns(apns: ApnsTransport, device: string, message: PushMessage): Promise<SendResult> {
    for (let attempt = 0; attempt < 2; attempt++) {
      let response: Response;
      try {
        response = await options.fetch(apnsRequest(apns.env, device, apns.bundleId, await apns.auth.get(), message));
      } catch (e) {
        return { outcome: "failed", detail: e instanceof Error ? e.message : String(e) };
      }
      const reason = response.status === 200
        ? undefined
        : ((await response.json().catch(() => ({}))) as { reason?: string }).reason;
      if (response.status === 200) await response.body?.cancel();
      const outcome = deliveryOutcome(response.status, reason);
      if (outcome === "refresh-auth" && attempt === 0) {
        apns.auth.invalidate();
        continue;
      }
      return { outcome, detail: `APNs ${response.status} ${reason ?? ""}`.trim() };
    }
    return { outcome: "failed", detail: "APNs auth rejected" };
  }

  async function sendFcm(fcm: FcmTransport, device: string, message: PushMessage): Promise<SendResult> {
    for (let attempt = 0; attempt < 2; attempt++) {
      let response: Response;
      try {
        // `auth.get()` is inside the try: a failed token exchange fails this send, not the run.
        response = await options.fetch(fcmRequest(fcm.projectId, device, await fcm.auth.get(), message));
      } catch (e) {
        return { outcome: "failed", detail: e instanceof Error ? e.message : String(e) };
      }
      const error = response.status === 200
        ? undefined
        : ((await response.json().catch(() => ({}))) as { error?: FcmError } | null)?.error;
      if (response.status === 200) await response.body?.cancel();
      const outcome = fcmOutcome(response.status, error);
      if (outcome === "refresh-auth" && attempt === 0) {
        fcm.auth.invalidate();
        continue;
      }
      return { outcome, detail: `FCM ${response.status} ${fcmErrorCode(error) ?? ""}`.trim() };
    }
    return { outcome: "failed", detail: "FCM auth rejected" };
  }
}

/** The secrets of each transport, when all of them are set and usable. */
export type PushSecrets = {
  apns?: { privateKey: string; keyId: string; teamId: string; bundleId: string; env: ApnsEnvironment };
  fcm?: { projectId: string; clientEmail: string; privateKey: string };
  /** Secrets that are missing, per transport that is not configured (for the error and the log). */
  missing: { apns: string[]; fcm: string[] };
  /**
   * Why a transport is off although all of its secrets are set: one of them has a value that
   * cannot be used. Names the secret and what it must be, never the value.
   */
  problems: string[];
};

const APNS_SECRETS = ["APNS_PRIVATE_KEY", "APNS_KEY_ID", "APNS_TEAM_ID", "APNS_BUNDLE_ID", "APNS_ENV"];
const FCM_SECRETS = ["FCM_PROJECT_ID", "FCM_CLIENT_EMAIL", "FCM_PRIVATE_KEY"];

/**
 * Reads which transports are configured. Each is all or nothing: APNs needs its five secrets,
 * FCM the three fields of a Firebase service-account key. An empty value counts as not set.
 *
 * The transports are independent here too: an `APNS_ENV` that is neither `sandbox` nor
 * `production` turns APNs off and is reported in `problems`; it does not stop FCM.
 */
export function pushSecrets(get: (name: string) => string | undefined): PushSecrets {
  const value = (name: string) => get(name) || undefined;
  const missing = { apns: APNS_SECRETS.filter((name) => !value(name)), fcm: FCM_SECRETS.filter((name) => !value(name)) };
  const secrets: PushSecrets = { missing, problems: [] };
  if (!missing.apns.length) {
    try {
      secrets.apns = {
        privateKey: value("APNS_PRIVATE_KEY")!, keyId: value("APNS_KEY_ID")!, teamId: value("APNS_TEAM_ID")!,
        bundleId: value("APNS_BUNDLE_ID")!, env: apnsEnvironment(value("APNS_ENV")),
      };
    } catch (e) {
      secrets.problems.push(e instanceof Error ? e.message : String(e));
    }
  }
  if (!missing.fcm.length) {
    secrets.fcm = {
      projectId: value("FCM_PROJECT_ID")!, clientEmail: value("FCM_CLIENT_EMAIL")!, privateKey: value("FCM_PRIVATE_KEY")!,
    };
  }
  return secrets;
}

/**
 * Why no push can be sent, for the 500 the function answers when neither transport is usable:
 * the unusable values first, then the secrets that are not set. Never contains a value.
 */
export function noTransportReason(secrets: PushSecrets): string {
  const unset = [...secrets.missing.apns, ...secrets.missing.fcm];
  return [...secrets.problems, ...(unset.length ? [`${unset.join(", ")} not set`] : [])].join("; ");
}
