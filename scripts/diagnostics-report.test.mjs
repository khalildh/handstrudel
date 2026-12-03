// node --test scripts/diagnostics-report.test.mjs
import assert from "node:assert/strict";
import { test } from "node:test";
import { androidFrames, androidReason, androidSignature, reason, signature, summarize } from "./diagnostics-report.mjs";

const iosCrash = (overrides = {}) => ({
  received_at: "2026-12-01T10:00:00Z",
  kind: "crash",
  platform: "ios",
  app_version: "1.0.2",
  build: "7",
  device_model: "iPhone15,2",
  truncated: false,
  payload: {
    diagnosticMetaData: { exceptionType: 1, signal: 11 },
    callStackTree: {
      callStacks: [{
        threadAttributed: true,
        callStackRootFrames: [{
          binaryName: "HandStrudel", offsetIntoBinaryTextSegment: 100,
          subFrames: [{ binaryName: "UIKitCore", offsetIntoBinaryTextSegment: 5 }],
        }],
      }],
    },
  },
  ...overrides,
});

const androidCrash = (overrides = {}) => ({
  received_at: "2026-12-02T10:00:00Z",
  kind: "crash",
  platform: "android",
  app_version: "1.0.2",
  build: "3",
  device_model: "Google Pixel 8",
  truncated: false,
  payload: {
    source: "uncaught_exception",
    exception: { type: "java.lang.RuntimeException", causes: ["java.lang.IllegalStateException"] },
    thread: "main",
    frames: [
      "kotlin.collections.ArraysKt.first(Arrays.kt:10)",
      "com.handstrudel.audio.Engine.start(Engine.kt:42)",
      "com.handstrudel.ui.Play.onClick(Play.kt:7)",
      "android.view.View.performClick(View.java:1)",
      "com.handstrudel.MainActivity.dispatch(MainActivity.kt:3)",
      "com.handstrudel.MainActivity.other(MainActivity.kt:9)",
    ],
  },
  ...overrides,
});

test("an iOS row keeps its MetricKit signature", () => {
  assert.equal(signature(iosCrash()), "crash | exc 1 / sig 11 | HandStrudel+100");
  // Rows fetched without the column are iOS, as before.
  const { platform: _, ...legacy } = iosCrash();
  assert.equal(signature(legacy), "crash | exc 1 / sig 11 | HandStrudel+100");
  assert.equal(reason(legacy), "exc 1 / sig 11");
});

test("an Android crash is signed by its exception, root cause and first app frames", () => {
  assert.equal(
    androidSignature(androidCrash()),
    "crash | java.lang.RuntimeException ← java.lang.IllegalStateException | " +
      "com.handstrudel.audio.Engine.start(Engine.kt:42) ← com.handstrudel.ui.Play.onClick(Play.kt:7) ← " +
      "com.handstrudel.MainActivity.dispatch(MainActivity.kt:3)",
  );
  assert.equal(signature(androidCrash()), androidSignature(androidCrash()));
});

test("an Android crash without app frames falls back to the top of the stack", () => {
  const row = androidCrash({ payload: { source: "uncaught_exception", exception: { type: "java.lang.OutOfMemoryError", causes: [] },
    frames: ["java.util.Arrays.copyOf(Arrays.java:1)", "java.lang.StringBuilder.append(StringBuilder.java:2)"] } });
  assert.equal(androidSignature(row),
    "crash | java.lang.OutOfMemoryError | java.util.Arrays.copyOf(Arrays.java:1) ← java.lang.StringBuilder.append(StringBuilder.java:2)");
});

test("Android exit reasons read as ANR and native crash", () => {
  const anr = androidCrash({ kind: "hang", payload: { source: "exit_info", reason: "anr",
    frames: ["com.handstrudel.debug.DiagnosticsDebugReceiver.block(DiagnosticsDebugReceiver.kt:30)"] } });
  assert.equal(androidReason(anr), "ANR");
  assert.equal(androidSignature(anr),
    "hang | ANR | com.handstrudel.debug.DiagnosticsDebugReceiver.block(DiagnosticsDebugReceiver.kt:30)");
  const native = androidCrash({ payload: { source: "exit_info", reason: "crash_native", frames: [] } });
  assert.equal(androidSignature(native), "crash | native crash | (no stack)");
  assert.equal(reason(native), "native crash");
});

test("a malformed Android payload does not throw", () => {
  assert.deepEqual(androidFrames(null), []);
  assert.deepEqual(androidFrames({ frames: "nope" }), []);
  assert.deepEqual(androidFrames({ frames: ["a.b(C.kt:1)", 3, null] }), ["a.b(C.kt:1)"]);
  assert.equal(androidSignature({ kind: "crash", platform: "android", payload: null }), "crash | crash | (no stack)");
  assert.equal(androidReason({ kind: "hang", payload: { reason: "something_new" } }), "something_new");
});

test("summarize counts by platform and keeps the two platforms' signatures apart", () => {
  const rows = [
    iosCrash(),
    iosCrash({ received_at: "2026-12-01T11:00:00Z", device_model: "iPhone16,1" }),
    androidCrash(),
    androidCrash({ received_at: "2026-12-03T09:30:00Z", device_model: "samsung SM-S911B", truncated: true,
      payload: { ...androidCrash().payload, frames: androidCrash().payload.frames.slice(0, 5) } }),
    androidCrash({ kind: "hang", payload: { source: "exit_info", reason: "anr", frames: [] } }),
  ];
  const report = summarize(rows);
  assert.deepEqual(report.byVersion, [
    { platform: "android", version: "1.0.2 (3)", kind: "crash", count: 2 },
    { platform: "android", version: "1.0.2 (3)", kind: "hang", count: 1 },
    { platform: "ios", version: "1.0.2 (7)", kind: "crash", count: 2 },
  ]);
  assert.equal(report.signatures.length, 3);
  const android = report.signatures.find((s) => s.platform === "android" && s.count === 2);
  assert.equal(android.devices, "Google Pixel 8, samsung SM-S911B");
  assert.equal(android.truncated, 1);
  assert.equal(android.last, "2026-12-03T09:30");
  // The newest report's whole stack is kept for retrace.
  assert.equal(android.stack.length, 5);
  assert.equal(android.stack[0], "kotlin.collections.ArraysKt.first(Arrays.kt:10)");
  const ios = report.signatures.find((s) => s.platform === "ios");
  assert.equal(ios.count, 2);
  assert.deepEqual(ios.stack, []);
});

test("summarize honours top", () => {
  const rows = [iosCrash(), androidCrash(), androidCrash()];
  const report = summarize(rows, { top: 1 });
  assert.equal(report.signatures.length, 1);
  assert.equal(report.signatures[0].platform, "android");
});
