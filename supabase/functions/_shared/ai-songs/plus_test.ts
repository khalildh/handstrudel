import assert from "node:assert/strict";
import { hasPlus, type PlusDeps, requirePlus } from "./plus.ts";
import { AISongError } from "./types.ts";

const USER = "abcdef12-3456-4789-8abc-def012345678";
const NOW = Date.parse("2026-12-10T18:00:00Z");

function deps(state: string, answer: (() => Response | Promise<Response>) | null, key: string | undefined = "sk_test") {
  const calls: string[] = [];
  const d: PlusDeps = {
    begin: async (user) => {
      calls.push(`begin ${user}`);
      return state;
    },
    confirm: async (user) => {
      calls.push(`confirm ${user}`);
    },
    fetch: (async (input: RequestInfo | URL, init?: RequestInit) => {
      calls.push(`fetch ${String(input)} ${(init?.headers as Record<string, string>)?.Authorization}`);
      if (!answer) throw new Error("no fetch expected");
      return await answer();
    }) as typeof fetch,
    secretKey: key,
    baseURL: "https://revenuecat.test/v1",
    timeoutMs: 50,
  };
  return { d, calls };
}

const subscriber = (entitlement: Record<string, unknown> | null) =>
  () => new Response(JSON.stringify({ subscriber: { entitlements: entitlement ? { plus_features: entitlement } : {} } }));

const code = (c: string) => (e: unknown) => e instanceof AISongError && e.code === c;

Deno.test("plus: a cached positive lookup asks nobody", async () => {
  const { d, calls } = deps("cached", null);
  await requirePlus(d, USER, false, NOW);
  assert.deepEqual(calls, [`begin ${USER}`]);
});

Deno.test("plus: too many lookups is RATE_LIMITED without a fetch", async () => {
  const { d, calls } = deps("limited", null);
  await assert.rejects(requirePlus(d, USER, false, NOW), code("RATE_LIMITED"));
  assert.equal(calls.length, 1);
});

Deno.test("plus: an active subscription passes and is confirmed; the upper-cased id is used", async () => {
  const { d, calls } = deps("check", subscriber({ expires_date: "2027-01-01T00:00:00Z", product_identifier: "plus_monthly" }));
  await requirePlus(d, USER, false, NOW);
  assert.deepEqual(calls, [
    `begin ${USER}`,
    `fetch https://revenuecat.test/v1/subscribers/${USER.toUpperCase()} Bearer sk_test`,
    `confirm ${USER}`,
  ]);
});

Deno.test("plus: lifetime (null expiry) passes", async () => {
  const { d } = deps("check", subscriber({ expires_date: null, product_identifier: "plus_lifetime" }));
  await requirePlus(d, USER, false, NOW);
});

Deno.test("plus: expired or absent is PLUS_REQUIRED and not confirmed", async () => {
  for (const ent of [{ expires_date: "2026-12-01T00:00:00Z", product_identifier: "plus_monthly" }, null]) {
    const { d, calls } = deps("check", subscriber(ent));
    await assert.rejects(requirePlus(d, USER, false, NOW), code("PLUS_REQUIRED"));
    assert.ok(!calls.some((c) => c.startsWith("confirm")));
  }
});

Deno.test("plus: promotional-only is refused unless promotional time counts", async () => {
  const promo = { expires_date: "2026-12-15T00:00:00Z", product_identifier: "rc_promo_plus_features_weekly" };
  await assert.rejects(requirePlus(deps("check", subscriber(promo)).d, USER, false, NOW), code("PLUS_REQUIRED"));
  await requirePlus(deps("check", subscriber(promo)).d, USER, true, NOW);
});

Deno.test("plus: 404, 500, time-out, a bad body and a missing key fail closed", async () => {
  for (const status of [404, 500]) {
    await assert.rejects(requirePlus(deps("check", () => new Response("{}", { status })).d, USER, false, NOW),
      code("PLUS_CHECK_FAILED"));
  }
  const slow = () => new Promise<Response>((resolve) => setTimeout(() => resolve(new Response("{}")), 500));
  const { d: timed } = deps("check", null);
  timed.fetch = ((_i: RequestInfo | URL, init?: RequestInit) => new Promise<Response>((resolve, reject) => {
    init?.signal?.addEventListener("abort", () => reject(new Error("timeout")));
    slow().then(resolve);
  })) as typeof fetch;
  await assert.rejects(requirePlus(timed, USER, false, NOW), code("PLUS_CHECK_FAILED"));
  await assert.rejects(requirePlus(deps("check", () => new Response("not json")).d, USER, false, NOW),
    code("PLUS_CHECK_FAILED"));
  const { d: noKey, calls } = deps("check", null, "");
  await assert.rejects(requirePlus(noKey, USER, false, NOW), code("PLUS_CHECK_FAILED"));
  assert.ok(!calls.some((c) => c.startsWith("fetch")));
});

Deno.test("plus: hasPlus reads only the plus_features entitlement", () => {
  assert.equal(hasPlus({ subscriber: { entitlements: { pro: { expires_date: null } } } }, false, NOW), false);
  assert.equal(hasPlus(null, false, NOW), false);
  assert.equal(hasPlus({ subscriber: { entitlements: { plus_features: { expires_date: "garbage" } } } }, false, NOW), false);
});
