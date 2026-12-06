import assert from "node:assert/strict";
import { ApnsTokenCache, type ClaimedPush, importApnsKey } from "./apns.ts";
import { FcmAccessTokenCache, fcmTokenUrl, importFcmKey } from "./fcm.ts";
import { dispatch, type DispatchDb, noTransportReason, pushSecrets } from "./push-dispatch.ts";

const fromBase64url = (value: string) =>
  Uint8Array.from(atob(value.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - value.length % 4) % 4)),
    (c) => c.charCodeAt(0));

async function keyPair() {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const der = new Uint8Array(await crypto.subtle.exportKey("pkcs8", pair.privateKey));
  return { pem: `-----BEGIN PRIVATE KEY-----\n${btoa(String.fromCharCode(...der))}\n-----END PRIVATE KEY-----`,
           publicKey: pair.publicKey };
}

let serviceAccountPem: Promise<string> | undefined;
/** One RSA service-account key for the whole file (generating one is slow). */
function serviceAccountKey(): Promise<string> {
  serviceAccountPem ??= (async () => {
    const pair = await crypto.subtle.generateKey(
      { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
      true, ["sign", "verify"]);
    const der = new Uint8Array(await crypto.subtle.exportKey("pkcs8", pair.privateKey));
    let binary = "";
    for (const byte of der) binary += String.fromCharCode(byte);
    return `-----BEGIN PRIVATE KEY-----\n${btoa(binary)}\n-----END PRIVATE KEY-----\n`;
  })();
  return serviceAccountPem;
}

const GOOD = "aa".repeat(32);
const GONE = "bb".repeat(32);
const BAD = "cc".repeat(32);
const VIDEO = "11111111-1111-1111-1111-111111111111";
// FCM registration tokens: mixed case, with ':' '-' and '_'.
const PIXEL = "dQw4w9WgXcQ:APA91bHPixel_-AbCdEfGhIjKlMnOpQrStUvWxYz0123456789";
const OLD_PHONE = "fGh1jKlMn0P:APA91bGOldPhone_-ZyXwVuTsRqPoNmLkJiHgFeDcBa9876543210";
const OTHER_PROJECT = "zZ9yY8xX7wW:APA91bFOtherProject_-0a1b2c3d4e5f6g7h8i9j";

/** A fake database: one batch of claimed rows, then nothing. Records what the sender writes back. */
function fakeDb(batch: ClaimedPush[]) {
  const finished = new Map<string, unknown>();
  const removed: string[][] = [];
  const claims: unknown[][] = [];
  let served = false;
  const db: DispatchDb = {
    async claim(batchSize, env) {
      claims.push([batchSize, env]);
      if (served) return [];
      served = true;
      return batch;
    },
    async finish(id, result) { finished.set(id, result); },
    async removeTokens(tokens) { removed.push(tokens); },
  };
  return { db, finished, removed, claims };
}

type Recorded = { url: string; headers: Record<string, string>; body: Record<string, unknown> };

/** Mock APNs: answers per device token, the way api.push.apple.com does. */
function mockApns(answers: Record<string, Array<[number, string?]>>) {
  const requests: Recorded[] = [];
  const fetch = async (request: Request) => {
    const headers: Record<string, string> = {};
    request.headers.forEach((value, key) => { headers[key] = value; });
    requests.push({ url: request.url, headers, body: JSON.parse(await request.text()) });
    const device = new URL(request.url).pathname.split("/").pop()!;
    const [status, reason] = answers[device].shift() ?? [500, "Unexpected"];
    return new Response(reason ? JSON.stringify({ reason }) : null, { status });
  };
  return { fetch, requests };
}

type FcmAnswer = [number, { status?: string; message?: string; details?: unknown[] }?];
const fcmError = (errorCode: string, status: string, message = "") => ({
  status, message, details: [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode }],
});

/**
 * Mock Google: the OAuth token endpoint hands out `access-1`, `access-2`, …, and FCM answers per
 * registration token, the way fcm.googleapis.com does. Requests to APNs go to [apns] when given.
 */
function mockGoogle(answers: Record<string, FcmAnswer[]>, apns?: (request: Request) => Promise<Response>) {
  const sends: Recorded[] = [];
  const exchanges: string[] = [];
  const fetch = async (request: Request) => {
    if (request.url === fcmTokenUrl) {
      exchanges.push(await request.text());
      return new Response(JSON.stringify({ access_token: `access-${exchanges.length}`, expires_in: 3599, token_type: "Bearer" }),
        { status: 200 });
    }
    if (!request.url.startsWith("https://fcm.googleapis.com/")) {
      if (apns) return apns(request);
      throw new Error(`unexpected request to ${request.url}`);
    }
    const headers: Record<string, string> = {};
    request.headers.forEach((value, key) => { headers[key] = value; });
    const body = JSON.parse(await request.text());
    sends.push({ url: request.url, headers, body });
    const [status, error] = answers[body.message.token]?.shift() ?? [500, { status: "INTERNAL" }];
    return new Response(JSON.stringify(status === 200 ? { name: "projects/handstrudel/messages/1" } : { error }), { status });
  };
  return { fetch, sends, exchanges };
}

async function fcmTransport(fetch: (request: Request) => Promise<Response>) {
  const pem = await serviceAccountKey();
  return { projectId: "handstrudel", auth: new FcmAccessTokenCache(() => importFcmKey(pem), "push@handstrudel.iam.gserviceaccount.com", fetch) };
}

Deno.test("sends each claimed push to APNs with a signed request and records the outcome", async () => {
  const { pem, publicKey } = await keyPair();
  const like: ClaimedPush = {
    id: "like-1", kind: "like", actor_username: "maya", actor_count: 5, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [GOOD, GONE],
  };
  const comment: ClaimedPush = {
    id: "comment-1", kind: "comment", actor_username: "leo", actor_count: 1, video_id: VIDEO,
    comment_body: "love the bassline", video_caption: null, challenge_title: null, tokens: [BAD],
  };
  const { db, finished, removed, claims } = fakeDb([like, comment]);
  const apns = mockApns({ [GOOD]: [[200]], [GONE]: [[410, "Unregistered"]], [BAD]: [[400, "BadDeviceToken"]] });

  const totals = await dispatch({
    db, fetch: apns.fetch, deadline: Date.now() + 5_000,
    apns: { env: "production", bundleId: "com.handstrudel.app",
            auth: new ApnsTokenCache(() => importApnsKey(pem), "KEY1234567", "TVAG3T3Y65") },
  });

  assert.deepEqual(claims[0], [100, "production"]);
  assert.equal(apns.requests.length, 3);
  const toGood = apns.requests.find((r) => r.url.endsWith(GOOD))!;
  assert.equal(toGood.url, `https://api.push.apple.com/3/device/${GOOD}`);
  assert.equal(toGood.headers["apns-topic"], "com.handstrudel.app");
  assert.equal(toGood.headers["apns-push-type"], "alert");
  assert.equal(toGood.headers["apns-priority"], "10");
  assert.equal(toGood.headers["apns-collapse-id"], `like-${VIDEO}`);
  assert.deepEqual(toGood.body, {
    aps: { alert: { title: "HandStrudel", body: "@maya and 4 others liked your post." }, sound: "default", "thread-id": "like" },
    link: `handstrudel://watch/${VIDEO}`, kind: "like",
  });

  // The bearer token is an ES256 JWT for this team and key that verifies with the key's public half.
  const jwt = toGood.headers.authorization.replace(/^bearer /, "");
  const [header, claimsPart, signature] = jwt.split(".");
  assert.deepEqual(JSON.parse(new TextDecoder().decode(fromBase64url(header))), { alg: "ES256", kid: "KEY1234567" });
  assert.equal(JSON.parse(new TextDecoder().decode(fromBase64url(claimsPart))).iss, "TVAG3T3Y65");
  assert.ok(await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, publicKey, fromBase64url(signature),
    new TextEncoder().encode(`${header}.${claimsPart}`)));

  const toBad = apns.requests.find((r) => r.url.endsWith(BAD))!;
  assert.equal(toBad.body.link, `handstrudel://comments/${VIDEO}`);
  assert.equal(toBad.headers["apns-collapse-id"], undefined);

  // Delivered to one of two devices counts as sent; the dead tokens are removed.
  assert.deepEqual(finished.get("like-1"), { delivered: true });
  assert.deepEqual(finished.get("comment-1"), { delivered: false, error: "no devices" });
  assert.deepEqual(removed.map((batch) => [...batch].sort()), [[GONE, BAD]]);
  assert.deepEqual(totals, { sent: 1, failed: 1, removedTokens: 2 });
});

Deno.test("refreshes an expired provider token once and retries", async () => {
  const { pem } = await keyPair();
  const push: ClaimedPush = {
    id: "remix-1", kind: "remix", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [GOOD],
  };
  const { db, finished } = fakeDb([push]);
  const apns = mockApns({ [GOOD]: [[403, "ExpiredProviderToken"], [200]] });
  await dispatch({
    db, fetch: apns.fetch, deadline: Date.now() + 5_000,
    apns: { env: "sandbox", bundleId: "com.handstrudel.app", auth: new ApnsTokenCache(() => importApnsKey(pem), "KEY", "TEAM") },
  });
  assert.equal(apns.requests.length, 2);
  assert.equal(apns.requests[0].url, `https://api.sandbox.push.apple.com/3/device/${GOOD}`);
  assert.notEqual(apns.requests[0].headers.authorization, apns.requests[1].headers.authorization, "a new JWT is signed");
  assert.deepEqual(finished.get("remix-1"), { delivered: true });
});

Deno.test("keeps the failure reason when APNs is unavailable", async () => {
  const { pem } = await keyPair();
  const push: ClaimedPush = {
    id: "post-1", kind: "following_post", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: "night drive", challenge_title: null, tokens: [GOOD],
  };
  const { db, finished, removed } = fakeDb([push]);
  const apns = mockApns({ [GOOD]: [[503, "ServiceUnavailable"]] });
  const totals = await dispatch({
    db, fetch: apns.fetch, deadline: Date.now() + 5_000,
    apns: { env: "production", bundleId: "b", auth: new ApnsTokenCache(() => importApnsKey(pem), "KEY", "TEAM") },
  });
  assert.equal((apns.requests[0].body.aps as { alert: { body: string } }).alert.body, "@maya posted: night drive");
  assert.deepEqual(finished.get("post-1"), { delivered: false, error: "APNs 503 ServiceUnavailable" });
  assert.deepEqual(removed, [], "a transient failure keeps the token");
  assert.deepEqual(totals, { sent: 0, failed: 1, removedTokens: 0 });
});

Deno.test("stops when nothing is due or the deadline passed", async () => {
  const { db, claims } = fakeDb([]);
  const apns = mockApns({});
  const auth = new ApnsTokenCache(async () => { throw new Error("no key needed"); }, "KEY", "TEAM");
  const transport = { env: "production" as const, bundleId: "b", auth };
  assert.deepEqual(await dispatch({ db, apns: transport, fetch: apns.fetch, deadline: Date.now() + 5_000 }),
    { sent: 0, failed: 0, removedTokens: 0 });
  assert.equal(claims.length, 1);
  await dispatch({ db, apns: transport, fetch: apns.fetch, deadline: Date.now() - 1 });
  assert.equal(claims.length, 1, "no claim after the deadline");
  assert.equal(apns.requests.length, 0);
});

// ------------------------------------------------------------------------------- FCM

Deno.test("FCM only: sends Android devices a data message and leaves iOS tokens alone", async () => {
  const like: ClaimedPush = {
    id: "like-1", kind: "like", actor_username: "maya", actor_count: 2, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [GOOD], android_tokens: [PIXEL, OLD_PHONE],
  };
  const comment: ClaimedPush = {
    id: "comment-1", kind: "comment", actor_username: "leo", actor_count: 1, video_id: VIDEO,
    comment_body: "love the bassline", video_caption: null, challenge_title: null, tokens: [], android_tokens: [PIXEL],
  };
  const iosOnly: ClaimedPush = {
    id: "remix-1", kind: "remix", actor_username: "leo", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [GOOD], android_tokens: [],
  };
  const { db, finished, removed, claims } = fakeDb([like, comment, iosOnly]);
  const google = mockGoogle({
    [PIXEL]: [[200], [200]],
    [OLD_PHONE]: [[404, fcmError("UNREGISTERED", "NOT_FOUND", "Requested entity was not found.")]],
  });

  const totals = await dispatch({ db, fcm: await fcmTransport(google.fetch), fetch: google.fetch, deadline: Date.now() + 5_000 });

  assert.deepEqual(claims[0], [100, "production"], "without APNs the claim uses the default environment");
  assert.equal(google.exchanges.length, 1, "one access token serves the whole run");
  assert.equal(google.sends.length, 3, "nothing is sent for the iOS token");
  const toPixel = google.sends.find((r) => (r.body.message as { token: string }).token === PIXEL && (r.body.message as { data: { kind: string } }).data.kind === "like")!;
  assert.equal(toPixel.url, "https://fcm.googleapis.com/v1/projects/handstrudel/messages:send");
  assert.equal(toPixel.headers.authorization, "Bearer access-1");
  assert.equal(toPixel.headers["content-type"], "application/json");
  assert.deepEqual(toPixel.body, {
    message: {
      token: PIXEL,
      data: { title: "HandStrudel", body: "@maya and 1 other liked your post.", kind: "like",
              link: `handstrudel://watch/${VIDEO}`, collapse: `like-${VIDEO}` },
      android: { priority: "HIGH", ttl: "86400s" },
    },
  });
  const commentSend = google.sends.find((r) => (r.body.message as { data: { kind: string } }).data.kind === "comment")!;
  assert.deepEqual(commentSend.body, {
    message: {
      token: PIXEL,
      data: { title: "HandStrudel", body: "@leo commented: love the bassline", kind: "comment",
              link: `handstrudel://comments/${VIDEO}` },
      android: { priority: "HIGH", ttl: "86400s" },
    },
  });

  assert.deepEqual(finished.get("like-1"), { delivered: true });
  assert.deepEqual(finished.get("comment-1"), { delivered: true });
  assert.deepEqual(finished.get("remix-1"), { delivered: false, error: "APNs is not configured" },
    "an iOS device is not delivered to, and its token is kept");
  assert.deepEqual(removed, [[OLD_PHONE]], "the unregistered Android token is removed; the iOS token is not");
  assert.deepEqual(totals, { sent: 2, failed: 1, removedTokens: 1 });
});

Deno.test("APNs only: Android tokens are left alone and do not count as delivered", async () => {
  const { pem } = await keyPair();
  const both: ClaimedPush = {
    id: "like-1", kind: "like", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [GOOD], android_tokens: [PIXEL],
  };
  const androidOnly: ClaimedPush = {
    id: "comment-1", kind: "comment", actor_username: "leo", actor_count: 1, video_id: VIDEO,
    comment_body: "hi", video_caption: null, challenge_title: null, tokens: [], android_tokens: [PIXEL],
  };
  const { db, finished, removed } = fakeDb([both, androidOnly]);
  const apns = mockApns({ [GOOD]: [[200]] });
  const totals = await dispatch({
    db, fetch: apns.fetch, deadline: Date.now() + 5_000,
    apns: { env: "production", bundleId: "b", auth: new ApnsTokenCache(() => importApnsKey(pem), "KEY", "TEAM") },
  });
  assert.equal(apns.requests.length, 1);
  assert.deepEqual(finished.get("like-1"), { delivered: true });
  assert.deepEqual(finished.get("comment-1"), { delivered: false, error: "FCM is not configured" });
  assert.deepEqual(removed, []);
  assert.deepEqual(totals, { sent: 1, failed: 1, removedTokens: 0 });
});

Deno.test("both transports: a notification is delivered if any device on either platform accepted it", async () => {
  const { pem } = await keyPair();
  const toBoth: ClaimedPush = {
    id: "post-1", kind: "following_post", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: "night drive", challenge_title: null, tokens: [GOOD], android_tokens: [PIXEL],
  };
  const iosDown: ClaimedPush = {
    id: "post-2", kind: "following_post", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [BAD], android_tokens: [PIXEL],
  };
  const allDead: ClaimedPush = {
    id: "post-3", kind: "challenge", actor_username: null, actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: "Lo-fi week", tokens: [GONE], android_tokens: [OTHER_PROJECT],
  };
  const { db, finished, removed } = fakeDb([toBoth, iosDown, allDead]);
  const apns = mockApns({ [GOOD]: [[200]], [BAD]: [[503, "ServiceUnavailable"]], [GONE]: [[410, "Unregistered"]] });
  const google = mockGoogle({
    [PIXEL]: [[200], [200]],
    [OTHER_PROJECT]: [[403, fcmError("SENDER_ID_MISMATCH", "PERMISSION_DENIED")]],
  }, apns.fetch);

  const totals = await dispatch({
    db, fetch: google.fetch, deadline: Date.now() + 5_000,
    apns: { env: "production", bundleId: "com.handstrudel.app", auth: new ApnsTokenCache(() => importApnsKey(pem), "KEY", "TEAM") },
    fcm: await fcmTransport(google.fetch),
  });

  assert.equal(apns.requests.length, 3);
  assert.equal(google.sends.length, 3);
  // The same copy on both platforms, from the one pushMessage().
  const iosBody = (apns.requests.find((r) => r.url.endsWith(GOOD))!.body.aps as { alert: { title: string; body: string } }).alert;
  const androidData = google.sends.map((r) => (r.body.message as { data: { title: string; body: string } }).data)
    .find((data) => data.body.includes("night drive"))!;
  assert.equal(androidData.title, iosBody.title);
  assert.equal(androidData.body, iosBody.body);
  const challenge = google.sends.find((r) => (r.body.message as { token: string }).token === OTHER_PROJECT)!;
  assert.deepEqual((challenge.body.message as { data: unknown }).data, {
    title: "New weekly challenge", body: "Lo-fi week is live. Play along now.", kind: "challenge",
    link: `handstrudel://watch/${VIDEO}`,
  });

  assert.deepEqual(finished.get("post-1"), { delivered: true });
  assert.deepEqual(finished.get("post-2"), { delivered: true }, "the Android device got it although APNs failed");
  assert.deepEqual(finished.get("post-3"), { delivered: false, error: "no devices" });
  assert.deepEqual(removed.map((batch) => [...batch].sort()), [[GONE, OTHER_PROJECT].sort()],
    "dead tokens of both platforms are removed in one call");
  assert.deepEqual(totals, { sent: 2, failed: 1, removedTokens: 2 });
});

Deno.test("refreshes the FCM access token once after a 401 and retries", async () => {
  const push: ClaimedPush = {
    id: "remix-1", kind: "remix", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [], android_tokens: [PIXEL],
  };
  const { db, finished } = fakeDb([push]);
  const google = mockGoogle({ [PIXEL]: [[401, { status: "UNAUTHENTICATED" }], [200]] });
  await dispatch({ db, fcm: await fcmTransport(google.fetch), fetch: google.fetch, deadline: Date.now() + 5_000 });
  assert.equal(google.exchanges.length, 2, "a second access token is requested");
  assert.deepEqual(google.sends.map((r) => r.headers.authorization), ["Bearer access-1", "Bearer access-2"]);
  assert.deepEqual(finished.get("remix-1"), { delivered: true });

  // Still 401 with the new token: give up on this send and keep the token.
  const again = fakeDb([push]);
  const rejecting = mockGoogle({ [PIXEL]: [[401, { status: "UNAUTHENTICATED" }], [401, { status: "UNAUTHENTICATED" }]] });
  const totals = await dispatch({ db: again.db, fcm: await fcmTransport(rejecting.fetch), fetch: rejecting.fetch,
                                  deadline: Date.now() + 5_000 });
  assert.equal(rejecting.sends.length, 2, "one retry only");
  assert.deepEqual(again.finished.get("remix-1"), { delivered: false, error: "FCM 401 UNAUTHENTICATED" });
  assert.deepEqual(again.removed, []);
  assert.deepEqual(totals, { sent: 0, failed: 1, removedTokens: 0 });
});

Deno.test("keeps the failure reason and the token when FCM or its token endpoint is unavailable", async () => {
  const push: ClaimedPush = {
    id: "post-1", kind: "following_post", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [], android_tokens: [PIXEL],
  };
  const unavailable = fakeDb([push]);
  const google = mockGoogle({ [PIXEL]: [[503, fcmError("UNAVAILABLE", "UNAVAILABLE")]] });
  await dispatch({ db: unavailable.db, fcm: await fcmTransport(google.fetch), fetch: google.fetch, deadline: Date.now() + 5_000 });
  assert.deepEqual(unavailable.finished.get("post-1"), { delivered: false, error: "FCM 503 UNAVAILABLE" });
  assert.deepEqual(unavailable.removed, []);

  // A payload FCM rejects is our bug, not a dead token.
  const badPayload = fakeDb([push]);
  const strict = mockGoogle({ [PIXEL]: [[400, { status: "INVALID_ARGUMENT", message: "Invalid value at 'message.data[0].value'" }]] });
  await dispatch({ db: badPayload.db, fcm: await fcmTransport(strict.fetch), fetch: strict.fetch, deadline: Date.now() + 5_000 });
  assert.deepEqual(badPayload.finished.get("post-1"), { delivered: false, error: "FCM 400 INVALID_ARGUMENT" });
  assert.deepEqual(badPayload.removed, []);

  // The service account is refused: the send fails with the OAuth error, nothing is removed.
  const refused = fakeDb([push]);
  const pem = await serviceAccountKey();
  const sends: string[] = [];
  const fetch = async (request: Request) => {
    if (request.url === fcmTokenUrl) return new Response(JSON.stringify({ error: "invalid_grant", error_description: "secret detail" }), { status: 400 });
    sends.push(request.url);
    return new Response("{}", { status: 200 });
  };
  const totals = await dispatch({
    db: refused.db, fetch, deadline: Date.now() + 5_000,
    fcm: { projectId: "handstrudel", auth: new FcmAccessTokenCache(() => importFcmKey(pem), "push@example.test", fetch) },
  });
  assert.deepEqual(sends, [], "no message is sent without an access token");
  assert.deepEqual(refused.finished.get("post-1"), { delivered: false, error: "FCM auth 400 invalid_grant" });
  assert.deepEqual(refused.removed, []);
  assert.deepEqual(totals, { sent: 0, failed: 1, removedTokens: 0 });
});

Deno.test("removes an Android token FCM calls invalid", async () => {
  const push: ClaimedPush = {
    id: "like-1", kind: "like", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [], android_tokens: [OLD_PHONE, PIXEL],
  };
  const { db, finished, removed } = fakeDb([push]);
  const google = mockGoogle({
    [OLD_PHONE]: [[400, fcmError("INVALID_ARGUMENT", "INVALID_ARGUMENT", "The registration token is not a valid FCM registration token")]],
    [PIXEL]: [[200]],
  });
  const totals = await dispatch({ db, fcm: await fcmTransport(google.fetch), fetch: google.fetch, deadline: Date.now() + 5_000 });
  assert.deepEqual(finished.get("like-1"), { delivered: true });
  assert.deepEqual(removed, [[OLD_PHONE]]);
  assert.deepEqual(totals, { sent: 1, failed: 0, removedTokens: 1 });
});

Deno.test("a 404 that is not about the token keeps every Android token", async () => {
  // FCM_PROJECT_ID names a project FCM does not know: every send answers 404 NOT_FOUND
  // without FCM's UNREGISTERED code. Nothing may be deleted on that.
  const first: ClaimedPush = {
    id: "like-1", kind: "like", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [], android_tokens: [PIXEL, OLD_PHONE],
  };
  const second: ClaimedPush = { ...first, id: "remix-1", kind: "remix", android_tokens: [OTHER_PROJECT] };
  const { db, finished, removed } = fakeDb([first, second]);
  const notFound: FcmAnswer = [404, { status: "NOT_FOUND", message: "Requested entity was not found." }];
  const google = mockGoogle({ [PIXEL]: [notFound], [OLD_PHONE]: [notFound], [OTHER_PROJECT]: [[404]] });
  const totals = await dispatch({ db, fcm: await fcmTransport(google.fetch), fetch: google.fetch, deadline: Date.now() + 5_000 });
  assert.equal(google.sends.length, 3);
  assert.deepEqual(finished.get("like-1"), { delivered: false, error: "FCM 404 NOT_FOUND" });
  assert.deepEqual(finished.get("remix-1"), { delivered: false, error: "FCM 404" });
  assert.deepEqual(removed, [], "no token is removed");
  assert.deepEqual(totals, { sent: 0, failed: 2, removedTokens: 0 });
});

Deno.test("a row from before the Android migration has no android_tokens and still sends to iOS", async () => {
  const { pem } = await keyPair();
  const legacy = {
    id: "like-1", kind: "like", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [GOOD],
  } as ClaimedPush;
  const nulled = { ...legacy, id: "like-2", android_tokens: null } as ClaimedPush;
  const { db, finished } = fakeDb([legacy, nulled]);
  const apns = mockApns({ [GOOD]: [[200], [200]] });
  const google = mockGoogle({}, apns.fetch);
  const totals = await dispatch({
    db, fetch: google.fetch, deadline: Date.now() + 5_000,
    apns: { env: "production", bundleId: "b", auth: new ApnsTokenCache(() => importApnsKey(pem), "KEY", "TEAM") },
    fcm: await fcmTransport(google.fetch),
  });
  assert.equal(google.sends.length, 0);
  assert.equal(google.exchanges.length, 0, "no access token is requested when there is nothing to send to FCM");
  assert.deepEqual(finished.get("like-1"), { delivered: true });
  assert.deepEqual(finished.get("like-2"), { delivered: true });
  assert.deepEqual(totals, { sent: 2, failed: 0, removedTokens: 0 });
});

Deno.test("reads which transports the secrets configure", () => {
  const apnsSecrets = { APNS_PRIVATE_KEY: "p8", APNS_KEY_ID: "KEY", APNS_TEAM_ID: "TEAM", APNS_BUNDLE_ID: "com.handstrudel.app", APNS_ENV: "production" };
  const fcmSecrets = { FCM_PROJECT_ID: "handstrudel", FCM_CLIENT_EMAIL: "push@example.test", FCM_PRIVATE_KEY: "pem" };
  const read = (values: Record<string, string>) => pushSecrets((name) => values[name]);

  const apnsOnly = read(apnsSecrets);
  assert.deepEqual(apnsOnly.apns, { privateKey: "p8", keyId: "KEY", teamId: "TEAM", bundleId: "com.handstrudel.app", env: "production" });
  assert.equal(apnsOnly.fcm, undefined);
  assert.deepEqual(apnsOnly.missing, { apns: [], fcm: ["FCM_PROJECT_ID", "FCM_CLIENT_EMAIL", "FCM_PRIVATE_KEY"] });

  const fcmOnly = read(fcmSecrets);
  assert.equal(fcmOnly.apns, undefined);
  assert.deepEqual(fcmOnly.fcm, { projectId: "handstrudel", clientEmail: "push@example.test", privateKey: "pem" });

  const both = read({ ...apnsSecrets, ...fcmSecrets });
  assert.ok(both.apns && both.fcm);
  assert.deepEqual(both.missing, { apns: [], fcm: [] });

  const neither = read({});
  assert.equal(neither.apns, undefined);
  assert.equal(neither.fcm, undefined);
  assert.equal(neither.missing.apns.length + neither.missing.fcm.length, 8);

  // A transport is all or nothing, and an empty value is not a value.
  const partial = read({ ...apnsSecrets, APNS_KEY_ID: "", ...fcmSecrets, FCM_CLIENT_EMAIL: "" });
  assert.equal(partial.apns, undefined);
  assert.equal(partial.fcm, undefined);
  assert.deepEqual(partial.missing, { apns: ["APNS_KEY_ID"], fcm: ["FCM_CLIENT_EMAIL"] });
  assert.deepEqual(partial.problems, []);
  assert.equal(noTransportReason(partial), "APNS_KEY_ID, FCM_CLIENT_EMAIL not set");
  assert.deepEqual(both.problems, []);
  assert.equal(both.apns?.env, "production");
  assert.equal(read({ ...apnsSecrets, APNS_ENV: "sandbox" }).apns?.env, "sandbox");
});

Deno.test("an APNS_ENV that cannot be used turns APNs off without stopping FCM", () => {
  const apnsSecrets = { APNS_PRIVATE_KEY: "p8", APNS_KEY_ID: "KEY", APNS_TEAM_ID: "TEAM", APNS_BUNDLE_ID: "com.handstrudel.app", APNS_ENV: "staging" };
  const fcmSecrets = { FCM_PROJECT_ID: "handstrudel", FCM_CLIENT_EMAIL: "push@example.test", FCM_PRIVATE_KEY: "pem" };
  const read = (values: Record<string, string>) => pushSecrets((name) => values[name]);

  const both = read({ ...apnsSecrets, ...fcmSecrets });
  assert.equal(both.apns, undefined, "APNs is not configured");
  assert.deepEqual(both.fcm, { projectId: "handstrudel", clientEmail: "push@example.test", privateKey: "pem" }, "FCM still is");
  assert.deepEqual(both.missing, { apns: [], fcm: [] }, "nothing is missing: the value is wrong");
  assert.deepEqual(both.problems, ["APNS_ENV must be sandbox or production"]);
  assert.ok(!noTransportReason(both).includes("staging"), "the value itself is not repeated");

  // With nothing else to send through, the run still fails, and the reason names the secret.
  const apnsOnly = read(apnsSecrets);
  assert.equal(apnsOnly.apns, undefined);
  assert.equal(apnsOnly.fcm, undefined);
  assert.equal(noTransportReason(apnsOnly),
    "APNS_ENV must be sandbox or production; FCM_PROJECT_ID, FCM_CLIENT_EMAIL, FCM_PRIVATE_KEY not set");
  assert.equal(noTransportReason(read({ ...apnsSecrets, ...fcmSecrets, FCM_PRIVATE_KEY: "" })),
    "APNS_ENV must be sandbox or production; FCM_PRIVATE_KEY not set");
  for (const env of ["Production", "PRODUCTION", " production", "development", "0"]) {
    assert.equal(read({ ...apnsSecrets, APNS_ENV: env, ...fcmSecrets }).apns, undefined, env);
  }
});

Deno.test("with a bad APNS_ENV the run delivers to Android and leaves iOS tokens alone", async () => {
  // What send-push does with those secrets: no APNs transport, the FCM one as usual.
  const secrets = pushSecrets((name) => ({
    APNS_PRIVATE_KEY: "p8", APNS_KEY_ID: "KEY", APNS_TEAM_ID: "TEAM", APNS_BUNDLE_ID: "com.handstrudel.app", APNS_ENV: "live",
    FCM_PROJECT_ID: "handstrudel", FCM_CLIENT_EMAIL: "push@example.test", FCM_PRIVATE_KEY: "pem",
  } as Record<string, string>)[name]);
  assert.equal(secrets.apns, undefined);
  assert.ok(secrets.fcm);
  const push: ClaimedPush = {
    id: "like-1", kind: "like", actor_username: "maya", actor_count: 1, video_id: VIDEO,
    comment_body: null, video_caption: null, challenge_title: null, tokens: [GOOD], android_tokens: [PIXEL],
  };
  const { db, finished, removed, claims } = fakeDb([push]);
  const google = mockGoogle({ [PIXEL]: [[200]] });
  const totals = await dispatch({ db, fcm: await fcmTransport(google.fetch), fetch: google.fetch, deadline: Date.now() + 5_000 });
  assert.deepEqual(claims[0], [100, "production"]);
  assert.equal(google.sends.length, 1);
  assert.deepEqual(finished.get("like-1"), { delivered: true });
  assert.deepEqual(removed, []);
  assert.deepEqual(totals, { sent: 1, failed: 0, removedTokens: 0 });
});
