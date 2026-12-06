import assert from "node:assert/strict";
import { type ClaimedPush, pushMessage } from "./apns.ts";
import {
  FcmAccessTokenCache, fcmErrorCode, fcmOutcome, fcmRequest, fcmScope, fcmTokenUrl, importFcmKey, serviceAccountJwt,
} from "./fcm.ts";

const fromBase64url = (value: string) =>
  Uint8Array.from(atob(value.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - value.length % 4) % 4)),
    (c) => c.charCodeAt(0));
const decodeJson = (value: string) => JSON.parse(new TextDecoder().decode(fromBase64url(value)));

let pair: Promise<{ pem: string; publicKey: CryptoKey }> | undefined;
/** A service-account style key: PKCS#8 PEM in 64-character lines, as in the downloaded JSON. */
function testKey() {
  pair ??= (async () => {
    const keys = await crypto.subtle.generateKey(
      { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
      true, ["sign", "verify"]);
    const der = new Uint8Array(await crypto.subtle.exportKey("pkcs8", keys.privateKey));
    let binary = "";
    for (const byte of der) binary += String.fromCharCode(byte);
    const pem = `-----BEGIN PRIVATE KEY-----\n${btoa(binary).match(/.{1,64}/g)!.join("\n")}\n-----END PRIVATE KEY-----\n`;
    return { pem, publicKey: keys.publicKey };
  })();
  return pair;
}

const EMAIL = "firebase-adminsdk-abc12@handstrudel.iam.gserviceaccount.com";
const VIDEO = "11111111-1111-1111-1111-111111111111";
const TOKEN = "dQw4w9WgXcQ:APA91bHPixel_-AbCdEfGhIjKlMnOpQrStUvWxYz0123456789";

const row = (overrides: Partial<ClaimedPush>): ClaimedPush => ({
  id: "n1", kind: "like", actor_username: "maya", actor_count: 1, video_id: VIDEO,
  comment_body: null, video_caption: null, challenge_title: null, tokens: [], android_tokens: [TOKEN], ...overrides,
});

const fcmError = (errorCode: string, status: string, message = "") => ({
  status, message, details: [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode }],
});

/** A token endpoint that hands out `access-1`, `access-2`, … and records each request. */
function tokenEndpoint(answer: (n: number) => Response = (n) =>
  new Response(JSON.stringify({ access_token: `access-${n}`, expires_in: 3599, token_type: "Bearer" }), { status: 200 })) {
  const requests: Array<{ url: string; method: string; contentType: string | null; form: URLSearchParams }> = [];
  const fetch = async (request: Request) => {
    requests.push({ url: request.url, method: request.method, contentType: request.headers.get("content-type"),
                    form: new URLSearchParams(await request.text()) });
    return answer(requests.length);
  };
  return { fetch, requests };
}

Deno.test("signs an RS256 service-account assertion for the messaging scope", async () => {
  const { pem, publicKey } = await testKey();
  const jwt = await serviceAccountJwt(await importFcmKey(pem), EMAIL, 1_800_000_000);
  const [header, claims, signature] = jwt.split(".");
  assert.deepEqual(decodeJson(header), { alg: "RS256", typ: "JWT" });
  assert.deepEqual(decodeJson(claims), {
    iss: EMAIL, sub: EMAIL, aud: "https://oauth2.googleapis.com/token",
    scope: "https://www.googleapis.com/auth/firebase.messaging", iat: 1_800_000_000, exp: 1_800_003_600,
  });
  assert.equal(fcmTokenUrl, "https://oauth2.googleapis.com/token");
  assert.equal(fcmScope, "https://www.googleapis.com/auth/firebase.messaging");
  assert.ok(await crypto.subtle.verify("RSASSA-PKCS1-v1_5", publicKey, fromBase64url(signature),
    new TextEncoder().encode(`${header}.${claims}`)));
});

Deno.test("accepts a private key pasted with escaped newlines, and rejects an empty one", async () => {
  const { pem } = await testKey();
  await importFcmKey(pem.replace(/\n/g, "\\n"));
  assert.throws(() => importFcmKey(""), /FCM_PRIVATE_KEY is empty/);
  assert.throws(() => importFcmKey("-----BEGIN PRIVATE KEY-----\\n-----END PRIVATE KEY-----"), /FCM_PRIVATE_KEY is empty/);
});

Deno.test("exchanges the assertion for an access token with the JWT bearer grant", async () => {
  const { pem, publicKey } = await testKey();
  const endpoint = tokenEndpoint();
  const cache = new FcmAccessTokenCache(() => importFcmKey(pem), EMAIL, endpoint.fetch, () => 1_800_000_000);
  assert.equal(await cache.get(), "access-1");
  const [request] = endpoint.requests;
  assert.equal(request.url, "https://oauth2.googleapis.com/token");
  assert.equal(request.method, "POST");
  assert.equal(request.contentType, "application/x-www-form-urlencoded");
  assert.deepEqual([...request.form.keys()].sort(), ["assertion", "grant_type"]);
  assert.equal(request.form.get("grant_type"), "urn:ietf:params:oauth:grant-type:jwt-bearer");
  const [header, claims, signature] = request.form.get("assertion")!.split(".");
  assert.equal(decodeJson(claims).iss, EMAIL);
  assert.equal(decodeJson(claims).iat, 1_800_000_000);
  assert.ok(await crypto.subtle.verify("RSASSA-PKCS1-v1_5", publicKey, fromBase64url(signature),
    new TextEncoder().encode(`${header}.${claims}`)));
});

Deno.test("reuses an access token until five minutes before it expires", async () => {
  const { pem } = await testKey();
  let now = 1_800_000_000;
  const endpoint = tokenEndpoint();
  const cache = new FcmAccessTokenCache(() => importFcmKey(pem), EMAIL, endpoint.fetch, () => now);
  assert.equal(await cache.get(), "access-1");
  now += 3599 - 5 * 60 - 1;
  assert.equal(await cache.get(), "access-1");
  now += 1;
  assert.equal(await cache.get(), "access-2", "inside the last five minutes a new token is requested");
  cache.invalidate();
  assert.equal(await cache.get(), "access-3", "a 401 from FCM invalidates the cached token");
  assert.equal(endpoint.requests.length, 3);
});

Deno.test("sends that start together share one token exchange", async () => {
  const { pem } = await testKey();
  const endpoint = tokenEndpoint();
  const cache = new FcmAccessTokenCache(() => importFcmKey(pem), EMAIL, endpoint.fetch);
  assert.deepEqual(await Promise.all([cache.get(), cache.get(), cache.get()]), ["access-1", "access-1", "access-1"]);
  assert.equal(endpoint.requests.length, 1);
});

Deno.test("a refused exchange fails without leaking the response, and the next call tries again", async () => {
  const { pem } = await testKey();
  const endpoint = tokenEndpoint((n) => n === 1
    ? new Response(JSON.stringify({ error: "invalid_grant", error_description: "Invalid JWT Signature. secret detail" }), { status: 400 })
    : n === 2
    ? new Response("<html>bad gateway</html>", { status: 502 })
    : new Response(JSON.stringify({ access_token: "access-ok" }), { status: 200 }));
  const cache = new FcmAccessTokenCache(() => importFcmKey(pem), EMAIL, endpoint.fetch, () => 1_800_000_000);
  await assert.rejects(cache.get(), (e: Error) => e.message === "FCM auth 400 invalid_grant");
  await assert.rejects(cache.get(), (e: Error) => e.message === "FCM auth 502");
  assert.equal(await cache.get(), "access-ok", "a response without expires_in is kept for an hour");
  assert.equal(await cache.get(), "access-ok");
  assert.equal(endpoint.requests.length, 3);
});

Deno.test("builds a data-only FCM v1 message from the same text as the APNs alert", async () => {
  const like = pushMessage(row({ actor_count: 3 }));
  const request = fcmRequest("handstrudel", TOKEN, "ya29.token", like);
  assert.equal(request.url, "https://fcm.googleapis.com/v1/projects/handstrudel/messages:send");
  assert.equal(request.method, "POST");
  assert.equal(request.headers.get("authorization"), "Bearer ya29.token");
  assert.equal(request.headers.get("content-type"), "application/json");
  const body = JSON.parse(await request.text());
  assert.deepEqual(body, {
    message: {
      token: TOKEN,
      data: { title: "HandStrudel", body: "@maya and 2 others liked your post.", kind: "like",
              link: `handstrudel://watch/${VIDEO}`, collapse: `like-${VIDEO}` },
      // No collapse_key: FCM keeps at most four collapse keys per offline device, so a key
      // per liked post could drop like pushes. The app replaces by `data.collapse` instead.
      android: { priority: "HIGH", ttl: "86400s" },
    },
  });
  assert.ok(!("notification" in body.message), "data-only: the app builds the notification");
  for (const value of Object.values(body.message.data)) assert.equal(typeof value, "string");
});

Deno.test("leaves out the link and the collapse value when the notification has none", async () => {
  const comment = JSON.parse(await fcmRequest("p", TOKEN, "t", pushMessage(row({ kind: "comment", comment_body: "so good" }))).text());
  assert.deepEqual(comment.message.data, { title: "HandStrudel", body: "@maya commented: so good", kind: "comment",
                                           link: `handstrudel://comments/${VIDEO}` });
  assert.deepEqual(comment.message.android, { priority: "HIGH", ttl: "86400s" });

  const noVideo = JSON.parse(await fcmRequest("p", TOKEN, "t", pushMessage(row({ kind: "challenge", video_id: null, challenge_title: null }))).text());
  assert.deepEqual(noVideo.message.data, { title: "New weekly challenge", body: "This week's challenge is live. Play along now.",
                                           kind: "challenge" });

  for (const kind of ["remix", "take_reply", "like", "comment", "following_post", "challenge"] as const) {
    const apns = pushMessage(row({ kind }));
    const data = JSON.parse(await fcmRequest("p", TOKEN, "t", apns).text()).message.data;
    assert.deepEqual({ title: data.title, body: data.body }, apns.payload.aps.alert, kind);
    assert.equal(data.kind, kind);
    assert.equal(data.link, apns.payload.link);
  }
});

Deno.test("escapes the project id in the URL", () => {
  assert.equal(fcmRequest("my project/1", TOKEN, "t", pushMessage(row({}))).url,
    "https://fcm.googleapis.com/v1/projects/my%20project%2F1/messages:send");
});

Deno.test("reads FCM's own error code, falling back to the RPC status", () => {
  assert.equal(fcmErrorCode(fcmError("UNREGISTERED", "NOT_FOUND")), "UNREGISTERED");
  assert.equal(fcmErrorCode({ status: "UNAVAILABLE" }), "UNAVAILABLE");
  assert.equal(fcmErrorCode({ status: "INVALID_ARGUMENT", details: [{ "@type": "type.googleapis.com/google.rpc.BadRequest" }] }),
    "INVALID_ARGUMENT");
  assert.equal(fcmErrorCode(undefined), undefined);
  assert.equal(fcmErrorCode({}), undefined);
});

Deno.test("removes only tokens that can never be delivered", () => {
  assert.equal(fcmOutcome(200), "sent");
  assert.equal(fcmOutcome(404, fcmError("UNREGISTERED", "NOT_FOUND", "Requested entity was not found.")), "remove-token");
  assert.equal(fcmOutcome(410, fcmError("UNREGISTERED", "NOT_FOUND")), "remove-token", "UNREGISTERED at any status");
  assert.equal(fcmOutcome(400, fcmError("INVALID_ARGUMENT", "INVALID_ARGUMENT",
    "The registration token is not a valid FCM registration token")), "remove-token");
  assert.equal(fcmOutcome(400, { status: "INVALID_ARGUMENT", message: "Invalid argument",
    details: [{ "@type": "type.googleapis.com/google.rpc.BadRequest", fieldViolations: [{ field: "message.token", description: "Invalid registration token" }] }] }),
    "remove-token");
  assert.equal(fcmOutcome(403, fcmError("SENDER_ID_MISMATCH", "PERMISSION_DENIED")), "remove-token");

  // Our own mistakes and Google's bad days keep the token.
  // A 404 that does not say UNREGISTERED is about the request (a wrong FCM_PROJECT_ID, a
  // proxy's error page): deleting on it would remove every Android token the run touches.
  assert.equal(fcmOutcome(404), "failed");
  assert.equal(fcmOutcome(404, { status: "NOT_FOUND", message: "Requested entity was not found." }), "failed");
  assert.equal(fcmOutcome(404, { status: "NOT_FOUND", message: "Project not found",
    details: [{ "@type": "type.googleapis.com/google.rpc.ErrorInfo", reason: "PROJECT_NOT_FOUND" }] }), "failed");
  assert.equal(fcmOutcome(400, fcmError("INVALID_ARGUMENT", "INVALID_ARGUMENT", "Invalid value at 'message.data[2].value' (TYPE_STRING)")), "failed");
  assert.equal(fcmOutcome(400, { status: "INVALID_ARGUMENT", message: "Invalid JSON payload",
    details: [{ fieldViolations: [{ field: "message.android.ttl" }] }] }), "failed");
  assert.equal(fcmOutcome(403, { status: "PERMISSION_DENIED", message: "Permission 'cloudmessaging.messages.create' denied" }), "failed");
  assert.equal(fcmOutcome(429, fcmError("QUOTA_EXCEEDED", "RESOURCE_EXHAUSTED")), "failed");
  assert.equal(fcmOutcome(500, fcmError("INTERNAL", "INTERNAL")), "failed");
  assert.equal(fcmOutcome(503, fcmError("UNAVAILABLE", "UNAVAILABLE")), "failed");
  assert.equal(fcmOutcome(401, { status: "UNAUTHENTICATED" }), "refresh-auth");
});
