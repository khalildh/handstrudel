// POST from pg_cron (push_internal.kick_dispatcher) → sends due notifications through APNs
// (iOS) and FCM (Android). Authenticated by the shared PUSH_DISPATCH_SECRET, not a user session.
// Deno's fetch negotiates HTTP/2 with APNs over ALPN, which APNs requires.
//
// The two transports are configured independently: APNs by the five APNS_* secrets, FCM by the
// three FCM_* secrets (the fields of a Firebase service-account key). With only one of them set
// the function sends through that one and leaves the other platform's devices alone.
import { admin, handler, HttpError } from "../_shared/r2.ts";
import { ApnsTokenCache, type ClaimedPush, importApnsKey, sameSecret } from "../_shared/apns.ts";
import { FcmAccessTokenCache, importFcmKey } from "../_shared/fcm.ts";
import { type ApnsTransport, dispatch, type FcmTransport, noTransportReason, pushSecrets } from "../_shared/push-dispatch.ts";

const env = (name: string) => {
  const value = Deno.env.get(name);
  if (!value) throw new HttpError(500, `${name} is not set`);
  return value;
};

let apnsAuth: ApnsTokenCache | undefined;
let fcmAuth: FcmAccessTokenCache | undefined;
let warnedAboutPartialSecrets = false;

Deno.serve(handler(async (req) => {
  if (req.method !== "POST") throw new HttpError(405, "POST only");
  if (!sameSecret(req.headers.get("x-push-secret") ?? "", env("PUSH_DISPATCH_SECRET"))) {
    throw new HttpError(401, "unauthorized");
  }
  const secrets = pushSecrets((name) => Deno.env.get(name));
  if (!secrets.apns && !secrets.fcm) {
    throw new HttpError(500, `No push transport is configured: ${noTransportReason(secrets)}`);
  }
  // A transport that is off although someone tried to set it up (some of its secrets, or a
  // value that cannot be used, such as a misspelt APNS_ENV): say so once, without values.
  // The other transport keeps sending.
  if (!warnedAboutPartialSecrets) {
    warnedAboutPartialSecrets = true;
    for (const problem of secrets.problems) console.error("A push transport is off:", problem);
    if (!secrets.apns && secrets.missing.apns.length && secrets.missing.apns.length < 5) {
      console.warn("APNs is off:", secrets.missing.apns.join(", "), "not set");
    }
    if (!secrets.fcm && secrets.missing.fcm.length && secrets.missing.fcm.length < 3) {
      console.warn("FCM is off:", secrets.missing.fcm.join(", "), "not set");
    }
  }

  let apns: ApnsTransport | undefined;
  if (secrets.apns) {
    const { privateKey, keyId, teamId, bundleId, env: apnsEnv } = secrets.apns;
    apnsAuth ??= new ApnsTokenCache(() => importApnsKey(privateKey), keyId, teamId);
    apns = { env: apnsEnv, bundleId, auth: apnsAuth };
  }
  let fcm: FcmTransport | undefined;
  if (secrets.fcm) {
    const { projectId, clientEmail, privateKey } = secrets.fcm;
    fcmAuth ??= new FcmAccessTokenCache(() => importFcmKey(privateKey), clientEmail, (request) => fetch(request));
    fcm = { projectId, auth: fcmAuth };
  }
  const db = admin();

  return await dispatch({
    apns,
    fcm,
    fetch: (request) => fetch(request),
    deadline: Date.now() + 40_000,
    db: {
      async claim(batchSize, apnsEnv) {
        const { data, error } = await db.rpc("claim_push_notifications",
          { batch_size: batchSize, apns_environment: apnsEnv });
        if (error) throw new HttpError(500, error.message);
        return (data ?? []) as ClaimedPush[];
      },
      async finish(id, result) {
        const { error } = await db.from("notifications").update(result.delivered
          ? { status: "sent", sent_at: new Date().toISOString(), last_error: null }
          : { status: "failed", last_error: result.error })
          .eq("id", id);
        if (error) console.error("Couldn't record push result", error.message);
      },
      async removeTokens(tokens) {
        // The filter travels in the URL and FCM tokens are long, so delete a few at a time.
        for (let i = 0; i < tokens.length; i += 20) {
          const { error } = await db.from("device_tokens").delete().in("token", tokens.slice(i, i + 20));
          if (error) console.error("Couldn't remove invalid device tokens", error.message);
        }
      },
    },
  });
}));
